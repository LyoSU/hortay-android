package dev.lyo.hortay.data.embed

import android.util.Log
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.embed.EmbedNative
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Turns texts into unit-length vectors; cosine similarity is then a dot product. */
interface TextEmbedder {
    val model: EmbeddingModel
    val dimension: Int

    /**
     * One L2-normalised vector per text, in order. Texts are taken as they are: the caller
     * strips boilerplate, the embedder adds the model's [EmbeddingModel.queryPrefix].
     * Throws [EmbeddingException] when the engine fails; never returns a partial result.
     *
     * Cancellable while it waits (device hot, pacing, another batch running). A batch that
     * already runs can't be stopped: it finishes and its vectors are RETURNED even to a
     * cancelled caller, which must hand them on before its next suspension point.
     */
    suspend fun embed(texts: List<String>): List<FloatArray>

    /** Frees the model. Idempotent; [embed] throws afterwards. */
    suspend fun close()
}

class EmbeddingException(message: String) : Exception(message)

/**
 * [TextEmbedder] over llama.cpp ([EmbedNative]). Every native call runs on ONE dedicated
 * background thread: the handle is not thread-safe, and the work must never compete with the
 * UI. ggml spreads each batch over [threadCount] worker threads of its own, which inherit
 * this thread's priority.
 *
 * Priority: `THREAD_PRIORITY_LESS_FAVORABLE` (nice 1). Not `Thread.MIN_PRIORITY` (nice 19) and
 * not `THREAD_PRIORITY_BACKGROUND` (nice 10): on Android any priority at or past BACKGROUND
 * also moves the thread into the background cgroup, which the scheduler keeps on the LITTLE
 * cores — and ggml waits on its slowest worker after every operation, so a batch ran at
 * LITTLE-core speed (a Galaxy showed ~200 % CPU from four threads, ~2.4 s a post). Passes only
 * run while the app is in the foreground, and nice 1 still yields to the UI and render
 * threads (nice −10 / −4). Check on a device: `adb shell ps -T -o tid,ni,pcy,psr,cmd -p <pid>`
 * — the `hortay-embed` thread and its workers should show `ni 1` and `pcy fg`/`ta`, not `bg`.
 *
 * Input: [EmbeddingInput.clean] (links, mentions, hashtags, emoji out), then at most
 * [EmbeddingModel.maxTokens] tokens. Before each batch the [gate] may pause (device hot) or
 * refuse (battery saver), and [EmbedPacer] spaces the batches of a long stretch of work.
 *
 * Memory: the weights are memory-mapped (page cache, not the Java heap); the context adds a
 * few tens of MB of scratch, plus ggml's repacked weight copies where the model allows them
 * ([EmbeddingModel.repack]). Keep at most one instance open.
 *
 * Debug builds log every engine call (`adb logcat -s Embed`): texts, tokens, milliseconds.
 */
