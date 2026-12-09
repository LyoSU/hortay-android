@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.web

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.discover.ChannelCardData
import dev.lyo.hortay.data.discover.ChannelSuggestionsRepository
import dev.lyo.hortay.data.discover.SuggestedGroup
import dev.lyo.hortay.data.web.LookupResult
import dev.lyo.hortay.data.web.WebFeedSource
import dev.lyo.hortay.data.web.WebTelegramClient
import dev.lyo.hortay.ui.discover.LocalSubscribeInFlightLabel
import dev.lyo.hortay.ui.discover.discoverSuggestions
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.LocalGlassBackdrop
import dev.lyo.hortay.ui.timeline.READING_WIDTH_CAP
import dev.lyo.hortay.ui.timeline.RollingCount
import dev.lyo.hortay.ui.timeline.popIn
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The guest Feed tab while nothing is followed: a "Choose channels" list built from
 * the same curated catalog, rows and follow path as [AddChannelSheet], instead of an empty
 * feed with nowhere to go. Nothing is followed for the reader and no row is preselected —
 * a tap on a row's button follows the channel, a second tap on its check unfollows it.
 *
 * The catalog paints at once ([ChannelSuggestionsRepository.observeGroups]: bundled or
 * cached list first, the remote one when it lands; rows keyed by username, so a swap keeps
 * a followed row's state). Avatars and live titles fill in lazily through the same t.me/s
 * lookups as the sheet ([LaunchedGuestCatalogHydration]); a row never waits for them.
 *
 * The host ([WebModeScaffold]) keeps the picker on screen while the reader is picking, even
 * after the first followed channel's posts arrive, and only [onStartReading] switches to the
 * feed; the followed channels are fetched meanwhile, so the feed is usually ready by then.
 *
 * Intensity budget: everything here is quiet / clear except "Start reading", the one
 * expressive moment — its floating island rises in on the default spatial spring with the
 * first follow and the button carries a rolling count. Followed rows take a soft tonal tint;
 * the island's quiet avatar stack shows who was picked ([PickerBottomArea]). Under reduced
 * motion every animation is a plain fade or an instant change.
 */
@Composable
internal fun GuestChannelPicker(
    feedSource: WebFeedSource,
    client: WebTelegramClient,
    suggestionsRepo: ChannelSuggestionsRepository,
    locale: String,
    contentPadding: PaddingValues,
    onFindChannel: () -> Unit,
    onSignIn: () -> Unit,
    onStartReading: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()

    val channels by feedSource.channels.collectAsStateWithLifecycle()
    // Keeps the feed's web.db query live while picking (its value is not read here): the
    // followed channels' posts are then already in memory when "Start reading" builds the
    // feed, which paints them on its first frame instead of a skeleton
    // ([FeedSource.currentLoadedSubscribedPosts]).
    feedSource.loadedSubscribedPosts.collectAsStateWithLifecycle()
    val subscribed: Set<String> = remember(channels) {
        channels.asSequence().filter { it.isSubscribed }.map { it.info.username.lowercase() }.toHashSet()
    }
    // A tap's intent, shown before the channel table catches up, so the check and the tint
    // follow the finger. Dropped once the table agrees.
    val optimistic = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(subscribed) {
        optimistic.keys.toList().forEach { k -> if ((k in subscribed) == optimistic[k]) optimistic.remove(k) }
    }
    val followed: Set<String> by remember(subscribed) {
        derivedStateOf {
            val base = subscribed.toMutableSet()
            optimistic.forEach { (k, on) -> if (on) base += k else base -= k }
            base
        }
    }
    // Order the reader picked in, for the tray; channels followed elsewhere (the sheet) join
    // at the end.
    val pickOrder = remember { mutableStateListOf<String>() }

    val groups: ImmutableList<SuggestedGroup>? by remember(suggestionsRepo, locale) {
        suggestionsRepo.observeGroups(locale)
    }.collectAsStateWithLifecycle(initialValue = null)

    val hydrated = remember { mutableStateMapOf<String, ChannelCardData>() }
    val gate = remember { Semaphore(GUEST_HYDRATE_CONCURRENCY) }
    LaunchedGuestCatalogHydration(groups ?: persistentListOf(), client, gate, hydrated)

    val catalogTitles by rememberUpdatedState(
        remember(groups) {
            groups.orEmpty().flatMap { it.channels }.associate { it.username.lowercase() to it.titleOverride }
        },
    )
    val follow: suspend (String) -> Boolean = remember(feedSource) {
        { username ->
            val k = username.lowercase()
            haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
            optimistic[k] = true
            if (k !in pickOrder) pickOrder += k
            val title = hydrated[k]?.title?.takeIf { it.isNotBlank() } ?: catalogTitles[k] ?: username
            feedSource.subscribeAndRefresh(username, placeholderTitle = title)
            true
        }
    }
    val unfollow: suspend (String) -> Boolean = remember(feedSource) {
        { username ->
            val k = username.lowercase()
            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
            optimistic[k] = false
            feedSource.unsubscribe(k)
            true
        }
    }

    val picked: ImmutableList<PickedChannel> by remember(channels, followed) {
        derivedStateOf {
            val ordered = pickOrder.filter { it in followed } + followed.filter { it !in pickOrder }.sorted()
            ordered.map { k ->
                val entry = channels.firstOrNull { it.info.username.equals(k, ignoreCase = true) }?.info
                PickedChannel(
                    username = k,
                    name = hydrated[k]?.title?.takeIf { it.isNotBlank() } ?: entry?.title ?: k,
                    avatarUrl = hydrated[k]?.avatarUrl ?: entry?.avatarUrl,
                )
            }.toImmutableList()
        }
    }

    // Entry: one quiet fade for the whole list. The feed's cold-start stagger is private to
    // its column and tied to its own latch, so it is not reused here.
    val listAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val entrySpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    LaunchedEffect(Unit) { listAlpha.animateTo(1f, entrySpec) }

    val addLabel = stringResource(R.string.web_add_confirm)
    val addedLabel = stringResource(R.string.channels_add_state_added)
    val addingLabel = stringResource(R.string.channels_add_state_adding)
    val removeLabel = stringResource(R.string.web_picker_remove)

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    var bottomAreaPx by remember { mutableIntStateOf(0) }
    val sideInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    CompositionLocalProvider(LocalSubscribeInFlightLabel provides addingLabel) {
        Box(modifier = modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxHeight()
                    .widthIn(max = READING_WIDTH_CAP)
                    .fillMaxWidth()
                    .windowInsetsPadding(sideInsets)
                    .graphicsLayer { alpha = listAlpha.value },
                contentPadding = PaddingValues(
                    start = 8.dp,
                    end = 8.dp,
                    top = topInset + 32.dp,
                    bottom = with(density) { bottomAreaPx.toDp() } + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "picker_intro", contentType = "picker_intro") {
                    PickerIntro(onFindChannel = onFindChannel, modifier = Modifier.padding(horizontal = 12.dp))
                }
                discoverSuggestions(
                    groups = groups.orEmpty(),
                    hydrated = hydrated,
                    addLabel = addLabel,
                    subscribedLabel = addedLabel,
                    onAdd = follow,
                    followed = followed,
                    onRemove = unfollow,
                    removeLabel = removeLabel,
                )
                item(key = "picker_sign_in", contentType = "picker_sign_in") {
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 16.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onSignIn, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(
                                text = stringResource(R.string.web_picker_sign_in),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            // Status-bar scrim: rows scroll up under the status bar, so this full-width strip
            // (outside the width-capped list, not clickable, so touches below it reach the
            // list) covers them, taking a scroll-under tint while rows pass beneath it.
            val scrimColor by animateColorAsState(
                targetValue = if (listState.canScrollBackward) {
                    MaterialTheme.colorScheme.surfaceContainer
                } else {
                    MaterialTheme.colorScheme.background
                },
                animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastEffectsSpec(),
                label = "pickerStatusScrim",
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topInset)
                    .drawBehind { drawRect(scrimColor) },
            )

            PickerBottomArea(
                picked = picked,
                reducedMotion = reducedMotion,
                bottomPadding = contentPadding,
                onStartReading = onStartReading,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { bottomAreaPx = it.height },
            )
        }
    }
}

/** Headline, supporting line and the search-shaped "Find by name or link" entry. */
@Composable
private fun PickerIntro(onFindChannel: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(bottom = 8.dp)) {
        Text(
            text = stringResource(R.string.web_picker_title),
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.web_picker_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        // Looks like the sheet's search bar (the familiar way in), opens the sheet itself:
        // search by name, paste a link.
        val findLabel = stringResource(R.string.web_picker_find)
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = findLabel, onClick = onFindChannel),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Symbol(name = "search", contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = findLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The pinned bottom of the picker: ONE floating island — the picked avatars and "Start
 * reading" in a capsule — over the list, just above the floating nav bar ([bottomPadding] is
 * the home scaffold's bottom chrome). No band behind it: rows scroll under the island and
 * show around it, as they do around the nav bar. With nothing followed there is no island and
 * the area holds only that clearance; its measured height is the list's bottom padding.
 *
 * Material: the nav bar's pill — same gutters, [GlassPillMaxWidth] cap, softened shadow and
 * hairline — on the nav bar's opaque fallback (`surfaceContainer`). It cannot take the nav
 * bar's glass: the picker is drawn inside the tab content that [LocalGlassBackdrop] captures,
 * and a second haze source nested inside that one (the list, blurred by the island, recorded
 * again into the outer source) is not something Haze documents as supported.
 *
 * Only the island takes touches; the transparent area around it lets scrolls and taps
 * through to the rows under it.
 */
@Composable
private fun PickerBottomArea(
    picked: ImmutableList<PickedChannel>,
    reducedMotion: Boolean,
    bottomPadding: PaddingValues,
    onStartReading: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = bottomPadding.calculateBottomPadding())
            .consumeWindowInsets(bottomPadding)
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = picked.isNotEmpty(),
            enter = if (reducedMotion) {
                fadeIn(effects)
            } else {
                slideInVertically(spatial) { it } + fadeIn(effects)
            },
            exit = if (reducedMotion) {
                fadeOut(effects)
            } else {
                slideOutVertically(spatial) { it } + fadeOut(effects)
            },
        ) {
            // While the island leaves (the last pick undone) it keeps showing the last picks
            // instead of a "0" and an empty stack.
            val lastPicked = remember { mutableStateOf(picked) }
            SideEffect { if (picked.isNotEmpty()) lastPicked.value = picked }
            PickerIsland(
                picked = if (picked.isNotEmpty()) picked else lastPicked.value,
                onStartReading = onStartReading,
            )
        }
    }
}

/**
 * The island's capsule and its one row: the avatar stack at the start, "Start reading" with
 * its rolling count taking the rest (the row mirrors in RTL).
 *
 * Width rule: the button is the point of the screen, so it is measured first, at its
 * single-line width (a probe of the same button with a plain count, never placed), and the
 * stack only gets what is left of the inner width — and never more than
 * 1 − [ISLAND_BUTTON_MIN_SHARE] of it, so the button stays the dominant element. [fitTray]
 * turns that leftover into a number of avatars and a "+N" chip; with no room for one avatar
 * there is no stack, the button's count already says how many. A label too long for the
 * whole island (very large font scales) wraps to two centred lines instead of ellipsizing.
 * The probe measures the label, not the count's roll: the count uses tabular figures, so a
 * roll never changes its width.
 */
@Composable
private fun PickerIsland(picked: ImmutableList<PickedChannel>, onStartReading: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val surface = colors.surfaceContainer
    // M3's ColorScheme has no shadow role; the platform shadow is black, softened by alpha.
    val shadowTint = Color.Black
    val hairline = colors.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    val label = stringResource(R.string.web_picker_start)
    val count = picked.size
    SubcomposeLayout(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = GlassPillMaxWidth)
            .fillMaxWidth()
            .shadow(
                elevation = GlassPillElevation,
                shape = CircleShape,
                clip = false,
                ambientColor = shadowTint.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA),
                spotColor = shadowTint.copy(alpha = GLASS_SHADOW_SPOT_ALPHA),
            )
            .clip(CircleShape)
            .background(surface)
            .border(width = 0.5.dp, color = hairline, shape = CircleShape)
            // The island's own surface keeps touches from reaching the rows under it (the
            // gaps around the stack included); the area outside the capsule does not.
            .pointerInput(Unit) {}
            .padding(ISLAND_INSET),
    ) { constraints ->
        val inner = constraints.maxWidth
        val gap = ISLAND_GAP.roundToPx()
        val stackLead = TRAY_LEAD.roundToPx()
        val probe = subcompose(IslandSlot.Probe) {
            StartReadingButton(label = label, count = count, singleLine = true, onClick = {}, rolling = false)
        }.first().measure(Constraints())
        val budget = minOf(
            inner - probe.width,
            (inner * (1f - ISLAND_BUTTON_MIN_SHARE)).toInt(),
        ) - gap - stackLead
        val fit = fitTray(
            available = budget,
            picked = count,
            avatar = (TRAY_AVATAR + TRAY_RING * 2).roundToPx(),
            step = TRAY_STEP.roundToPx(),
            cap = TRAY_MAX_AVATARS,
        )
        val stack = if (fit.slots > 0) {
            subcompose(IslandSlot.Stack) {
                PickedTray(picked = picked, fit = fit, ringColor = surface, modifier = Modifier.padding(start = TRAY_LEAD))
            }.first().measure(Constraints(maxWidth = inner))
        } else {
            null
        }
        val buttonWidth = if (stack != null) (inner - stack.width - gap).coerceAtLeast(0) else inner
        val button = subcompose(IslandSlot.Button) {
            StartReadingButton(label = label, count = count, singleLine = false, onClick = onStartReading, rolling = true)
        }.first().measure(Constraints.fixedWidth(buttonWidth))
        val height = maxOf(button.height, stack?.height ?: 0)
        layout(inner, height) {
            stack?.placeRelative(0, (height - stack.height) / 2)
            button.placeRelative(inner - button.width, (height - button.height) / 2)
        }
    }
}

