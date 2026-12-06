package dev.lyo.hortay.data.transcribe

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Decodes the audio track of a local file — a voice note (OGG/Opus) or a round video (MP4/AAC)
 * — to mono float PCM at [targetRate], for tinyasr. Platform codecs only (MediaExtractor +
 * MediaCodec, both API 16+; the Ogg extractor and Opus decoder ship since API 21), so no new
 * native code parses the untrusted container.
 *
 * Streams: each decoded buffer is down-mixed and resampled as it arrives, so memory is the
 * 16 kHz output only. Stops with [TooLongException] past [maxSeconds] of output.
 */
internal object AudioPcmDecoder {

    class TooLongException : Exception("audio over the transcription cap")

    suspend fun decode(path: String, targetRate: Int, maxSeconds: Int): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            val track = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("no audio track")
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inFormat, null, null, 0)
            decoder.start()

            var channels = inFormat.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 1
            var rate = inFormat.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: targetRate
            var floatPcm = false
            var resampler = StreamingResampler(rate, targetRate)
            val out = FloatSink(maxSamples = maxSeconds.toLong() * targetRate)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var mono = FloatArray(0)

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = decoder.outputFormat
                        channels = f.getIntegerOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: channels
                        val newRate = f.getIntegerOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: rate
                        if (newRate != rate) {
                            rate = newRate
                            resampler = StreamingResampler(rate, targetRate)
                        }
                        floatPcm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            f.getIntegerOrNull(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIndex >= 0 -> {
                        if (info.size > 0) {
                            val buffer = decoder.getOutputBuffer(outIndex)!!
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.order(ByteOrder.nativeOrder())
                            val frames = if (floatPcm) info.size / 4 / channels else info.size / 2 / channels
                            if (mono.size < frames) mono = FloatArray(frames)
                            if (floatPcm) {
                                val fb = buffer.asFloatBuffer()
                                for (i in 0 until frames) {
                                    var s = 0f
                                    for (c in 0 until channels) s += fb.get(i * channels + c)
                                    mono[i] = s / channels
                                }
                            } else {
                                val sb = buffer.asShortBuffer()
                                for (i in 0 until frames) {
                                    var s = 0f
                                    for (c in 0 until channels) s += sb.get(i * channels + c)
                                    mono[i] = s / (channels * 32768f)
                                }
                            }
                            resampler.push(mono, frames, out)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            resampler.finish(out)
            return out.toArray()
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun MediaFormat.getIntegerOrNull(key: String): Int? =
        if (containsKey(key)) getInteger(key) else null

    private const val TIMEOUT_US = 10_000L
}

/** Growable float buffer with a hard cap. */
internal class FloatSink(private val maxSamples: Long) {
    private var data = FloatArray(16_000 * 8)
    var size = 0
        private set

    fun add(v: Float) {
        if (size.toLong() >= maxSamples) throw AudioPcmDecoder.TooLongException()
        if (size == data.size) data = data.copyOf((data.size * 2).coerceAtMost(maxSamples.toInt().coerceAtLeast(data.size + 1)))
        data[size++] = v
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

/**
 * Streaming band-limited resampler: Blackman-windowed sinc with the cutoff at the lower Nyquist
 * of the two rates (so 48 kHz Opus → 16 kHz doesn't alias), evaluated at each output instant.
 * Pure Kotlin; ~[HALF_TAPS] × 2 × ratio multiplies per output sample, a few ms per second of audio.
 */
internal class StreamingResampler(private val inRate: Int, private val outRate: Int) {
    private val step = inRate.toDouble() / outRate
    private val cutoff = minOf(1.0, outRate.toDouble() / inRate)
    private val halfWidth = ceil(HALF_TAPS / cutoff).toInt()
    private var buf = FloatArray(4096)
    private var len = 0
    /** Next output instant, in input samples relative to buf[0]. */
    private var pos = 0.0

    fun push(src: FloatArray, count: Int, out: FloatSink) {
        if (inRate == outRate) {
            for (i in 0 until count) out.add(src[i])
            return
        }
        ensure(len + count)
        System.arraycopy(src, 0, buf, len, count)
        len += count
        drain(out, final = false)
    }

    fun finish(out: FloatSink) {
        if (inRate == outRate) return
        // Zero tail so the last instants see a full window.
        ensure(len + halfWidth + 1)
        java.util.Arrays.fill(buf, len, len + halfWidth + 1, 0f)
        val realEnd = len
        len += halfWidth + 1
        while (pos < realEnd) emit(out)
    }

    private fun drain(out: FloatSink, final: Boolean) {
        while (floor(pos).toInt() + halfWidth < len) emit(out)
        if (!final) compact()
    }

    private fun emit(out: FloatSink) {
        val center = floor(pos).toInt()
        val frac = pos - center
        var acc = 0.0
        var norm = 0.0
        for (k in -halfWidth + 1..halfWidth) {
            val idx = center + k
            val x = (k - frac) * cutoff
            val w = kernel(x, (k - frac) / halfWidth)
            norm += w
            if (idx in 0 until len) acc += buf[idx] * w
        }
        out.add(if (norm != 0.0) (acc / norm).toFloat() else 0f)
        pos += step
    }

    /** Drops input no future window reaches. */
    private fun compact() {
        val keepFrom = (floor(pos).toInt() - halfWidth).coerceAtLeast(0)
        if (keepFrom <= 0) return
        System.arraycopy(buf, keepFrom, buf, 0, len - keepFrom)
        len -= keepFrom
        pos -= keepFrom
    }

    private fun ensure(capacity: Int) {
        if (capacity > buf.size) buf = buf.copyOf(maxOf(capacity, buf.size * 2))
    }

    private fun kernel(x: Double, t: Double): Double {
        if (t <= -1.0 || t >= 1.0) return 0.0
        val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
        // Blackman window over t in (-1, 1).
        val n = (t + 1.0) / 2.0
        val window = 0.42 - 0.5 * cos(2 * PI * n) + 0.08 * cos(4 * PI * n)
        return sinc * window
    }

    private companion object {
        const val HALF_TAPS = 16
    }
}
