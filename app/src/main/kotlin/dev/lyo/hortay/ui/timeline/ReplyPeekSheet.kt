package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.SCREEN_MOUNT_GRACE_MS
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.media.LocalIsCenteredItem
import dev.lyo.hortay.ui.media.LocalIsHighlightedItem
import dev.lyo.hortay.ui.media.rememberDeferredLoading
import dev.lyo.hortay.ui.text.LocalInlineExpansion
import dev.lyo.hortay.ui.text.LocalShowFullPost
import dev.lyo.hortay.ui.text.QuoteHighlights
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Loads a post for the peek: pool → `GetMessageLocally` → one networked `GetMessage`. */
internal typealias ReplyPeekLoader = suspend (chatId: Long, messageId: Long) -> TimelinePost?

/** What the peek sheet is showing: the replied-to post's address plus the context counted at open. */
@Immutable
internal data class ReplyPeekRequest(
    val chatId: Long,
    val messageId: Long,
    /** Posts ALREADY on the opening screen that reply to the same parent (no request counts them). */
    val continuations: Int,
)

@Immutable
internal sealed interface ReplyPeekPhase {
    data object Loading : ReplyPeekPhase
    data class Loaded(val post: TimelinePost) : ReplyPeekPhase
    data object Failed : ReplyPeekPhase
}

/**
 * Hoisted state of the reply peek: tapping a reply quote shows the parent post in a sheet
 * first, and only the sheet's "Go to post" runs the screen's old jump. A jump used to fire
 * straight from the quote, which on the merged feed meant pushing a whole channel screen just
 * to read one sentence of context and then backing out.
 *
 * One state per screen ([rememberReplyPeekState]); one load in flight — a new [open] cancels
 * the previous one. [loader] is null where there is no TDLib (guest mode): only a parent the
 * screen already holds can be peeked there.
 */
@Stable
internal class ReplyPeekState(
    private val scope: CoroutineScope,
    private val loader: ReplyPeekLoader?,
) {
    var request: ReplyPeekRequest? by mutableStateOf(null)
        private set
    var phase: ReplyPeekPhase by mutableStateOf(ReplyPeekPhase.Loading)
        private set

    private var onJump: () -> Unit = {}
    private var job: Job? = null

    /**
     * Shows the sheet for [chatId]/[messageId]. [known] is the parent when the screen already
     * holds it (no load then). Returns false — and shows nothing — when there is neither a
     * known post nor a [loader]; the caller jumps directly in that case.
     */
    fun open(
        chatId: Long,
        messageId: Long,
        continuations: Int,
        known: TimelinePost?,
        onJump: () -> Unit,
    ): Boolean {
        if (known == null && loader == null) return false
        job?.cancel()
        this.onJump = onJump
        request = ReplyPeekRequest(chatId, messageId, continuations)
        if (known != null) {
            phase = ReplyPeekPhase.Loaded(known)
            return true
        }
        phase = ReplyPeekPhase.Loading
        val load = checkNotNull(loader)
        job = scope.launch {
            val post = suspendRunCatching { load(chatId, messageId) }.getOrNull()
            phase = if (post != null) ReplyPeekPhase.Loaded(post) else ReplyPeekPhase.Failed
        }
        return true
    }

    /** Closes the sheet and runs the jump the screen handed to [open]. */
    fun jump() {
        val action = onJump
        dismiss()
        action()
    }

    fun dismiss() {
        job?.cancel()
        job = null
        request = null
        onJump = {}
    }
}

/** A [ReplyPeekState] scoped to the calling screen; [loader] null = guest mode (no loads). */
@Composable
internal fun rememberReplyPeekState(loader: ReplyPeekLoader?): ReplyPeekState {
    val scope = rememberCoroutineScope()
    // Keyed on whether a loader exists, not on its identity: callers pass a fresh bound
    // reference (`repo::peekPost`) on every recomposition, which must not reset an open sheet.
    val currentLoader by rememberUpdatedState(loader)
    val canLoad = loader != null
    return remember(scope, canLoad) {
        val forwarding: ReplyPeekLoader = { chatId, messageId -> currentLoader?.invoke(chatId, messageId) }
        ReplyPeekState(scope = scope, loader = forwarding.takeIf { canLoad })
    }
}