private enum class IslandSlot { Probe, Stack, Button }

/**
 * "Start reading" with the picked count as its own token beside the label (no
 * concatenation; the row mirrors in RTL), rolling with the app's counter idiom. [singleLine]
 * and a plain count are the width probe of [PickerIsland]; the probe is never placed and is
 * hidden from accessibility.
 */
@Composable
private fun StartReadingButton(
    label: String,
    count: Int,
    singleLine: Boolean,
    rolling: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = ISLAND_BUTTON_MIN_HEIGHT)
            .then(if (rolling) Modifier else Modifier.clearAndSetSemantics { }),
    ) {
        Text(
            text = label,
            maxLines = if (singleLine) 1 else 2,
            softWrap = !singleLine,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = if (singleLine) Modifier else Modifier.weight(1f, fill = false),
        )
        Spacer(Modifier.size(8.dp))
        val countStyle = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(LocalContentColor.current.copy(alpha = COUNT_PILL_ALPHA))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        ) {
            if (rolling) {
                RollingCount(
                    value = count,
                    text = count.toString(),
                    style = countStyle,
                    color = LocalContentColor.current,
                )
            } else {
                Text(text = count.toString(), style = countStyle, maxLines = 1)
            }
        }
    }
}

/**
 * "Your picks": the followed channels' avatars as an overlapping stack, as many as [fit]
 * gives (see [fitTray]), then a "+N" chip for the rest. A new pick pops in ([popIn], quiet
 * fast spatial; off under reduced motion); avatars there when the tray first composes are
 * simply drawn. Each circle is ringed in [ringColor], the island's surface, so the overlaps
 * read as cut-outs. Decorative for screen readers — the button beside it already says how
 * many were picked.
 */
