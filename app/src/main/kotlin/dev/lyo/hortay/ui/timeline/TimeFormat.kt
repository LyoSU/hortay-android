package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.lyo.hortay.R
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Single source of truth for the "X min/hour/day ago" timestamp used on every message
 * surface (feed post header, comment header). Kept in `ui.timeline` because PostCard
 * is the canonical owner of the message-header design language; CommentsScreen reuses
 * by import — mirrors the [label] / [symbolName] split in ReplyKindResources.kt.
 */
@Composable
internal fun formatRelative(epochMs: Long): String {
    val diffMin = (System.currentTimeMillis() - epochMs) / 60_000
    return when {
        diffMin < 1 -> stringResource(R.string.time_just_now)
        diffMin < 60 -> stringResource(R.string.time_minutes_short, diffMin.toInt())
        diffMin < 60 * 24 -> stringResource(R.string.time_hours_short, (diffMin / 60).toInt())
        diffMin < 60 * 24 * 7 -> stringResource(R.string.time_days_short, (diffMin / (60 * 24)).toInt())
        else -> MediumDateFormat.format(epochMs)
    }
}

/**
 * The medium date ("12 Mar 2026") for posts older than a week. Every post header older
 * than that used to build its own [DateFormat] — a locale-data lookup plus a calendar per
 * header, per recomposition. One instance per default locale and time zone is kept
 * instead; changing either rebuilds it. [DateFormat] is not thread-safe, so
 * formatting is serialised on the instance.
 */
private object MediumDateFormat {
    private class Entry(val locale: Locale, val zone: TimeZone, val format: DateFormat)

    @Volatile
    private var cached: Entry? = null

    fun format(epochMs: Long): String {
        // The FORMAT category is the one the former `getDateInstance(MEDIUM)` resolved.
        val locale = Locale.getDefault(Locale.Category.FORMAT)
        // A formatter keeps the zone it was built in; a travelling device must not show
        // yesterday's date for a post from this morning.
        val zone = TimeZone.getDefault()
        val entry = cached?.takeIf { it.locale == locale && it.zone == zone }
            ?: Entry(locale, zone, DateFormat.getDateInstance(DateFormat.MEDIUM, locale)).also { cached = it }
        val formatter = entry.format
        return synchronized(formatter) { formatter.format(Date(epochMs)) }
    }
}
