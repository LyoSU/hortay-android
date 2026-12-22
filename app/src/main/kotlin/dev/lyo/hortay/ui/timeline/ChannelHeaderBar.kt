@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.components.TopBarEdgeTail
import dev.lyo.hortay.ui.components.rememberTopBarIslandPresence
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.theme.scrollEdgeFade
import kotlin.math.roundToInt

/**
 * Shared chat-screen header used by both TDLib-mode [ChannelScreen] and guest-mode
 * `WebChannelScreen`. Renders the canonical M3 Compact (Small TopAppBar, 64 dp)
 * with a single tappable title row containing:
 *
 *   - 40 dp circular avatar (Telegram-Android / X chat-screen sizing)
 *   - Title (titleMedium, single line, ellipsis)
 *   - Subtitle (bodySmall, onSurfaceVariant, optional)
 *
 * The whole row is one clickable affordance — same UX Telegram-Android offers
 * (tap channel name / avatar opens info). Being a control, it turns into a pill island
 * hugging its content when posts scroll under the bar, together with the bar's buttons
 * ([HortayTopBar]); at rest it is plain text on the canvas. The avatar source is mode-specific
 * ([ChannelHeaderAvatar.Td] for TDLib's 3-tier minithumb→file→letter pipeline,
 * [ChannelHeaderAvatar.WebUrl] for Coil-loaded t.me/s/ CDN URLs), but the rest
 * of the bar is identical — single source of truth for chat-screen chrome.
 *
 * This file deliberately lives in `ui/timeline` rather than `ui/components`
 * because the avatar variants couple it to TDLib's [TdAvatar] and the guest-mode
 * URL fallback — moving it to `components` would force `components` to depend on
 * media/data symbols it otherwise stays clean of.
 */
@Immutable
sealed interface ChannelHeaderAvatar {
    val name: String

    /** TDLib avatar: 3-tier ladder driven by [TdAvatar] (minithumb → file → letter). */
    @Immutable
    data class Td(
        val fileId: Int?,
        val thumb: ByteArray?,
        override val name: String,
    ) : ChannelHeaderAvatar {
        // ByteArray equality is reference-based by default; ChannelHeaderAvatar
        // instances thread through Compose stability, so explicit content
        // equality keeps recomposition skippable when the same thumb bytes
        // arrive in a different instance.
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Td) return false
            return fileId == other.fileId && name == other.name &&
                ((thumb == null && other.thumb == null) ||
                    (thumb != null && other.thumb != null && thumb.contentEquals(other.thumb)))
        }
        override fun hashCode(): Int {
            var result = fileId ?: 0
            result = 31 * result + (thumb?.contentHashCode() ?: 0)
            result = 31 * result + name.hashCode()
            return result
        }
    }

    /** Guest-mode avatar: HTTPS URL to a t.me CDN-served image; loaded via Coil. */
    @Immutable
    data class WebUrl(val url: String?, override val name: String) : ChannelHeaderAvatar
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelHeaderBar(
    titleText: String,
    subtitleText: String?,
    /**
     * Optional avatar slot. `null` hides the disc + its spacing entirely so the
     * title row hugs the navigation icon. Channel-detail screens pass null
     * because the user is already inside the channel — repeating the avatar
     * next to the back-arrow is redundant chrome. Other surfaces (channel
     * lists, search hits) keep it for identity.
     */
    avatar: ChannelHeaderAvatar?,
    onBack: () -> Unit,
    onTitleTap: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // The title row is the only way into channel info, so it says so: TalkBack reads
    // "<title>, <subtitle>, button, double-tap to open channel info".
    val infoLabel = stringResource(R.string.channel_info_action)
    // The title row is a control, so it becomes an island with the bar's buttons. The pill
    // hugs its content and never stretches across the bar; the name still ellipsizes when
    // the bar runs out of room (weight without fill).
    val presence = rememberTopBarIslandPresence(scrollBehavior)
    val island = islandContainerColor()
    val outline = MaterialTheme.colorScheme.outlineVariant
    HortayTopBar(
        size = HortayTopBarSize.Compact,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .islandSurface(
                        container = island,
                        outline = outline,
                        shape = CircleShape,
                        presence = { presence.value },
                    )
                    .clip(CircleShape)
                    .clickable(onClickLabel = infoLabel, role = Role.Button, onClick = onTitleTap)
                    .padding(start = if (avatar != null) 4.dp else 16.dp, end = 16.dp),
            ) {
                if (avatar != null) {
                    ChannelHeaderAvatarSlot(avatar)
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Always render the subtitle slot, even when the value
                    // hasn't arrived yet — an empty Text still occupies one
                    // line of the bodySmall style, so the title row's
                    // intrinsic height stays constant across the
                    // null → subscriber-count transition. Without this, the
                    // Column is single-line until [channelSubscribers]
                    // resolves; the M3 Compact TopAppBar then centers that
                    // single line vertically inside the 64 dp slot and
                    // visibly shifts the title upward the moment the
                    // subscriber count lands ("назва по центру а потім
                    // зміщається через це"). Reserved slot kills the CLS.
                    Text(
                        text = subtitleText.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Symbol(
                    name = "arrow_back",
                    contentDescription = stringResource(R.string.action_back),
                )
            }
        },
        actions = actions,
        scrollBehavior = scrollBehavior,
        // The wrapper ([ChannelTopBarColumn]) owns the status-bar inset, so only the sides
        // remain: in landscape with 3-button navigation or a short-edge cutout the back
        // arrow and actions would otherwise sit under the system bar / cutout.
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        // ... and the scroll edge, drawn once for the whole column.
        scrollEdge = false,
    )
}