@Composable
private fun PickedTray(
    picked: ImmutableList<PickedChannel>,
    fit: TrayFit,
    ringColor: Color,
    modifier: Modifier = Modifier,
) {
    val initial = remember { picked.map { it.username }.toSet() }
    val shown = picked.take(fit.avatars)
    val extra = picked.size - shown.size
    Box(modifier = modifier.clearAndSetSemantics { }) {
        shown.forEachIndexed { index, channel ->
            key(channel.username) {
                Box(
                    modifier = Modifier
                        .padding(start = TRAY_STEP * index)
                        .popIn(animate = channel.username !in initial)
                        .background(ringColor, CircleShape)
                        .padding(TRAY_RING),
                ) {
                    TdAvatar(
                        name = channel.name.removePrefix("@"),
                        thumb = null,
                        fileId = null,
                        size = TRAY_AVATAR,
                        remoteUrl = channel.avatarUrl,
                        fadeInRemote = true,
                    )
                }
            }
        }
        if (fit.more && extra > 0) {
            Box(
                modifier = Modifier
                    .padding(start = TRAY_STEP * shown.size)
                    .background(ringColor, CircleShape)
                    .padding(TRAY_RING)
                    .size(TRAY_AVATAR)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.web_picker_more, extra),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                )
            }
        }
    }
}

