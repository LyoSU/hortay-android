@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.discover

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import dev.lyo.hortay.ui.util.rememberReducedMotion
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.animatorDurationScale
import dev.lyo.hortay.data.discover.ChannelCardData
import dev.lyo.hortay.data.discover.SuggestedGroup
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import kotlinx.coroutines.launch

/**
 * State text of the action button while its request is in flight, for hosts whose action is
 * not "join": guest mode adds a channel to a local list, so it announces "Adding…" instead of
 * the default "Joining…". Null keeps the default.
 */
val LocalSubscribeInFlightLabel = compositionLocalOf<String?> { null }

/**
 * Shared building blocks for the "discover / add channels" surfaces in both guest
 * (t.me/s) and authenticated (TDLib) modes. The catalog (sections + handles) and
 * the row chrome are identical across modes; only the hydration source and the
 * subscribe action differ, so those arrive as a [hydrated] lookup map and an
 * [onAdd] callback.
 *
 * Emitted into the caller's own `LazyColumn` so each sheet can prepend its search
 * field / preview card and keep one scroll container. Rows are keyed by username alone
 * ([SuggestionCatalog.resolve] lists a username once per locale), so a catalog refresh
 * that moves a channel between sections keeps the row's state.
 *
 * Toggle mode (the guest first-run picker): with [onRemove] set, a channel in [followed]
 * stays in the list showing its check, a second tap on the check calls [onRemove], and
 * the followed row wears a soft tonal tint ([followedRowTint]). Without it the rows are
 * add-only, as in the add-channel sheets (which drop followed channels themselves).
 */
fun LazyListScope.discoverSuggestions(
    groups: List<SuggestedGroup>,
    hydrated: Map<String, ChannelCardData>,
    addLabel: String,
    subscribedLabel: String,
    onAdd: suspend (username: String) -> Boolean,
    followed: Set<String> = emptySet(),
    onRemove: (suspend (username: String) -> Boolean)? = null,
    removeLabel: String? = null,
) {
    groups.forEach { group ->
        item(key = "header_${group.categoryId}", contentType = "discover_header") {
            // Toggle mode insets rows for their tint; the header lines up with their content.
            SectionHeader(group.title, modifier = if (onRemove != null) Modifier.padding(horizontal = 12.dp) else Modifier)
        }
        items(
            items = group.channels,
            key = { "ch_${it.username.lowercase()}" },
            contentType = { "discover_row" },
        ) { channel ->
            val key = channel.username.lowercase()
            val card = hydrated[key]
            val username = channel.username
            val isFollowed = key in followed
            ChannelDiscoverRow(
                name = card?.title?.takeIf { it.isNotBlank() }
                    ?: channel.titleOverride
                    ?: "@${channel.username}",
                handle = "@${channel.username}",
                subscribers = card?.subscribersText,
                description = channel.description,
                avatarThumb = card?.avatarThumb,
                avatarFileId = card?.avatarFileId,
                avatarUrl = card?.avatarUrl,
                actionLabel = addLabel,
                subscribedLabel = subscribedLabel,
                actionEnabled = !isFollowed,
                onAction = remember(username, onAdd) { { onAdd(username) } },
                onUndo = onRemove?.let { remove -> remember(username, remove) { { remove(username) } } },
                undoLabel = removeLabel,
                fadeInAvatar = onRemove != null,
                modifier = if (onRemove != null) Modifier.followedRowTint(isFollowed) else Modifier,
            )
        }
    }
}

/**
 * The picker's "this one is in" mark: a soft `secondaryContainer` fill behind the row (a
 * surface-role change, no outline) that eases in and out with the fast effects spec, and
 * the inner padding that keeps the row's content off the tint's rounded edge. Drawn in the
 * draw phase, so the colour animation never recomposes the row. Snaps under reduced motion.
 */
