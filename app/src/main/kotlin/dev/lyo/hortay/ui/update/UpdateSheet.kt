@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package dev.lyo.hortay.ui.update

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.lyo.hortay.R
import dev.lyo.hortay.data.update.Changelog
import dev.lyo.hortay.data.update.UpdateError
import dev.lyo.hortay.data.update.UpdateManifest
import dev.lyo.hortay.data.update.UpdatePolicy
import dev.lyo.hortay.data.update.UpdateState
import dev.lyo.hortay.ui.components.formatByteSize
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.DisplayFontFamily
import dev.lyo.hortay.ui.theme.HortaySpacing
import java.time.Instant
import java.util.Locale

/**
 * "New version" sheet, after Telegram's own APK build: the logo with the download ring around
 * it, the version, size and age, the changelog in the reader's language, and one primary
 * button that walks Update → Downloading → Install. The changelog scrolls; the buttons stay
 * pinned at the bottom, so the action is always one thumb away however long the notes are.
 * The download runs in [UpdateUi.updater], not here, so closing the sheet ("Hide" while it
 * runs) never stops it — the Settings banner and a snackbar take over.
 *
 * When a download the reader started ends while the sheet is open, the installer opens by
 * itself: the reader already said "update", a second tap would only be ceremony. A quiet
 * Wi-Fi download that was already done waits for the tap.
 */
@Composable
internal fun UpdateSheet(
    ui: UpdateUi,
    state: UpdateState,
    release: UpdateManifest,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val updater = ui.updater
    var watchedDownload by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state is UpdateState.Downloading) watchedDownload = !state.background
        if (state is UpdateState.Ready && watchedDownload) {
            watchedDownload = false
            updater.install()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = HortaySpacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    UpdateHeader(state = state, release = release, modifier = Modifier.align(Alignment.TopCenter))
                    release.releaseUrl?.takeIf(UpdatePolicy::isTrustedPageUrl)?.let { url ->
                        IconButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            },
                            modifier = Modifier.align(Alignment.TopEnd),
                        ) {
                            Symbol(
                                name = "open_in_new",
                                contentDescription = stringResource(R.string.update_action_release_page),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 20.dp,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(HortaySpacing.xl))
                val changelog = rememberChangelog(release)
                if (!changelog.isEmpty) {
                    ChangelogCard(changelog = changelog, title = stringResource(R.string.update_whats_new))
                    Spacer(Modifier.height(HortaySpacing.lg))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol(name = "check_circle", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
                    Text(
                        text = stringResource(R.string.update_safe_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(HortaySpacing.lg))
            }

            // Pinned footer: the one decision, then the two ways out.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HortaySpacing.xl)
                    .padding(top = HortaySpacing.sm, bottom = HortaySpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PrimaryAction(
                    state = state,
                    release = release,
                    onUpdate = { updater.download() },
                    onCancel = updater::cancelDownload,
                    onInstall = updater::install,
                    onAllow = { runCatching { context.startActivity(updater.unknownSourcesIntent()) } },
                )
                Spacer(Modifier.height(HortaySpacing.xs))
                val downloading = state is UpdateState.Downloading && !state.background
                val busy = downloading || state is UpdateState.Installing
                // Each label keeps to one line; when both don't fit side by side (long locale,
                // large font) the second moves to its own row instead of breaking mid-phrase.
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm, Alignment.CenterHorizontally),
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = BUTTON_MIN_HEIGHT),
                    ) {
                        Text(
                            stringResource(if (downloading) R.string.update_action_hide else R.string.update_action_later),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (!busy) {
                        TextButton(
                            onClick = {
                                updater.skip(release)
                                onDismiss()
                            },
                            modifier = Modifier.heightIn(min = BUTTON_MIN_HEIGHT),
                        ) { Text(stringResource(R.string.update_action_skip), maxLines = 1, softWrap = false) }
                    }
                }
            }
        }
    }
}

/**
 * Logo inside a soft halo that turns into the download ring (the sheet's only progress
 * flourish — the button below fills quietly), then the version and its facts.
 */
