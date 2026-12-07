package dev.lyo.hortay.data.embed

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** One persisted post vector: the cache entry plus when it was computed. */
internal class StoredVector(
    val key: String,
    val version: Long,
    val textHash: Int,
    val writtenAtMs: Long,
    val vector: QuantizedVector,
)

/**
 * The post vectors of ONE model on disk, so a restart or an app update doesn't re-embed the
 * whole window. Pure JVM (no Android); [EmbeddingCache] owns it and calls it off the main
 * thread.
 *
 * **Format** (big-endian, `DataOutputStream`):
 *  - header: magic `HVEC`, format version (int), model id (UTF), the model's
 *    [EmbeddingModel.vectorSignature] (UTF: revision, token cap, prefix),
 *    dimension (int);
 *  - records, appended: payload length (int), payload, CRC32 of the payload (int). Payload
 *    ([FORMAT_VERSION] 2): key (UTF), post version (long), text hash (int), written at (long,
 *    ms), the vector's [QuantizedVector.absMax] (float32), `dimension` int8 components.
 *
 * **Int8, not float32** (format 1, until Dec 2026): ≈ 0.8 KB a record for a 768-dim model
 * (768 B of vector, ~50 B of key, fields and framing) instead of ≈ 3.1 KB — measured 7.4 MB →
 * 1.9 MB for the same window. The quantisation keeps what the model nominates: on 1 492 real
 * EmbeddingGemma vectors the pair set at the 0.86 candidate threshold is the float32 one at
 * Jaccard 0.99, recall and precision unchanged (see [QuantizedVector]). Matryoshka truncation
 * (256 / 128 dims: Jaccard 0.81 / 0.72) and binary vectors (0.65) changed it and were not
 * taken. [EmbeddingCache] keeps the same int8 vectors in memory, so a vector restored from
 * disk links exactly as it did before the restart. The cache's capacity (6 000 entries) is
 * ≈ 4.9 MB of file for a 768-dim model, ≈ 2.6 MB for a 384-dim one; appends grow the file to
 * at most [COMPACT_FACTOR] × that before [rewrite] compacts it.
 *
 * **Reading** ([read]) is last-record-wins per key, keeps records younger than `maxAgeMs` and
 * at most `capacity` of them (newest first). A file of [LEGACY_FORMAT_VERSION] (float32
 * records) is read too, quantised on the way, and reported as [ReadResult.needsRewrite], so
 * the caller migrates it to the current format instead of re-embedding the window (minutes of
 * CPU on a phone). A header from any other format version, model, revision or dimension, or a
 * file that can't be parsed at all, is deleted — never thrown. A torn tail (process killed
 * mid-append) or a record whose CRC doesn't match ends the read there; the caller rewrites the
 * file from what was read ([ReadResult.needsRewrite]).
 */