@Composable
internal fun Modifier.followedRowTint(followed: Boolean): Modifier {
    val target = if (followed) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = FOLLOWED_TINT_ALPHA)
    } else {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0f)
    }
    val spec = if (rememberReducedMotion()) snap<Color>() else MaterialTheme.motionScheme.fastEffectsSpec<Color>()
    val tint by animateColorAsState(targetValue = target, animationSpec = spec, label = "followed-tint")
    return this
        .clip(MaterialTheme.shapes.large)
        .drawBehind { drawRect(tint) }
        .padding(horizontal = 12.dp)
}

private const val FOLLOWED_TINT_ALPHA = 0.55f

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    // Clean canvas: section labels read as quiet structure, not links. `primary`
    // here registered as tappable; `onSurfaceVariant` keeps it a header (DESIGN_POLISH G3).
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/**
 * Hides the soft keyboard as soon as the reader drags the list it is attached to
 * (`Modifier.nestedScroll`), so results typed into the search field can be browsed
 * full height. Only a finger drag counts: a fling's tail and programmatic scrolls
 * (an item inserted above, `animateScrollToItem`) leave the keyboard alone. Call it
 * inside a `ModalBottomSheet`'s content: the sheet is a separate window, and a keyboard
 * controller read outside it can't hide the IME its field opened.
 */
@Composable
fun rememberHideKeyboardOnDrag(): NestedScrollConnection {
    val keyboard = LocalSoftwareKeyboardController.current
    return remember(keyboard) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) keyboard?.hide()
                return Offset.Zero
            }
        }
    }
}

/**
 * Stadium "search bar" idiom shared by the add-channel sheets (DESIGN_POLISH H2):
 * a `surfaceContainerHigh` fill (one of the few legitimate fills — it's an input),
 * full corner radius, leading `search` glyph, no outline/underline. Replaces the
 * boxy `OutlinedTextField` that read as a form field rather than a search affordance.
 *
 * Built on M3 `TextField` with all indicator lines made transparent and the
 * container coloured directly so the stadium shape reads as one solid pill rather
 * than a filled box with an underline.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    // When set, a clear (×) button leads the trailing slot while the field has text.
    // Null keeps the field exactly as before for callers that don't opt in.
    onClear: (() -> Unit)? = null,
) {
    val trailingIcon: (@Composable () -> Unit)? = if (onClear != null && value.isNotEmpty()) {
        {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClear) {
                    Symbol(
                        name = "close",
                        contentDescription = stringResource(R.string.web_search_clear),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                trailing?.invoke()
            }
        }
    } else {
        trailing
    }
    TextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = {
            Symbol(name = "search", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingIcon = trailingIcon,
        keyboardOptions = KeyboardOptions(
            imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onSearch = { onSearch?.invoke() },
        ),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * One channel card: avatar (TDLib minithumb→file ladder or a web CDN URL), display
 * name, `@handle · subscribers`, an editorial blurb, and a trailing circular
 * subscribe icon button (see [SubscribeButton]).
 * While [loading] (hydration in flight) the avatar falls back to the initial-letter
 * disc and the subscriber line is omitted — no skeleton flicker, the row just fills
 * in when the live data lands.
 */