@Composable
private fun UpdateHeader(state: UpdateState, release: UpdateManifest, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.size(HALO_SIZE), contentAlignment = Alignment.Center) {
            val ringKind = when (state) {
                is UpdateState.Downloading -> if (state.background) 0 else 1
                is UpdateState.Installing -> 2
                else -> 0
            }
            Crossfade(targetState = ringKind, animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(), label = "update-halo") { kind ->
                when (kind) {
                    1 -> {
                        val progress by animateFloatAsState(
                            (state as? UpdateState.Downloading)?.progress ?: 0f,
                            animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
                            label = "update-ring",
                        )
                        CircularWavyProgressIndicator(progress = { progress }, modifier = Modifier.size(HALO_SIZE))
                    }
                    2 -> CircularWavyProgressIndicator(modifier = Modifier.size(HALO_SIZE))
                    else -> Box(
                        Modifier
                            .size(HALO_SIZE)
                            .background(scheme.primaryContainer.copy(alpha = HALO_ALPHA), CircleShape),
                    )
                }
            }
            Image(
                painter = painterResource(R.drawable.ic_brand_logo),
                contentDescription = null,
                modifier = Modifier
                    .size(LOGO_SIZE)
                    .clip(MaterialShapes.Cookie9Sided.toShape()),
            )
        }
        Spacer(Modifier.height(HortaySpacing.lg))
        Text(
            text = stringResource(R.string.update_sheet_badge),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = scheme.primary,
        )
        Spacer(Modifier.height(HortaySpacing.xs))
        Text(
            text = stringResource(R.string.update_sheet_title, release.versionName),
            style = MaterialTheme.typography.headlineMedium.copy(fontFamily = DisplayFontFamily, fontWeight = FontWeight.ExtraBold),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(HortaySpacing.xs))
        Text(
            text = releaseFacts(release),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** "25.6 MB, 2 days ago"; day granularity ("Today", "Yesterday"), minutes are noise for a release. */
@Composable
internal fun releaseFacts(release: UpdateManifest): String {
    val size = formatByteSize(release.apk.size, stringArrayResource(R.array.size_units))
    val published = release.publishedAt?.let { iso ->
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
    }?.let { ms ->
        DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
    }
    return listOfNotNull(size, published).joinToString(stringResource(R.string.meta_separator))
}

@Composable
private fun PrimaryAction(
    state: UpdateState,
    release: UpdateManifest,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
    onAllow: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = state.actionKind(),
        transitionSpec = {
            (fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()))
                .using(SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() })
        },
        label = "update-action",
    ) { kind ->
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            when (kind) {
                ActionKind.Download -> WideButton(
                    text = stringResource(
                        R.string.update_action_update,
                        formatByteSize(release.apk.size, stringArrayResource(R.array.size_units)),
                    ),
                    symbol = "download",
                    onClick = onUpdate,
                )
                ActionKind.Progress -> DownloadProgress(
                    state = state as? UpdateState.Downloading,
                    total = release.apk.size,
                    onCancel = onCancel,
                )
                ActionKind.Install -> {
                    WideButton(
                        text = stringResource(R.string.update_action_install),
                        symbol = "rocket_launch",
                        onClick = onInstall,
                    )
                    Spacer(Modifier.height(HortaySpacing.sm))
                    // Android closes the app to swap it; said up front, the jump to the home screen is expected.
                    Text(
                        text = stringResource(R.string.update_install_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                ActionKind.Installing -> Button(
                    onClick = {},
                    enabled = false,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = PRIMARY_MIN_HEIGHT),
                ) {
                    LoadingIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(HortaySpacing.sm))
                    Text(stringResource(R.string.update_action_installing))
                }
                ActionKind.Permission -> {
                    Notice(text = stringResource(R.string.update_permission_body), symbol = "shield", error = false)
                    Spacer(Modifier.height(HortaySpacing.md))
                    WideButton(text = stringResource(R.string.update_permission_action), symbol = "open_in_new", onClick = onAllow)
                }
                ActionKind.Retry -> {
                    val error = (state as? UpdateState.Failed)?.error ?: UpdateError.Network
                    Notice(text = stringResource(error.messageRes()), symbol = "error", error = true)
                    Spacer(Modifier.height(HortaySpacing.md))
                    WideButton(
                        text = stringResource(R.string.update_action_retry),
                        symbol = "refresh",
                        onClick = if (error == UpdateError.Install) onInstall else onUpdate,
                    )
                }
            }
        }
    }
}

