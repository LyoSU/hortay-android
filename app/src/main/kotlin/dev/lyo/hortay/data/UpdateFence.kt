package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi

/**
 * Stops a signed-out account's updates from reaching the app.
 *
 * TDLib keeps delivering updates between `AuthorizationStateLoggingOut` and
 * `AuthorizationStateClosed`: `logOut` waits for the server's answer first, seconds on a slow
 * network. The app's wipe ([AccountSession.end]) starts at `LoggingOut`, so a post handled
 * after it would be written into the emptied feed, archive or read cursors and shown to the
 * next account. [TdClient] closes the fence for that client before it announces the logout.
 *
 * Per native client (its generation), so the next account's client is never affected,
 * and authorization updates always pass: the sign-out itself is reported through them.
 */
internal class UpdateFence {
    @Volatile
    private var closedThrough = 0

    /** Reject everything but authorization updates from client [generation] and older ones. */
    fun close(generation: Int) {
        closedThrough = maxOf(closedThrough, generation)
    }

    fun isClosed(generation: Int): Boolean = generation <= closedThrough

    fun admits(update: TdApi.Update, generation: Int): Boolean =
        !isClosed(generation) || update is TdApi.UpdateAuthorizationState
}