internal class EmbeddingVectorFile(
    val file: File,
    private val modelId: String,
    private val signature: String,
    private val dimension: Int,
) {
    class ReadResult(val vectors: List<StoredVector>, val recordsInFile: Int, val needsRewrite: Boolean)

    /** Reads the file; an absent, foreign or unreadable file reads as empty (and is deleted). */
    fun read(nowMs: Long, maxAgeMs: Long, capacity: Int): ReadResult {
        if (!file.isFile) return ReadResult(emptyList(), 0, needsRewrite = false)
        val byKey = LinkedHashMap<String, StoredVector>()
        var records = 0
        var torn = false
        var legacy = false
        try {
            DataInputStream(BufferedInputStream(file.inputStream(), BUFFER)).use { input ->
                val format = readHeader(input)
                if (format == null) {
                    file.delete()
                    return ReadResult(emptyList(), 0, needsRewrite = false)
                }
                legacy = format == LEGACY_FORMAT_VERSION
                var next = readRecord(input, format)
                while (next is RecordRead.Ok) {
                    records++
                    byKey.remove(next.record.key)
                    byKey[next.record.key] = next.record
                    next = readRecord(input, format)
                }
                torn = next == RecordRead.Torn
            }
        } catch (_: IOException) {
            file.delete()
            return ReadResult(emptyList(), 0, needsRewrite = false)
        }
        val fresh = byKey.values
            .filter { it.writtenAtMs >= nowMs - maxAgeMs }
            .sortedByDescending { it.writtenAtMs }
            .take(capacity)
        val dropped = records - fresh.size
        return ReadResult(fresh.reversed(), records, needsRewrite = torn || legacy || dropped > 0)
    }

    /** One step of [read]: the next record, a clean end of file, or a torn / corrupt tail. */
    private sealed interface RecordRead {
        class Ok(val record: StoredVector) : RecordRead
        data object End : RecordRead
        data object Torn : RecordRead
    }

    /**
     * Reads the record at the stream's position. An end of file before its length is a clean
     * [RecordRead.End]; one inside it, a bad length, a CRC mismatch or an undecodable payload is
     * [RecordRead.Torn]. Any other [IOException] propagates to [read]. [format] is the file's
     * format version: the current one or [LEGACY_FORMAT_VERSION].
     */
    private fun readRecord(input: DataInputStream, format: Int): RecordRead {
        val length = try {
            input.readInt()
        } catch (_: EOFException) {
            return RecordRead.End
        }
        if (length <= 0 || length > MAX_RECORD_BYTES) return RecordRead.Torn
        val payload = ByteArray(length)
        val crc = try {
            input.readFully(payload)
            input.readInt()
        } catch (_: EOFException) {
            return RecordRead.Torn
        }
        if (crc32(payload) != crc) return RecordRead.Torn
        return decode(payload, format)?.let { RecordRead.Ok(it) } ?: RecordRead.Torn
    }

    /**
     * Appends [vectors] (a fresh header first when the file doesn't exist). Returns the number
     * of records written: a vector of another dimension is skipped.
     */
    fun append(vectors: List<StoredVector>): Int {
        if (vectors.isEmpty()) return 0
        val fresh = !file.isFile || file.length() == 0L
        file.parentFile?.mkdirs()
        var written = 0
        DataOutputStream(BufferedOutputStream(FileOutputStream(file, true), BUFFER)).use { out ->
            if (fresh) writeHeader(out)
            for (v in vectors) if (writeRecord(out, v)) written++
        }
        return written
    }

    /**
     * Replaces the file with exactly [vectors] (atomic: temp file, then rename). Returns the
     * number of records written, as [append].
     */
    fun rewrite(vectors: List<StoredVector>): Int {
        if (vectors.isEmpty()) {
            file.delete()
            return 0
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        var written = 0
        DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), BUFFER)).use { out ->
            writeHeader(out)
            for (v in vectors) if (writeRecord(out, v)) written++
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return 0
            }
        }
        return written
    }

    fun delete() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    /** The file's format version when the header is this model's, in a format still read; else null. */
    private fun readHeader(input: DataInputStream): Int? = try {
        val format = if (input.readInt() == MAGIC) input.readInt() else null
        val ok = (format == FORMAT_VERSION || format == LEGACY_FORMAT_VERSION) &&
            input.readUTF() == modelId &&
            input.readUTF() == signature &&
            input.readInt() == dimension
        format.takeIf { ok }
    } catch (_: IOException) {
        null
    }

    private fun writeHeader(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(FORMAT_VERSION)
        out.writeUTF(modelId)
        out.writeUTF(signature)
        out.writeInt(dimension)
    }

    /** Writes one record; false (nothing written) for a vector of another dimension. */
    private fun writeRecord(out: DataOutputStream, v: StoredVector): Boolean {
        if (v.vector.dimension != dimension) return false
        val bytes = ByteArrayOutputStream(v.key.length + 28 + dimension)
        DataOutputStream(bytes).use { p ->
            p.writeUTF(v.key)
            p.writeLong(v.version)
            p.writeInt(v.textHash)
            p.writeLong(v.writtenAtMs)
            p.writeFloat(v.vector.absMax)
            p.write(v.vector.values)
        }
        val payload = bytes.toByteArray()
        out.writeInt(payload.size)
        out.write(payload)
        out.writeInt(crc32(payload))
        return true
    }

    private fun decode(payload: ByteArray, format: Int): StoredVector? = try {
        DataInputStream(payload.inputStream()).use { p ->
            val key = p.readUTF()
            val version = p.readLong()
            val textHash = p.readInt()
            val writtenAt = p.readLong()
            val vector = if (format == LEGACY_FORMAT_VERSION) readLegacyVector(p) else readVector(p)
            if (vector == null || p.available() != 0) return null
            StoredVector(key, version, textHash, writtenAt, vector)
        }
    } catch (_: IOException) {
        null
    }

    private fun readVector(p: DataInputStream): QuantizedVector? {
        val absMax = p.readFloat()
        if (!absMax.isFinite() || absMax < 0f) return null
        val values = ByteArray(dimension)
        p.readFully(values)
        return QuantizedVector(values, absMax)
    }

    /** A float32 vector of [LEGACY_FORMAT_VERSION], quantised as the current format stores it. */
    private fun readLegacyVector(p: DataInputStream): QuantizedVector {
        val floats = ByteArray(dimension * 4)
        p.readFully(floats)
        val vector = FloatArray(dimension)
        ByteBuffer.wrap(floats).order(ByteOrder.BIG_ENDIAN).asFloatBuffer().get(vector)
        return QuantizedVector.of(vector)
    }

    private fun crc32(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

    companion object {
        /** "HVEC". */
        const val MAGIC = 0x48564543
        const val FORMAT_VERSION = 2

        /** Float32 records (until Dec 2026): still read, and migrated by the caller's rewrite. */
        const val LEGACY_FORMAT_VERSION = 1

        /** The file is rewritten once it holds this many times the records it keeps. */
        const val COMPACT_FACTOR = 2

        private const val BUFFER = 64 * 1024

        /** Far above any real record (a 4 096-dim float32 vector and a long key): anything bigger is garbage. */
        private const val MAX_RECORD_BYTES = 64 * 1024

        /** The file of [modelId] in [dir]; ids are `[a-z0-9._-]` already, others are replaced. */
        fun fileFor(dir: File, modelId: String): File =
            File(dir, modelId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".vec")
    }
}
