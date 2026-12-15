package dev.lyo.hortay.ui.stories

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.lyo.hortay.R
import dev.lyo.hortay.data.stories.StoryUpdate
import java.util.Date
import kotlin.math.roundToInt

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

/** "06:40" in the device's 12 / 24 h convention and the app's locale. */
@Composable
internal fun storyClock(epochMs: Long): String {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val format = remember(context, configuration) { android.text.format.DateFormat.getTimeFormat(context) }
    return remember(format, epochMs) { format.format(Date(epochMs)) }
}

/** A break or window length: "40 minutes", "9 hours", "2 days". */
@Composable
internal fun storyDuration(durationMs: Long): String {
    val minutes = (durationMs / MINUTE_MS).toInt().coerceAtLeast(1)
    return when {
        durationMs < HOUR_MS -> pluralStringResource(R.plurals.stories_minutes, minutes, minutes)
        durationMs < 2 * DAY_MS -> {
            val hours = (durationMs.toDouble() / HOUR_MS).roundToInt().coerceAtLeast(1)
            pluralStringResource(R.plurals.stories_hours, hours, hours)
        }
        else -> {
            val days = (durationMs / DAY_MS).toInt()
            pluralStringResource(R.plurals.stories_days, days, days)
        }
    }
}

/** "7 channels" */
@Composable
internal fun storyChannelCount(count: Int): String = pluralStringResource(R.plurals.stories_channels, count, count)

/** "New figure: 5 dead (earlier 4)" for a before / after pair, "New details, 09:40" otherwise. */
@Composable
internal fun storyUpdateLabel(update: StoryUpdate): String {
    val from = update.from
    val to = update.to
    val word = update.word
    return if (from != null && to != null && word != null) {
        stringResource(R.string.stories_chip_numbers, from, to, word)
    } else {
        stringResource(R.string.stories_chip_update, storyClock(update.date))
    }
}

/**
 * "Read far more than usual" (views gather faster than the channels' usual). The ratio itself ("×3") read as a formula to readers,
 * so the label says it in words; the ratio stays in the engine, which needs it.
 */
@Suppress("UnusedParameter")
@Composable
internal fun storyTrendingLabel(ratio: Double): String = stringResource(R.string.stories_chip_trending)

/** Joins two meta facts ("Story, 3 channels"): the reader's own comma, never a middle dot. */
internal val SEPARATOR: String
    @Composable @ReadOnlyComposable
    get() = stringResource(R.string.meta_separator)

/**
 * The chip's short text, in words. A before / after pair is the full sentence ("New figure:
 * 260 dead (earlier 250)") — an arrow ("250 → 260") or a struck-through old figure read as a
 * formula; a plain update is "Updated 09:40" beside a clock-history icon.
 */
@Composable
internal fun storyUpdateChipText(update: StoryUpdate): String =
    if (update.from != null && update.to != null && update.word != null) {
        storyUpdateLabel(update)
    } else {
        stringResource(R.string.stories_chip_updated_short, storyClock(update.date))
    }

/** "Popular" beside a flame — the long "read far more than usual" goes to screen readers. */
@Composable
internal fun storyTrendingChipText(): String = stringResource(R.string.stories_chip_trending_short)
