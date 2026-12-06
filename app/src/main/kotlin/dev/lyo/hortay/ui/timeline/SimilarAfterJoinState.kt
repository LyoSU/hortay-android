package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.lyo.hortay.R
import dev.lyo.hortay.data.discover.ChannelDiscoveryRepository
import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.ui.channels.SimilarChannelCards
import dev.lyo.hortay.ui.channels.visibleSimilar
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.rememberGlassStyle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * "Similar channels" shown on a channel screen right after the reader joins it or starts
 * reading it without joining — the moment they have just said "more like this".
 *
 * Budget: [request] is called once per such tap that succeeded, and the lookup is
 * [ChannelDiscoveryRepository.similarAfterAction] — at most ONE `GetChatSimilarChats`, none
 * while FLOOD_WAIT is armed or when TDLib already knows locally that the channel has no
 * similar ones. Nothing is fetched on opening a channel, scrolling or in the background.
 * State lives for this screen visit only: leaving the channel forgets it, so there is no
 * session state to wipe on logout (the repository's cache is wiped there).
 */
@Stable
internal class SimilarAfterJoinState {
    var requested by mutableStateOf(false)
        private set
    var dismissed by mutableStateOf(false)
        private set

    fun request() {
        requested = true
    }

    fun dismiss() {
        dismissed = true
    }
}

/**
 * The strip's state and its channels for [chatId]: empty until [SimilarAfterJoinState.request],
 * then the similar list without the channel itself, channels the account has joined and
 * channels it reads without joining ([followedIds]), capped at [SIMILAR_STRIP_MAX].
 */
@Composable
internal fun rememberSimilarAfterJoin(
    chatId: Long,
    discovery: ChannelDiscoveryRepository?,
    followedIds: ImmutableSet<Long>,
): Pair<SimilarAfterJoinState, ImmutableList<DiscoverChannel>> {
    val state = remember(chatId) { SimilarAfterJoinState() }
    val all by produceState<ImmutableList<DiscoverChannel>>(persistentListOf(), chatId, discovery, state.requested) {
        if (state.requested && discovery != null) {
            value = discovery.similarAfterAction(chatId).toImmutableList()
        }
    }
    val shown = remember(all, followedIds, chatId) {
        visibleSimilar(all, followedIds, chatId).take(SIMILAR_STRIP_MAX).toImmutableList()
    }
    return state to shown
}

/**
 * The strip itself: a frosted panel at the bottom of the channel screen, where the join bar
 * was, with a "Similar channels" heading, a close button (hides it for this visit) and the
 * [SimilarChannelCards] row. Same glass material and bottom placement as [ChannelJoinBar],
 * so the bar sliding out and the strip sliding in read as one surface changing content.
 * [bottomInset] is the screen's bottom content padding; the measured height of this
 * composable is its full footprint, which the caller uses as the list's bottom padding.
 * The panel keeps the join bar's 16 dp side margins; inside it the heading and the first
 * card share one 16 dp start edge, and the compact cards keep the whole panel low.
 */
@Composable
internal fun ChannelSimilarStrip(
    visible: Boolean,
    channels: ImmutableList<DiscoverChannel>,
    bottomInset: Dp,
    backdrop: HazeState?,
    onJoin: suspend (DiscoverChannel) -> Boolean,
    onOpen: (Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val glass = rememberGlassStyle()
    val fallback = MaterialTheme.colorScheme.surfaceContainer
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
        exit = slideOutVertically(motion.fastSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = bottomInset + 10.dp)
                .wrapContentWidth(Alignment.CenterHorizontally)
                .widthIn(max = GlassPillMaxWidth)
                .fillMaxWidth()
                .clip(StripShape)
                .then(
                    if (backdrop != null) Modifier.hazeBlur(input = HazeInput.Sources(backdrop), style = glass)
                    else Modifier.background(fallback),
                )
                .border(width = 0.5.dp, color = hairline, shape = StripShape)
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.channels_similar_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                IconButton(onClick = onDismiss) {
                    Symbol(
                        name = "close",
                        contentDescription = stringResource(R.string.similar_strip_hide),
                        size = 20.dp,
                    )
                }
            }
            SimilarChannelCards(
                channels = channels,
                onJoin = onJoin,
                onOpen = onOpen,
                // 16 dp: the first card's edge lines up with the heading's text.
                contentPadding = PaddingValues(horizontal = 16.dp),
            )
        }
    }
}

/** Most cards the strip shows. */
internal const val SIMILAR_STRIP_MAX = 10

private val StripShape = RoundedCornerShape(24.dp)
