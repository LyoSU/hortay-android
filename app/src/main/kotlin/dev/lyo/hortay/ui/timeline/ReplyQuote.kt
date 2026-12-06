@file:Suppress("MatchingDeclarationName")

package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ReplyPreview
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.ui.components.ACCENT_LINE_WIDTH
import dev.lyo.hortay.ui.components.AccentFrame
import dev.lyo.hortay.ui.components.AccentFrameDefaults
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.theme.rememberPeerAccent
import dev.lyo.hortay.ui.util.ShortDateFormatter
import dev.lyo.hortay.ui.util.rememberShortDateFormatter

/**
 * How a [ReplyQuote] sits in its surface.
 *
 *  - [Card]: the merged feed and comments, where neighbouring rows come from different chats or
 *    people — a neutral `surfaceContainer` tile that reads as "context", not as content.
 *  - [Line]: the channel screen, where every post shares one channel and the reply only has to
 *    say which earlier post it answers — a quiet single row with no background or accent bar.
 */
enum class ReplyStyle { Card, Line }

/**
 * The ONE reply quote of the app: the feed, the channel screen and the comments thread all draw
 * a post's or a comment's reply through it, so they never drift apart again (PostCard and
 * CommentsScreen each used to carry their own copy).
 *
 * Colour rule: a reply to ANOTHER chat (`reply.replyToChatId != hostChatId`) is the only case
 * that names its author, and it does so in the replied peer's Telegram colour inside the app's
 * [AccentFrame] (the frame block quotes and link previews share) — whatever [style], because
 * leaving the current chat is the one thing the reader must see at a glance. A same-chat reply
 * never names the author nor wears an accent: the header right above already says who posted,
 * and an identical coloured name on every reply of a channel was noise. It shows the parent's
 * short date instead — the cue that tells "answers yesterday's post" from "answers last
 * month's". `reply.date == 0` (unknown) drops the date.
 *
 * No thread connector and no reply grouping exist anywhere any more: every reply shows its own
 * quote, even right under its parent. Dropping the quote on a run of replies (the former
 * `PostChain`) lost the way back to the parent once it scrolled off, and the thin connector was
 * too faint to carry that meaning on its own.
 *
 * A hand-picked quote (TDLib `quote`, [ReplyPreview.isQuote]) is content the author chose, so it
 * keeps a quote mark and up to [QUOTE_MAX_LINES] lines in either style.
 *
 * Accessibility: the whole quote is ONE button — its children are replaced by a single
 * description ("Reply to the post from 28 Nov: …") with an explicit click label, instead of
 * TalkBack stepping through an arrow, a date and an ellipsised excerpt.
 *
 * @param hostChatId chat of the post or comment that carries the reply.
 * @param monochrome draw a cross-chat reply without the peer colour (an archived tombstone).
 * @param namesAuthor always name the replied-to author, as a cross-chat reply does. Comments set
 *   it: every comment of a thread shares one discussion chat, yet the quoted person is exactly
 *   what the reader needs there, unlike a channel whose posts all have the same author.
 * @param dateFormatter hoistable so a list can share one instance; the default is remembered.
 */
@Composable
internal fun ReplyQuote(
    reply: ReplyPreview,
    hostChatId: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ReplyStyle = ReplyStyle.Card,
    monochrome: Boolean = false,
    namesAuthor: Boolean = false,
    dateFormatter: ShortDateFormatter = rememberShortDateFormatter(),
) {
    val isForeign = namesAuthor || reply.replyToChatId != hostChatId
    val date = if (reply.date > 0) dateFormatter.format(reply.date.toLong()) else null
    // A parent TDLib knows nothing about (deleted, never cached) leaves no text, kind or date;
    // a bare arrow then read as a glitch, so it names what it points to instead.
    val body = reply.excerpt.ifBlank { reply.mediaKind.label() }
        .ifBlank { if (date == null) stringResource(R.string.reply_quote_unknown) else "" }
    val description = when {
        isForeign -> stringResource(R.string.reply_quote_cd_foreign, reply.authorName, body)
        date != null -> stringResource(R.string.reply_quote_cd_dated, date, body)
        else -> stringResource(R.string.reply_quote_cd, body)
    }
    val clickLabel = stringResource(R.string.reply_quote_open_label)
    val shape: Shape = when {
        isForeign -> MaterialTheme.shapes.extraSmall
        style == ReplyStyle.Card -> CARD_SHAPE
        else -> MaterialTheme.shapes.small
    }
    // One semantics node for the whole quote: the clickable (inside the clip, so the ripple
    // follows [shape]) gives it the button role, the action and its label; the clearing node
    // after it replaces the children's arrow / date / excerpt with one description.
    val interactive = modifier
        .fillMaxWidth()
        .clip(shape)
        .clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
        .clearAndSetSemantics { contentDescription = description }

    when {
        isForeign -> ForeignReply(reply, body, monochrome, interactive)
        style == ReplyStyle.Card -> CardReply(reply, body, date, interactive)
        else -> LineReply(reply, body, date, interactive)
    }
}