/**
 * Opens the peek for [post]'s reply. The parent is taken from [loaded] (the screen's own
 * list) when it is there, and the continuation count comes ONLY from [loaded] — never a
 * request. A hand-picked quote is lit again on the jump: the sheet's own card may already
 * have used the highlight up. Returns false when nothing can be shown (see
 * [ReplyPeekState.open]); the caller then runs [onJump] itself.
 */
internal fun ReplyPeekState.openFor(
    post: TimelinePost,
    loaded: List<TimelinePost>,
    onJump: () -> Unit,
): Boolean {
    val reply = post.reply ?: return false
    val chatId = reply.replyToChatId
    val messageId = reply.replyToMessageId
    val known = loaded.firstOrNull { it.chatId == chatId && (it.id == messageId || messageId in it.albumMessageIds) }
    val parentIds = known?.albumMessageIds.orEmpty().toSet() + messageId
    val continuations = loaded.count { candidate ->
        val r = candidate.reply
        r != null && r.replyToChatId == chatId && r.replyToMessageId in parentIds
    }
    return open(chatId, messageId, continuations, known) {
        if (reply.isQuote) QuoteHighlights.show(chatId, messageId, reply.excerpt)
        onJump()
    }
}

/**
 * The parent post of a tapped reply quote, read-only and expanded, with "N continuations in
 * the channel" (from [ReplyPeekRequest.continuations], hidden at 0), "Close" and "Go to post".
 * A parent that fails to load says so and still offers the jump — the destination screen may
 * well reach it.
 *
 * Composed at SCREEN level, never inside a list row: the heavy-singleton CompositionLocals
 * PostCard reads (media cache, custom emoji, player pool, read cursors, name palette, reaction
 * artwork …) reach the sheet's window through the parent composition context ModalBottomSheet
 * creates, while the row-scoped ones are reset by [ProvideStandalonePostCard].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReplyPeekSheet(state: ReplyPeekState, modifier: Modifier = Modifier) {
    val request = state.request ?: return
    val phase = state.phase
    ModalBottomSheet(
        onDismissRequest = state::dismiss,
        modifier = modifier,
        sheetState = rememberExpandedSheetState(),
        // The feed's own canvas, so the card reads exactly as it does in the list.
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            when (phase) {
                ReplyPeekPhase.Loading -> {
                    val showSkeleton = rememberDeferredLoading(
                        pending = true,
                        key = request,
                        graceMs = SCREEN_MOUNT_GRACE_MS,
                    )
                    Box(Modifier.fillMaxWidth().height(PEEK_SKELETON_HEIGHT)) {
                        if (showSkeleton) SkeletonFeed(rowCount = 1)
                    }
                }
                is ReplyPeekPhase.Loaded -> ProvideStandalonePostCard {
                    PostCard(
                        post = phase.post,
                        interactions = PostInteractions.Noop,
                        clickable = false,
                        actionsEnabled = false,
                        expanded = true,
                    )
                }
                ReplyPeekPhase.Failed -> Text(
                    text = stringResource(R.string.reply_peek_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.xl),
                )
            }
        }
        if (request.continuations > 0) {
            Text(
                text = pluralStringResource(
                    R.plurals.reply_peek_continuations,
                    request.continuations,
                    request.continuations,
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.sm),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm, Alignment.End),
        ) {
            TextButton(onClick = state::dismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.reply_peek_close))
            }
            FilledTonalButton(onClick = state::jump, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.reply_peek_go_to_post))
            }
        }
    }
}

/**
 * Renders a [PostCard] outside any list row: resets the row-scoped locals a list provides per
 * item, so a card drawn in a sheet doesn't autoplay as the "centred" row, flash the jump
 * highlight, or route "Show more" to the screen's full-post opener — it expands in place.
 * Heavy singletons are NOT re-provided: they already flow in from the screen's composition.
 */
@Composable
internal fun ProvideStandalonePostCard(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalIsCenteredItem provides NotCentered,
        LocalIsHighlightedItem provides false,
        LocalShowFullPost provides null,
        LocalInlineExpansion provides null,
        LocalFeedAnnotations provides null,
        content = content,
    )
}

private val NotCentered = mutableStateOf(false)

/** Height reserved while the parent loads: one skeleton row, so the sheet doesn't jump. */
private val PEEK_SKELETON_HEIGHT = 320.dp
