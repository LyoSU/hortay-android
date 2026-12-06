package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable
import org.drinkless.tdlib.TdApi

/**
 * The reader-facing side of a message: its content, inline keyboard and save protection,
 * after `Message.ephemeral_content` is taken into account. [original] is non-null only
 * when a bot replaced the post for this reader (see [TimelinePost.ephemeralOriginal]).
 */
@Immutable
data class VisibleContent(
    val content: PostContent,
    val inlineKeyboard: InlineKeyboard?,
    val protectedContent: Boolean,
    val original: PublishedOriginal?,
)

/**
 * TDLib's ephemeral message content (td_api.tl `ephemeralMessageContent`): a version of a
 * message "visible only to the current user" that "must be shown instead of the regular
 * content" — in practice a bot answering a tap on its inline button by replacing the post
 * for this reader alone (`replyToCallbackQueryWithEphemeralMessage`).
 *
 * Privacy rule (ARCHITECTURE.md → "Ephemeral content"): it is display only. It is never an
 * edit (no edited mark, no revision count), never archived (the recorder reads
 * `TdApi.Message.content`, which ephemeral content leaves untouched), never fed to Top
 * stories / feed grouping / topics / filters / the widget (they read
 * [TimelinePost.publishedContent]), and reverted only by TDLib — on
 * `updateMessageEphemeralContent(null)`, which `DeleteMessageEphemeralContent` triggers
 * when the reader taps "Show original".
 *
 * Every function here except [visibleOf] / [viewOf] (which map, off the CAS loop) is a pure
 * function of its arguments, safe inside `MutableStateFlow.update`.
 */
internal object EphemeralContent {

    /** The reader-facing side of [message], mapped once per message. */
    fun visibleOf(message: TdApi.Message, res: StringResolver): VisibleContent {
        val ephemeral = message.ephemeralContent
        if (ephemeral == null) {
            return VisibleContent(
                content = MessageContentMapper.map(message.content, res),
                inlineKeyboard = InlineKeyboardMapper.map(message.replyMarkup, message.id),
                protectedContent = !message.canBeSaved,
                original = null,
            )
        }
        val view = viewOf(ephemeral, message.id, res)
        return VisibleContent(
            content = view.content,
            inlineKeyboard = view.inlineKeyboard,
            protectedContent = view.protectedContent,
            original = PublishedOriginal(
                content = MessageContentMapper.map(message.content, res),
                inlineKeyboard = InlineKeyboardMapper.map(message.replyMarkup, message.id),
                protectedContent = !message.canBeSaved,
            ),
        )
    }

    /**
     * Maps a live `updateMessageEphemeralContent` payload ahead of the CAS loop. The
     * returned value carries no [VisibleContent.original] — [apply] takes it from the post.
     */
    fun viewOf(ephemeral: TdApi.EphemeralMessageContent, messageId: Long, res: StringResolver): VisibleContent =
        VisibleContent(
            content = MessageContentMapper.map(ephemeral.content, res),
            inlineKeyboard = InlineKeyboardMapper.map(ephemeral.replyMarkup, messageId),
            protectedContent = !ephemeral.canBeSaved,
            original = null,
        )

    /**
     * Shows [view] on [post] (null = back to what the channel published). Leaves
     * `editDate` / `revisionCount` alone: this is not an edit. A post already showing a
     * private version keeps its stored original, so a second private version never
     * becomes the "original".
     */
    fun apply(post: TimelinePost, view: VisibleContent?): TimelinePost {
        if (view == null) {
            val original = post.ephemeralOriginal ?: return post
            return post.copy(
                content = original.content,
                inlineKeyboard = original.inlineKeyboard,
                protectedContent = original.protectedContent,
                ephemeralOriginal = null,
            )
        }
        return post.copy(
            content = view.content,
            inlineKeyboard = view.inlineKeyboard,
            protectedContent = view.protectedContent,
            ephemeralOriginal = post.ephemeralOriginal ?: PublishedOriginal(
                content = post.content,
                inlineKeyboard = post.inlineKeyboard,
                protectedContent = post.protectedContent,
            ),
        )
    }

    /**
     * The channel changed the published content (`updateMessageContent`). While the reader
     * sees a private version, the change lands in the stored original and shows on revert.
     */
    fun withPublishedContent(post: TimelinePost, content: PostContent): TimelinePost {
        val original = post.ephemeralOriginal ?: return post.copy(content = content)
        return post.copy(ephemeralOriginal = original.copy(content = content))
    }

    /** Same as [withPublishedContent] for the channel's inline keyboard (`updateMessageEdited`). */
    fun withPublishedKeyboard(post: TimelinePost, keyboard: InlineKeyboard?): TimelinePost {
        val original = post.ephemeralOriginal ?: return post.copy(inlineKeyboard = keyboard)
        return post.copy(ephemeralOriginal = original.copy(inlineKeyboard = keyboard))
    }
}