/** Another chat's post: [AccentFrame] in the replied peer's colour, its avatar and name. */
@Composable
private fun ForeignReply(reply: ReplyPreview, body: String, monochrome: Boolean, modifier: Modifier) {
    val frameAccent = rememberFrameAccent(rememberPeerAccent(reply.nameColor.takeUnless { monochrome }))
    AccentFrame(
        accent = frameAccent,
        modifier = modifier,
        contentPadding = PaddingValues(
            start = ACCENT_LINE_WIDTH + AccentFrameDefaults.LineGap,
            end = AccentFrameDefaults.VerticalPadding,
            top = AccentFrameDefaults.VerticalPadding,
            bottom = AccentFrameDefaults.VerticalPadding,
        ),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    reply.otherChannelAvatar?.let { avatar ->
                        TdAvatar(
                            name = reply.authorName,
                            thumb = avatar.thumb,
                            fileId = avatar.fileId,
                            size = FOREIGN_AVATAR_SIZE,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = reply.authorName,
                        style = MaterialTheme.typography.labelMedium,
                        color = frameAccent.color1,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ReplyBody(
                    reply = reply,
                    body = body,
                    maxLines = if (reply.isQuote) QUOTE_MAX_LINES else 1,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            reply.mediaThumb?.let { ReplyThumb(it, CARD_THUMB_SIZE, Modifier.padding(start = HORIZONTAL_GAP)) }
        }
    }
}

/** Same-chat reply in the feed / comments: a neutral tile, date line over a 2-line excerpt. */
@Composable
private fun CardReply(reply: ReplyPreview, body: String, date: String?, modifier: Modifier) {
    Row(
        modifier = modifier
            // One tone above surfaceContainerLow, so the tile still shows inside an opened
            // List / Big photos row, whose frame is surfaceContainerLow.
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!reply.isQuote && body.isNotBlank()) {
            // No name to head the tile: the arrow, the date and the excerpt run as one text,
            // so a short reply is one line instead of an arrow alone above its excerpt.
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Top) {
                Box(modifier = Modifier.padding(top = 3.dp)) { ReplyArrow(size = 14.dp) }
                Spacer(Modifier.width(6.dp))
                val dateColor = MaterialTheme.colorScheme.onSurfaceVariant
                val dateSize = MaterialTheme.typography.labelSmall.fontSize
                Text(
                    text = remember(date, body, dateColor, dateSize) {
                        buildAnnotatedString {
                            if (date != null) {
                                withStyle(SpanStyle(color = dateColor, fontSize = dateSize)) { append(date) }
                                append("  ")
                            }
                            append(body)
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = CARD_EXCERPT_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            reply.mediaThumb?.let { ReplyThumb(it, CARD_THUMB_SIZE, Modifier.padding(start = HORIZONTAL_GAP)) }
            return@Row
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ReplyArrow(size = 14.dp)
                if (date != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = date,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            ReplyBody(
                reply = reply,
                body = body,
                maxLines = if (reply.isQuote) QUOTE_MAX_LINES else CARD_EXCERPT_LINES,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        reply.mediaThumb?.let { ReplyThumb(it, CARD_THUMB_SIZE, Modifier.padding(start = HORIZONTAL_GAP)) }
    }
}

/**
 * Same-chat reply on the channel screen: one quiet row — arrow, optional tiny thumbnail, date,
 * excerpt. A hand-picked quote drops below the row so its lines get the full width.
 */
@Composable
private fun LineReply(reply: ReplyPreview, body: String, date: String?, modifier: Modifier) {
    Column(
        modifier = modifier
            .heightIn(min = LINE_MIN_HEIGHT)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ReplyArrow(size = 16.dp)
            reply.mediaThumb?.let { ReplyThumb(it, LINE_THUMB_SIZE, Modifier.padding(start = HORIZONTAL_GAP)) }
            if (date != null) {
                Spacer(Modifier.width(HORIZONTAL_GAP))
                Text(
                    text = date,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (!reply.isQuote && body.isNotBlank()) {
                Spacer(Modifier.width(HORIZONTAL_GAP))
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (reply.isQuote) {
            ReplyBody(
                reply = reply,
                body = body,
                maxLines = QUOTE_MAX_LINES,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/**
 * The excerpt line(s): a quote mark before a hand-picked quote, the parent's media-kind glyph
 * when the excerpt is only the kind label ("Photo"), else the bare text.
 */
@Composable
private fun ReplyBody(
    reply: ReplyPreview,
    body: String,
    maxLines: Int,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    if (body.isBlank()) return
    Row(modifier = modifier, verticalAlignment = Alignment.Top) {
        val glyph = when {
            reply.isQuote -> "format_quote"
            reply.excerpt.isBlank() -> reply.mediaKind.symbolName()
            else -> null
        }
        if (glyph != null) {
            Symbol(
                name = glyph,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 14.dp,
                modifier = Modifier.padding(top = 3.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = body,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ReplyArrow(size: Dp) {
    // `reply` is auto-mirrored (sym_reply.xml), so it points the right way in RTL.
    Symbol(name = "reply", tint = MaterialTheme.colorScheme.primary, size = size)
}

@Composable
private fun ReplyThumb(media: TdMedia, size: Dp, modifier: Modifier = Modifier) {
    val shape = if (size <= LINE_THUMB_SIZE) RoundedCornerShape(4.dp) else MaterialTheme.shapes.small
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            // Photographic content: the hairline frame on the same shape it clips to, so a pale
            // picture doesn't dissolve into the tile behind it.
            .mediaFrame(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        TdMediaImage(media = media, contentDescription = null, modifier = Modifier.fillMaxSize())
    }
}

/** Lines of a hand-picked quote, in every style. */
private const val QUOTE_MAX_LINES = 3

/** Lines of a plain parent excerpt in the [ReplyStyle.Card] tile. */
private const val CARD_EXCERPT_LINES = 2

private val CARD_SHAPE = RoundedCornerShape(12.dp)
private val CARD_THUMB_SIZE = 36.dp
private val LINE_THUMB_SIZE = 20.dp
private val LINE_MIN_HEIGHT = 40.dp
private val FOREIGN_AVATAR_SIZE = 16.dp
private val HORIZONTAL_GAP = 8.dp