@Composable
fun ChannelDiscoverRow(
    name: String,
    handle: String,
    subscribers: String?,
    description: String?,
    avatarThumb: ByteArray?,
    avatarFileId: Int?,
    avatarUrl: String?,
    actionLabel: String,
    subscribedLabel: String,
    actionEnabled: Boolean,
    onAction: suspend () -> Boolean,
    modifier: Modifier = Modifier,
    // Opens the channel itself; null keeps the row a plain card (curated / search lists).
    onClick: (() -> Unit)? = null,
    // Styled title (search results emphasise the matched part); [name] stays the plain
    // text for the avatar initial and the handle comparison.
    nameText: AnnotatedString? = null,
    // Styled handle for the secondary line (a search match inside the username); must
    // carry the same text as [handle]. Null draws [handle] plain.
    handleText: AnnotatedString? = null,
    // The channel's TDLib chat id when known: its letter avatar then takes Telegram's
    // default colour for that id instead of one hashed from the name.
    peerId: Long? = null,
    // Makes the subscribed check tappable again to undo the add (see [SubscribeButton]).
    onUndo: (suspend () -> Boolean)? = null,
    undoLabel: String? = null,
    // Dissolve the remote photo in over the letter avatar (see TdAvatar's fadeInRemote).
    fadeInAvatar: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TdAvatar(
            // Strip the "@" before the initial-letter fallback kicks in: while the row
            // is un-hydrated `name` falls back to "@handle", and an "@" disc next to an
            // "@handle" title read as a broken placeholder, not a channel.
            name = name.removePrefix("@"),
            thumb = avatarThumb,
            fileId = avatarFileId,
            size = 44.dp,
            remoteUrl = avatarUrl,
            peerId = peerId,
            fadeInRemote = fadeInAvatar,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = nameText ?: AnnotatedString(name),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Un-hydrated rows fall back to name == "@handle"; repeating the same
            // string on the second line read as a rendering bug. Show the handle
            // only when it adds information beyond the title.
            val separator = stringResource(R.string.meta_separator)
            val secondary = buildAnnotatedString {
                if (!name.equals(handle, ignoreCase = true)) {
                    // LTR isolate: in Arabic / Persian the bidi algorithm otherwise moves the
                    // leading "@" to the far end of the line ("LyBlog · 10.9K@").
                    append('\u2066')
                    append(handleText ?: AnnotatedString(handle))
                    append('\u2069')
                }
                if (!subscribers.isNullOrBlank()) {
                    if (length > 0) append(separator)
                    append(subscribers)
                }
            }
            // Always laid out (empty until hydration brings the subscriber count), so a row
            // keeps its height when the line fills in instead of jumping under the finger.
            Text(
                text = secondary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SubscribeButton(
            label = actionLabel,
            subscribedLabel = subscribedLabel,
            enabled = actionEnabled,
            onAction = onAction,
            onUndo = onUndo,
            undoLabel = undoLabel,
        )
    }
}

/**
 * Per-row subscribe control: a compact circular tonal icon button (40 dp visual,
 * 48 dp touch target via M3's minimum interactive size) with a disciplined state
 * machine (DESIGN_POLISH H1 + M2). Its size is fixed by the icon-button container,
 * so it cannot change across Idle → InFlight → Subscribed in ANY locale — doctrine
 * rule 3, "nothing jumps under the finger" — and the title/subtitle beside it get
 * the rest of the row instead of losing almost half of it to a localised label.
 *
 *  - **Idle** → `add` glyph on the tonal container.
 *  - **InFlight** → an inline spinner replaces the glyph the instant the row is
 *    tapped (optimistic: the press is acknowledged before the network answers).
 *  - **Subscribed** → on success the button shows a `check_circle` glyph on a quiet
 *    surface container in a disabled state for ~1.5 s before the parent drops the
 *    row from the list. On failure it rolls straight back to Idle (the caller
 *    surfaces the error snackbar) — reversible, so no confirm.
 *
 * With no visible label, [label] is the button's `contentDescription` and the state
 * rides in `stateDescription` ("Subscribing…" in flight, [subscribedLabel] once done). The
 * button is a polite live region, so a screen reader announces the change while focus stays
 * on it — the spinner and the check are otherwise silent.
 *
 * The glyph↔spinner↔check swap crossfades via `fastEffectsSpec`; under reduced
 * motion (`animatorDurationScale() == 0`) the crossfade collapses to an instant
 * swap so the state still changes visibly without animation.
 *
 * With [onUndo] (the guest first-run picker) the Subscribed state stays tappable: a tap shows
 * the spinner, runs [onUndo] and returns to Idle on success (back to Subscribed on failure).
 * Its container then keeps the Subscribed look while enabled, and [undoLabel] replaces
 * [label] as the content description, so a screen reader says what the tap does now.
 *
 * [compact] draws a 32 dp container with an 18 dp glyph (the touch target stays 48 dp via
 * the icon button's minimum interactive size) for dense card rows such as
 * [dev.lyo.hortay.ui.channels.SimilarChannelCards].
 */
@Composable
internal fun SubscribeButton(
    label: String,
    subscribedLabel: String,
    enabled: Boolean,
    onAction: suspend () -> Boolean,
    compact: Boolean = false,
    onUndo: (suspend () -> Boolean)? = null,
    undoLabel: String? = null,
) {
    val glyphSize = if (compact) 18.dp else 24.dp
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(SubscribeState.IDLE) }
    val reducedMotion = animatorDurationScale() == 0f
    val effectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    // External "already subscribed" signal (e.g. membership re-resolve from the
    // search path) — reflect it without a fake animation when the user didn't tap.
    val resolvedState = if (!enabled && state == SubscribeState.IDLE) {
        SubscribeState.SUBSCRIBED
    } else {
        state
    }
    val subscribed = resolvedState == SubscribeState.SUBSCRIBED
    val undoable = onUndo != null && subscribed
    val colorScheme = MaterialTheme.colorScheme
    val stateText = when (resolvedState) {
        SubscribeState.IDLE -> null
        SubscribeState.IN_FLIGHT -> LocalSubscribeInFlightLabel.current
            ?: stringResource(R.string.discover_subscribing)
        SubscribeState.SUBSCRIBED -> subscribedLabel
    }

    FilledTonalIconButton(
        onClick = {
            if (undoable && onUndo != null) {
                state = SubscribeState.IN_FLIGHT
                scope.launch {
                    val ok = onUndo()
                    state = if (ok) SubscribeState.IDLE else SubscribeState.SUBSCRIBED
                }
                return@FilledTonalIconButton
            }
            if (state != SubscribeState.IDLE) return@FilledTonalIconButton
            state = SubscribeState.IN_FLIGHT
            scope.launch {
                val ok = onAction()
                state = if (ok) SubscribeState.SUBSCRIBED else SubscribeState.IDLE
            }
        },
        enabled = (enabled && resolvedState == SubscribeState.IDLE) || undoable,
        shapes = IconButtonDefaults.shapes(),
        // The button is only disabled while in flight (keep the tonal fill so the
        // spinner reads as the same control) or once subscribed (quiet surface, the
        // check in `primary` carries the confirmation).
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            // An undoable check stays enabled; it keeps the Subscribed look all the same.
            containerColor = if (undoable) colorScheme.surfaceContainerHigh else colorScheme.secondaryContainer,
            contentColor = if (undoable) colorScheme.primary else colorScheme.onSecondaryContainer,
            disabledContainerColor = if (subscribed) {
                colorScheme.surfaceContainerHigh
            } else {
                colorScheme.secondaryContainer
            },
            disabledContentColor = if (subscribed) {
                colorScheme.primary
            } else {
                colorScheme.onSecondaryContainer
            },
        ),
        modifier = (if (compact) Modifier.size(32.dp) else Modifier).semantics {
            contentDescription = if (undoable && undoLabel != null) undoLabel else label
            stateText?.let { stateDescription = it }
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        AnimatedContent(
            targetState = resolvedState,
            transitionSpec = {
                if (reducedMotion) {
                    fadeIn(animationSpec = snapEffects) togetherWith
                        fadeOut(animationSpec = snapEffects)
                } else {
                    fadeIn(animationSpec = effectsSpec) togetherWith
                        fadeOut(animationSpec = effectsSpec)
                }
            },
            contentAlignment = Alignment.Center,
            label = "subscribe_state",
        ) { s ->
            when (s) {
                SubscribeState.IDLE -> Symbol(name = "add", size = glyphSize)
                SubscribeState.IN_FLIGHT -> LoadingIndicator(modifier = Modifier.size(glyphSize))
                SubscribeState.SUBSCRIBED -> Symbol(name = "check_circle", size = glyphSize)
            }
        }
    }
}

private enum class SubscribeState { IDLE, IN_FLIGHT, SUBSCRIBED }

// A zero-duration spec stand-in for reduced motion. `AnimatedContent` needs a
// FiniteAnimationSpec; a snap-equivalent fade is the documented reduced-motion
// collapse used across the app (see effectiveSkeletonGrace).
private val snapEffects = snap<Float>()
