package dev.lyo.hortay.ui.channels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.ui.discover.SubscribeButton
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.timeline.formatSubscribers
import kotlinx.collections.immutable.ImmutableList

/**
 * A horizontally scrolling row of compact channel cards — a small avatar at the start, the
 * title (up to two lines) with the subscriber count under it when TDLib knows it, and a
 * small tonal Join at the end ([SubscribeButton] in its compact size: spinner, then a check).
 * A tap on the card itself opens the channel when [onOpen] is set. Shared by the
 * similar-channels strip on the channel screen and the empty feed's recommendations.
 *
 * Quiet by design: tonal cards on `surfaceContainerHigh`, no outline, no shadow, no
 * expressive motion — it is a suggestion next to the content, not a call to action.
 *
 * Even by construction: every card has the same fixed width and reserves the height of a
 * two-line title plus the count line ([reservedTextHeight], in sp, so it grows with the
 * font scale), so a wrapping title never makes one card taller than its neighbours; avatar,
 * text block and Join are centred on the same axis in every card. An earlier vertical card
 * (avatar over title over a 40 dp round button) took about a third of the screen and its
 * height followed each title. The width leaves a deliberate peek of the next card on a
 * phone, which says the row scrolls; [LazyRow] mirrors the order in right-to-left locales.
 */
@Composable
internal fun SimilarChannelCards(
    channels: ImmutableList<DiscoverChannel>,
    onJoin: suspend (DiscoverChannel) -> Boolean,
    onOpen: ((Long) -> Unit)?,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
) {
    val textBlockHeight = reservedTextHeight()
    LazyRow(
        modifier = modifier,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(CARD_GAP),
    ) {
        items(items = channels, key = { it.chatId }, contentType = { "similar_card" }) { channel ->
            val join = remember(channel.chatId, onJoin) { suspend { onJoin(channel) } }
            val open = onOpen?.let { o -> remember(channel.chatId, o) { { o(channel.chatId) } } }
            SimilarChannelCard(channel = channel, textBlockHeight = textBlockHeight, onJoin = join, onOpen = open)
        }
    }
}

/** Height of a two-line title plus the count line, so every card is as tall as the tallest. */
@Composable
private fun reservedTextHeight(): Dp {
    val typography = MaterialTheme.typography
    return with(LocalDensity.current) {
        (typography.labelLarge.lineHeight * 2).toDp() + typography.labelSmall.lineHeight.toDp()
    }
}

@Composable
private fun SimilarChannelCard(
    channel: DiscoverChannel,
    textBlockHeight: Dp,
    onJoin: suspend () -> Boolean,
    onOpen: (() -> Unit)?,
) {
    val openLabel = stringResource(R.string.similar_open_channel)
    Row(
        modifier = Modifier
            .width(CARD_WIDTH)
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (onOpen != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen)
                } else {
                    Modifier
                },
            )
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TdAvatar(
            name = channel.title,
            thumb = channel.avatarThumb,
            fileId = channel.avatarFileId,
            size = AVATAR_SIZE,
            peerId = channel.chatId,
        )
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = textBlockHeight),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = channel.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val subscribers = channel.subscribers?.let { formatSubscribers(it) }
            if (subscribers != null) {
                val spoken = stringResource(R.string.channels_subscribers, subscribers)
                Text(
                    text = subscribers,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.semantics { contentDescription = spoken },
                )
            }
        }
        SubscribeButton(
            label = stringResource(R.string.discover_subscribe),
            subscribedLabel = stringResource(R.string.discover_subscribed),
            enabled = !channel.isMember,
            onAction = onJoin,
            compact = true,
        )
    }
}

private val CARD_WIDTH = 208.dp
private val CARD_GAP = 8.dp
private val AVATAR_SIZE = 36.dp
private val CardShape = RoundedCornerShape(16.dp)
