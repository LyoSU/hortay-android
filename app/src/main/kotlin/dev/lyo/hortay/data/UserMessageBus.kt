package dev.lyo.hortay.data

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Process-wide channel for user-facing transient messages (Snackbars).
 *
 * Why a bus instead of per-screen state: errors originate in repositories and ViewModels
 * but need to surface in whichever screen the user is currently looking at. Threading
 * a callback through every layer is noisy; a single bus subscribed at the scaffold
 * level decouples producers from consumers.
 *
 * Backpressure: [BufferOverflow.DROP_OLDEST] with a small buffer. Snackbars are
 * inherently transient and a flood of identical errors (e.g. flaky network spamming
 * "не вдалося оновити") would just queue jank if we suspended emitters. Dropping the
 * older message keeps the user informed about the *most recent* state, which is what
 * matters for a user-facing toast.
 *
 * Actions: a message may optionally carry an [Action]. The scaffold-level snackbar host
 * surfaces it as a compact trailing text action and dispatches it. Producers describe intent
 * declaratively (sealed type), not as `() -> Unit` — keeps the bus pure (no Context /
 * navigation-scope capture) and lets the dispatcher live where Context already lives.
 */
class UserMessageBus {

    private val _messages = MutableSharedFlow<UserMessage>(
        replay = 0,
        extraBufferCapacity = BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val messages: Flow<UserMessage> = _messages.asSharedFlow()

    fun post(
        text: String,
        severity: Severity = Severity.Error,
        action: Action? = null,
    ) {
        _messages.tryEmit(UserMessage(text, severity, action))
    }

    enum class Severity { Info, Warning, Error }

    data class UserMessage(
        val text: String,
        val severity: Severity,
        val action: Action? = null,
    )

    /**
     * Declarative action attached to a transient snackbar.
     *
     * Kept as a sealed type (not `() -> Unit`) so producers in the data layer can
     * describe intent without capturing UI scope, and the scaffold dispatcher
     * resolves the actual side-effect against Context + AppGraph.
     */
    sealed interface Action {
        val label: String

        /** Launch the official Telegram client (falls back to https://t.me/). */
        data class OpenTelegram(override val label: String) : Action

        /** Open an arbitrary URL via ACTION_VIEW (browser / OS chooser). */
        data class OpenUrl(override val label: String, val url: String) : Action

        /**
         * Switch out of guest mode → MainActivity routes to AuthScreen.
         * No-op in TDLib mode (the dispatcher checks and falls through).
         */
        data class SignIn(override val label: String) : Action

        /**
         * Escape hatch for one-off, per-post actions where the side-effect needs
         * context the typed variants don't carry (e.g. "open *this specific* post
         * in Telegram" — the producer captures the post in the lambda). Use
         * sparingly: when a use case repeats, promote it to its own variant.
         *
         * Equality is reference-based on the lambda — fine for transient bus
         * messages, which live ~5 s and are never replayed.
         */
        class Run(override val label: String, val onClick: () -> Unit) : Action

        /**
         * Reverses the change the message just reported ("Channel hidden" → Undo). Its own
         * variant, not a [Run] with an "Undo" label, so the snackbar host can tell an undo
         * apart without comparing localized strings: an undo message stays up for a short,
         * fixed window ([UserMessageBus.UNDO_WINDOW_MS]) with a countdown ring showing the time left, the
         * Telegram UndoView convention.
         *
         * [onUndo] runs only when the user taps the action inside that window. It must be
         * launched in a scope that outlives the producing screen (ViewModel / session scope):
         * the tap can land after a tab switch disposed the composition.
         */
        class Undo(override val label: String, val onUndo: () -> Unit) : Action
    }

    companion object {
        private const val BUFFER = 8

        /** How long an [Action.Undo] message stays up before the change sticks. */
        const val UNDO_WINDOW_MS = 5_000L
    }
}
