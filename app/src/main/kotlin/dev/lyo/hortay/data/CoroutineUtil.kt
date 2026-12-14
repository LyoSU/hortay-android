package dev.lyo.hortay.data

import android.util.Log
import kotlinx.coroutines.CancellationException

/**
 * Log non-cancellation failures and rethrow [CancellationException]. The kotlinx.coroutines
 * canonical rule is "never swallow CancellationException" — doing so detaches a coroutine
 * from its parent's cancellation, which would log [LeftCompositionCancellationException] as
 * if it were a real failure (it isn't — composables leaving the tree do that on every nav).
 */
internal fun <T> Result<T>.warnUnlessCancelled(tag: String, label: String = ""): Result<T> {
    val e = exceptionOrNull() ?: return this
    if (e is CancellationException) throw e
    Log.w(tag, if (label.isEmpty()) "failed" else "$label failed", e)
    return this
}

/** Same as [warnUnlessCancelled] but with a fixed [PostsRepository]-style "TAG". */
internal fun <T> Result<T>.warnUnlessCancelled(label: String = ""): Result<T> =
    warnUnlessCancelled(tag = "Hortay", label = label)

/**
 * [runCatching] for suspending blocks: failures become a [Result], but a
 * [CancellationException] is rethrown instead of captured. Plain `runCatching` around a
 * `suspend` call swallows the cancellation of the enclosing coroutine (a logout cancelling
 * `session.scope`, a composable leaving the tree), so the caller keeps running — and acting
 * on a "failure" — after it was told to stop. Use this wherever the block suspends and no
 * [warnUnlessCancelled] follows.
 */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> suspendRunCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

/**
 * [warnUnlessCancelled] for operations on user-derived input — a channel handle, a search
 * query, a link: logs [label] and only the error's class (with TDLib's numeric code), never
 * the exception's message or stack trace. A message can repeat the input (an OkHttp error
 * names the URL, a parser error the handle), and a release logcat capture would then list
 * what the reader looked up or reads. Keep [label] itself free of user values too: name the
 * operation, not its argument.
 */
internal fun <T> Result<T>.warnRedactedUnlessCancelled(tag: String, label: String): Result<T> {
    val e = exceptionOrNull() ?: return this
    if (e is CancellationException) throw e
    Log.w(tag, "$label failed: ${e.redactedDescription()}")
    return this
}

/** The class of this error and, for a TDLib error, its numeric code — nothing user-derived. */
internal fun Throwable.redactedDescription(): String =
    if (this is TdClient.TdException) "TdException $code" else javaClass.simpleName