/**
 * The Update button turned progress: the pill fills from the start as bytes arrive, with the
 * percent and "10.8 of 25.6 MB" in tabular figures (no digit jitter) and a cancel at the end.
 * A quiet Wi-Fi download in progress reads the same, so a tap on Update simply joins it.
 */
@Composable
private fun DownloadProgress(state: UpdateState.Downloading?, total: Long, onCancel: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val progress by animateFloatAsState(
        state?.progress ?: 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "update-fill",
    )
    val units = stringArrayResource(R.array.size_units)
    val fill = scheme.primaryContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PRIMARY_MIN_HEIGHT)
            .clip(RoundedCornerShape(50))
            .background(scheme.surfaceContainerHighest)
            .drawBehind { drawRect(fill, size = size.copy(width = size.width * progress)) }
            .padding(start = HortaySpacing.xl, end = HortaySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(
                R.string.update_progress_detail,
                (progress * PERCENT).toInt(),
                formatByteSize(state?.downloadedBytes ?: 0, units),
                formatByteSize(total, units),
            ),
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = scheme.onPrimaryContainer,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(HortaySpacing.md))
        IconButton(onClick = onCancel) {
            Symbol(
                name = "close",
                contentDescription = stringResource(R.string.update_action_cancel),
                tint = scheme.onPrimaryContainer,
                size = 20.dp,
            )
        }
    }
}

@Composable
private fun WideButton(text: String, symbol: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = PRIMARY_MIN_HEIGHT),
    ) {
        Symbol(name = symbol, size = 20.dp)
        Spacer(Modifier.width(HortaySpacing.sm))
        Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Notice(text: String, symbol: String, error: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(if (error) scheme.errorContainer else scheme.secondaryContainer)
            .padding(HortaySpacing.lg),
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.md),
    ) {
        val tint = if (error) scheme.onErrorContainer else scheme.onSecondaryContainer
        Symbol(name = symbol, tint = tint, size = 20.dp)
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = tint, modifier = Modifier.weight(1f))
    }
}

/** The release notes in the reader's language (fastlane locale picked by [UpdatePolicy.pickLocale]). */
@Composable
internal fun rememberChangelog(release: UpdateManifest): Changelog {
    val config = LocalConfiguration.current
    return remember(release, config) {
        val locales = (0 until config.locales.size()).map { config.locales[it] } + Locale.getDefault()
        val key = UpdatePolicy.pickLocale(release.notes.keys, locales)
        UpdatePolicy.parseNotes(key?.let { release.notes[it] }.orEmpty())
    }
}

private enum class ActionKind { Download, Progress, Install, Installing, Permission, Retry }

private fun UpdateState.actionKind(): ActionKind = when (this) {
    is UpdateState.Downloading -> ActionKind.Progress
    is UpdateState.Ready -> ActionKind.Install
    is UpdateState.Installing -> ActionKind.Installing
    is UpdateState.NeedsPermission -> ActionKind.Permission
    is UpdateState.Failed -> ActionKind.Retry
    else -> ActionKind.Download
}

internal fun UpdateError.messageRes(): Int = when (this) {
    UpdateError.Network -> R.string.update_error_network
    UpdateError.Integrity -> R.string.update_error_integrity
    UpdateError.Signature -> R.string.update_error_signature
    UpdateError.Storage -> R.string.update_error_storage
    UpdateError.Install -> R.string.update_error_install
}

private val HALO_SIZE = 112.dp
private val LOGO_SIZE = 80.dp
private const val HALO_ALPHA = 0.55f
private const val PERCENT = 100
private val PRIMARY_MIN_HEIGHT = 56.dp
private val BUTTON_MIN_HEIGHT = 48.dp