/** One avatar of the picked tray. */
@Immutable
private data class PickedChannel(
    val username: String,
    val name: String,
    val avatarUrl: String?,
)

/**
 * Hydrates the catalog rows of [groups] — avatar, real title, subscriber count — through
 * the guest t.me/s pipeline, at most [GUEST_HYDRATE_CONCURRENCY] at a time through [gate],
 * into [hydrated] (keyed by lowercase username). Shared by [AddChannelSheet] and
 * [GuestChannelPicker]. `useCache = true` lets OkHttp's disk cache serve / revalidate the
 * page, so a re-open costs conditional GETs. Rows render from the catalog first; this only
 * fills them in, and a channel already hydrated is skipped.
 */
@Composable
internal fun LaunchedGuestCatalogHydration(
    groups: ImmutableList<SuggestedGroup>,
    client: WebTelegramClient,
    gate: Semaphore,
    hydrated: SnapshotStateMap<String, ChannelCardData>,
) {
    LaunchedEffect(groups) {
        val names = groups.flatMap { it.channels }.map { it.username }.distinct()
        coroutineScope {
            names.forEach { u ->
                if (hydrated.containsKey(u.lowercase())) return@forEach
                launch {
                    gate.withPermit {
                        val info = when (val r = client.lookupChannel(u, useCache = true)) {
                            is LookupResult.Found -> r.channel
                            is LookupResult.Empty -> r.channel
                            else -> null
                        }
                        if (info != null) {
                            hydrated[u.lowercase()] = ChannelCardData(
                                title = info.title,
                                subscribersText = info.subscribers,
                                avatarUrl = info.avatarUrl,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Concurrent t.me/s card fetches across catalog and search hydration (sheet and picker). */
internal const val GUEST_HYDRATE_CONCURRENCY = 4

/**
 * Most avatars the island's stack shows before the "+N" chip. Four avatars and the chip are
 * five circles (132 dp); on a 360 dp phone the [ISLAND_BUTTON_MIN_SHARE] rule already stops
 * the stack at four circles, so the cap matters on wider windows.
 */
private const val TRAY_MAX_AVATARS = 4
private val TRAY_AVATAR = 32.dp

/** The island-surface ring around each circle of the stack. */
private val TRAY_RING = 2.dp

/** Offset between neighbouring circles of the stack (each circle is 36 dp with its ring). */
private val TRAY_STEP = 24.dp

/** Room between the island's capsule end and the first avatar, so it clears the curve. */
private val TRAY_LEAD = 4.dp

/** Padding inside the island's capsule, around the row. */
private val ISLAND_INSET = 6.dp

/** Gap between the avatar stack and the button. */
private val ISLAND_GAP = 8.dp

/** "Start reading"'s minimum height: with [ISLAND_INSET] the island matches the nav bar's 62 dp. */
private val ISLAND_BUTTON_MIN_HEIGHT = 50.dp

/** The button never gets less than this share of the island's inner width while a stack shows. */
private const val ISLAND_BUTTON_MIN_SHARE = 0.55f
private const val COUNT_PILL_ALPHA = 0.18f