class LlamaTextEmbedder private constructor(
    override val model: EmbeddingModel,
    private val dispatcher: ExecutorCoroutineDispatcher,
    private var handle: Long,
    override val dimension: Int,
    private val gate: EmbedGate,
) : TextEmbedder {

    override suspend fun embed(texts: List<String>): List<FloatArray> {
        if (texts.isEmpty()) return emptyList()
        val maxChars = model.maxTokens * CHARS_PER_TOKEN_CAP
        val inputs = Array(texts.size) { i -> model.queryPrefix + EmbeddingInput.clean(texts[i]).take(maxChars).ifBlank { " " } }
        if (closed.get()) throw EmbeddingException("embedder closed")
        gate.awaitAllowed()
        return pacer.paced {
            // The wait above and the pacer's rest can be long: a model released meanwhile must
            // fail as a closed embedder, not as a dispatch to its shut-down thread (which would
            // surface as a cancellation the pass never asked for).
            if (closed.get()) throw EmbeddingException("embedder closed")
            // Only the batch itself is non-cancellable (contract: [TextEmbedder.embed]). Two
            // steps: withContext throws on return to a cancelled caller when it changes the
            // dispatcher, so the dispatcher change must happen inside NonCancellable.
            withContext(NonCancellable) { runBatch(texts, inputs) }
        }
    }

    private suspend fun runBatch(texts: List<String>, inputs: Array<String>): List<FloatArray> =
        withContext(dispatcher) {
            val h = handle
            if (h == 0L || closed.get()) throw EmbeddingException("embedder closed")
            val started = System.nanoTime()
            val vectors = EmbedNative.nativeEmbed(h, inputs) ?: throw EmbeddingException("embedding failed")
            if (vectors.size != texts.size) throw EmbeddingException("embedding count mismatch")
            if (BuildConfig.DEBUG) {
                val ms = (System.nanoTime() - started) / 1_000_000
                val tokens = EmbedNative.nativeLastTokenCount(h)
                Log.d(LOG_TAG, "${model.id}: ${texts.size} posts, $tokens tokens, $ms ms (${ms / texts.size} ms/post)")
            }
            vectors.asList()
        }

    private val pacer = EmbedPacer(
        now = android.os.SystemClock::elapsedRealtime,
        onRest = { busyMs ->
            if (BuildConfig.DEBUG) Log.d(LOG_TAG, "${model.id}: ${busyMs / 1000} s of work, pacing batches at half duty")
        },
    )

    private val closed = AtomicBoolean(false)

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            withContext(NonCancellable + dispatcher) {
                val h = handle
                handle = 0L
                if (h != 0L) EmbedNative.nativeClose(h)
            }
        } finally {
            // Also when the withContext above throws on return to a cancelled caller: the
            // handle is freed by then, and the thread must not outlive it.
            dispatcher.close()
        }
    }

    companion object {
        /**
         * Characters per token of [EmbeddingModel.maxTokens] handed to the tokenizer. The
         * engine keeps that many tokens anyway; this only bounds the tokenizer's work on a
         * 4 000-character post (a token is ≥ 1 character, ~4 on average).
         */
        private const val CHARS_PER_TOKEN_CAP = 8

        private const val LOG_TAG = "Embed"

        /**
         * Opens [file] (an installed, hash-checked [model]) on a new dedicated thread. Fails
         * with [EmbeddingException] when the library is missing (32-bit device) or the file
         * is refused; never crashes on a bad GGUF.
         */
        suspend fun open(model: EmbeddingModel, file: File, gate: EmbedGate = EmbedGate.Open): Result<LlamaTextEmbedder> {
            if (!EmbedNative.isAvailable) return Result.failure(EmbeddingException("engine not available on this device"))
            val dispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread({
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
                    runnable.run()
                }, "hortay-embed").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            // NonCancellable: the native load runs to its end anyway; a cancelled caller gets
            // the result (and owns the handle) instead of a CancellationException that drops it.
            // Callers that may be cancelled wrap the call and its hand-off in NonCancellable
            // too ([EmbedderHolder.current]): a dispatcher-changing withContext can still throw
            // on return to a cancelled caller.
            val opened = withContext(NonCancellable + dispatcher) {
                val error = arrayOfNulls<String>(1)
                val threads = threadCount()
                val flags = when (model.repack) {
                    WeightRepack.All -> EmbedNative.OPEN_REPACK_WEIGHTS
                    WeightRepack.Layers -> EmbedNative.OPEN_REPACK_LAYERS
                    WeightRepack.None -> 0
                }
                val started = System.nanoTime()
                val handle = EmbedNative.nativeOpen(file.absolutePath, threads, model.maxTokens, flags, error)
                if (BuildConfig.DEBUG) {
                    val ms = (System.nanoTime() - started) / 1_000_000
                    Log.d(LOG_TAG, "${model.id}: opened in $ms ms, $threads threads, repack=${model.repack}")
                }
                if (handle == 0L) {
                    Result.failure(EmbeddingException(error[0] ?: "model failed to load"))
                } else {
                    val dimension = EmbedNative.nativeDimension(handle)
                    if (dimension != model.dimension) {
                        EmbedNative.nativeClose(handle)
                        Result.failure(EmbeddingException("unexpected dimension $dimension"))
                    } else {
                        Result.success(LlamaTextEmbedder(model, dispatcher, handle, dimension, gate))
                    }
                }
            }
            if (opened.isFailure) dispatcher.close()
            return opened
        }

        /**
         * The cores that keep up with the fastest one, at most [MAX_THREADS] and leaving
         * [FREE_CORES] to the UI: ggml splits each matrix product evenly, so one LITTLE core in
         * the pool makes every big core wait for it. "Keep up" = the kernel's `cpu_capacity`
         * (EAS, 1024 = the fastest core) at least [MIN_CAPACITY_SHARE] of the highest; a kernel
         * without it falls back to max frequency above the slowest cluster's.
         *
         * Until Dec 2026 this was min(4, cores faster than the slowest cluster), which on a
         * Snapdragon 8 Elite (2 × 4.47 GHz + 6 × 3.53 GHz, capacity 1024 / 765 — no LITTLE
         * cores at all) gave 2 threads: EmbeddingGemma ran 1.46 ms a token there, 0.93 ms with 6.
         */
        internal fun threadCount(): Int {
            val cpus = Runtime.getRuntime().availableProcessors()
            val fast = fastCores(cpus, readPerCpu(cpus, "cpu_capacity"))
                ?: fastCoresByFrequency(cpus, readPerCpu(cpus, "cpufreq/cpuinfo_max_freq"))
            return fast.coerceAtMost(cpus - FREE_CORES).coerceIn(1, MAX_THREADS)
        }

        /** Cores with at least [MIN_CAPACITY_SHARE] of the top capacity; null when not every core reports one. */
        internal fun fastCores(cpus: Int, capacities: List<Long>): Int? {
            if (capacities.size != cpus || capacities.isEmpty()) return null
            val top = capacities.max()
            if (top <= 0) return null
            return capacities.count { it >= top * MIN_CAPACITY_SHARE }
        }

        private fun fastCoresByFrequency(cpus: Int, maxFreqs: List<Long>): Int =
            if (maxFreqs.size == cpus && maxFreqs.isNotEmpty()) {
                val slowest = maxFreqs.min()
                maxFreqs.count { it > slowest }.takeIf { it > 0 } ?: (cpus / 2)
            } else {
                cpus / 2
            }

        private fun readPerCpu(cpus: Int, file: String): List<Long> = (0 until cpus).mapNotNull { cpu ->
            runCatching { File("/sys/devices/system/cpu/cpu$cpu/$file").readText().trim().toLong() }.getOrNull()
        }

        private const val MIN_CAPACITY_SHARE = 0.6
        private const val FREE_CORES = 2
        private const val MAX_THREADS = 6
    }
}
