@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.data.update.UpdatePolicy
import dev.lyo.hortay.data.update.UpdateState
import dev.lyo.hortay.ui.components.formatByteSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing

/**
 * "Update Hortay" card at the top of Settings, the counterpart of Telegram's own "Update
 * Telegram" row: there from the moment a new version is known until it is installed or
 * skipped, with the download progress while it runs. A tap opens the update sheet.
 */
@Composable
internal fun UpdateBanner(modifier: Modifier = Modifier) {
    val ui = LocalUpdateUi.current ?: return
    if (!ui.updater.enabled) return
    val state by ui.updater.state.collectAsStateWithLifecycle()
    val snapshot by ui.store.snapshot.collectAsStateWithLifecycle(initialValue = null)
    val release = state.release
    val visible = release != null && snapshot != null &&
        UpdatePolicy.shouldShowBanner(release.versionCode, BuildConfig.VERSION_CODE, snapshot?.skippedVersionCode)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        if (release == null) return@AnimatedVisibility
        val scheme = MaterialTheme.colorScheme
        val subtitle = when (state) {
            is UpdateState.Downloading -> stringResource(
                R.string.update_banner_downloading,
                ((state as UpdateState.Downloading).progress * 100).toInt(),
            )
            is UpdateState.Ready, is UpdateState.NeedsPermission -> stringResource(R.string.update_banner_ready)
            is UpdateState.Installing -> stringResource(R.string.update_action_installing)
            is UpdateState.Failed -> stringResource(R.string.update_banner_failed)
            else -> stringResource(
                R.string.update_banner_subtitle,
                release.versionName,
                formatByteSize(release.apk.size, stringArrayResource(R.array.size_units)),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(BANNER_SHAPE)
                .background(scheme.primaryContainer)
                .clickable(role = Role.Button) { ui.sheetOpen = true }
                .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(HortaySpacing.lg),
        ) {
            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                val downloading = state as? UpdateState.Downloading
                if (downloading != null) {
                    val progress by animateFloatAsState(
                        downloading.progress,
                        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
                        label = "banner-ring",
                    )
                    CircularWavyProgressIndicator(progress = { progress }, modifier = Modifier.size(44.dp))
                }
                val tile by animateDpAsState(
                    if (downloading != null) 32.dp else 40.dp,
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    label = "banner-tile",
                )
                Box(
                    modifier = Modifier
                        .size(tile)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    val glyph = when (state) {
                        is UpdateState.Ready, is UpdateState.NeedsPermission, is UpdateState.Installing -> "rocket_launch"
                        is UpdateState.Failed -> "refresh"
                        else -> "download"
                    }
                    Symbol(name = glyph, tint = scheme.onPrimary, size = 20.dp)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.update_banner_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onPrimaryContainer,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onPrimaryContainer.copy(alpha = SUBTITLE_ALPHA),
                )
            }
            Symbol(name = "chevron_right", tint = scheme.onPrimaryContainer, size = 24.dp)
        }
    }
}

private val BANNER_SHAPE = RoundedCornerShape(24.dp)
private const val SUBTITLE_ALPHA = 0.8f