@Composable
private fun ChannelHeaderAvatarSlot(avatar: ChannelHeaderAvatar) {
    when (avatar) {
        is ChannelHeaderAvatar.Td -> TdAvatar(
            name = avatar.name,
            thumb = avatar.thumb,
            fileId = avatar.fileId,
            size = 40.dp,
        )
        // Guest mode: the t.me CDN photo over the same letter avatar as everywhere else.
        is ChannelHeaderAvatar.WebUrl -> TdAvatar(
            name = avatar.name,
            thumb = null,
            fileId = null,
            size = 40.dp,
            remoteUrl = avatar.url,
        )
    }
}

/**
 * The channel header's search mode, in both the signed-in channel screen and the guest one:
 * Back closes the search, the field fills the title slot. The caller swaps it with
 * [ChannelHeaderBar] and owns the query.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    HortayTopBar(
        size = HortayTopBarSize.Compact,
        title = {
            val focusRequester = remember { FocusRequester() }
            // Back from an opened result finds its query here: the results stay in view, keyboard down.
            LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focusRequester.requestFocus() } }
            // The field sits in a pill island filling the title slot: the material and
            // height of the channel's title pill ([ChannelHeaderBar]), but always drawn —
            // a text field needs its container at rest too. The clear button rides inside
            // the pill, so the actions slot stays empty and draws no island; the end
            // padding puts the pill's edge 16 dp from the screen edge, where the actions
            // island would sit (Material's 4 dp on the empty actions slot and 4 dp on
            // the title slot's end + 8 dp).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .islandSurface(
                        container = islandContainerColor(),
                        outline = MaterialTheme.colorScheme.outlineVariant,
                        shape = CircleShape,
                    )
                    .clip(CircleShape)
                    // A tap on the pill's padding focuses the field instead of falling
                    // through to the posts under the bar.
                    .pointerInput(focusRequester) {
                        detectTapGestures { runCatching { focusRequester.requestFocus() } }
                    }
                    .padding(start = 16.dp, end = if (query.isNotEmpty()) 0.dp else 16.dp),
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    textStyle = MaterialTheme.typography.titleMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.timeline_search_in_channel),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester),
                )
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            onQueryChange("")
                            // Clearing means typing another word, also after Back from a result.
                            runCatching { focusRequester.requestFocus() }
                            keyboard?.show()
                        },
                    ) {
                        Symbol(
                            name = "close",
                            contentDescription = stringResource(R.string.action_clear),
                        )
                    }
                }
            }
        },
        navigationIcon = {
            // Search-mode back-arrow collapses the search overlay back to
            // the normal channel header — it does NOT pop the channel
            // off the back-stack. Standard chat-search UX (TG / X / Gmail
            // all do this) — back-arrow + search-overlay = close overlay,
            // back-arrow + normal-state = pop screen. The system-back
            // gesture is wired the same way via a leaf-scoped BackHandler in
            // each channel screen.
            IconButton(onClick = onClose) {
                Symbol(
                    name = "arrow_back",
                    contentDescription = stringResource(R.string.action_back),
                )
            }
        },
        scrollBehavior = scrollBehavior,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
        // [ChannelTopBarColumn] draws the scroll edge for the whole header.
        scrollEdge = false,
    )
}

/**
 * Status-bar-inclusive wrapper for a pinned chat-screen top bar. Hosts the
 * status-bar inset strip, [bar] and the optional [pinned] card in ONE column, and
 * owns the scroll edge of the whole block (the bars inside pass `scrollEdge = false`).
 *
 * The status-bar strip and the bar row are always the canvas (`background`), so the
 * plain-text parts of the header stay readable over scrolled posts. While content is
 * scrolled under the bar (the same signal and timing as the bar's islands,
 * [rememberTopBarIslandPresence]) the canvas fades out below the bar row: across the
 * [pinned] card's height when there is one, so the card floats over dissolving posts,
 * else over a [TopBarEdgeTail] tail past the column's bottom. At rest the fade is not
 * drawn — the tail would veil the first post.
 *
 * History: the column used to crossfade `background → surfaceContainer` as one tinted
 * surface, because tinting only the bar left an untinted status-bar strip above it that
 * read as a seam (owner device report). With no tint there is no seam; the column still
 * owns the status-bar inset so the strip and the bar never come apart. Used by both
 * TDLib-mode [ChannelScreen] and guest-mode `WebChannelScreen` (guest parity).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelTopBarColumn(
    scrollBehavior: TopAppBarScrollBehavior,
    pinned: (@Composable () -> Unit)? = null,
    bar: @Composable () -> Unit,
) {
    val presence = rememberTopBarIslandPresence(scrollBehavior)
    val canvas = MaterialTheme.colorScheme.background
    // Bottom of the bar row in the column, px; written on placement, read in draw.
    val barBottom = remember { mutableIntStateOf(0) }
    Column(
        modifier = Modifier
            .scrollEdgeFade(
                canvas = canvas,
                tail = if (pinned == null) TopBarEdgeTail else 0.dp,
                presence = { presence.value },
                solidHeight = { barBottom.intValue.toFloat() },
            )
            .drawBehind {
                drawRect(canvas, size = Size(size.width, barBottom.intValue.toFloat().coerceAtMost(size.height)))
            },
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars),
        )
        Box(
            modifier = Modifier.onPlaced { coordinates ->
                barBottom.intValue = coordinates.positionInParent().y.roundToInt() + coordinates.size.height
            },
        ) {
            bar()
        }
        pinned?.invoke()
    }
}
