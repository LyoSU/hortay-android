package dev.lyo.hortay.ui.util

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import dev.lyo.hortay.R
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Which calendar day an instant falls on, relative to "now", in one time zone. */
internal enum class DayBucket { Today, Yesterday, ThisYear, OtherYear }

/**
 * Pure bucketing behind [ShortDateFormatter]: compares local calendar DATES in [zone], not
 * 24-hour spans, so 23:59 yesterday is Yesterday and 00:01 today is Today. An instant
 * after today (a skewed clock) falls into ThisYear / OtherYear by its year like any other
 * day — it never reads as "Today".
 */
internal fun dayBucket(epochMs: Long, nowMs: Long, zone: ZoneId): DayBucket {
    val day = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return when {
        day == today -> DayBucket.Today
        day == today.minusDays(1) -> DayBucket.Yesterday
        day.year == today.year -> DayBucket.ThisYear
        else -> DayBucket.OtherYear
    }
}

/**
 * Month spelling of a [ShortDateFormatter]'s dated buckets, as CLDR skeletons resolved per
 * locale through [DateFormat.getBestDateTimePattern] (word order, separators and month
 * forms follow the language).
 */
enum class ShortDateStyle(internal val daySkeleton: String, internal val dayYearSkeleton: String) {
    /** «28 лист.» / «28 лист. 2025 р.» — compact surfaces such as a reply quote. */
    Compact("MMMd", "yMMMd"),

    /** «28 листопада» / «28 листопада 2025 р.» — section headers (the post archive). */
    DayHeader("MMMMd", "yMMMMd"),
}

/**
 * Short, locale-aware date label: today → the time ("14:02", or [todayLabel] when one is
 * given), yesterday → [yesterdayLabel], this year → day + month, other years → day +
 * month + year. One implementation for every surface (reply quotes, the post archive);
 * surfaces differ by [ShortDateStyle] and labels, never by a forked formatter.
 *
 * Built by [rememberShortDateFormatter] in the app locale and the device's 12/24-hour
 * setting. The formatters keep the time zone they were built in; "now" is read per call,
 * so a label kept across midnight moves to Yesterday. Not thread-safe ([SimpleDateFormat]):
 * use it from composition.
 */
@Stable
class ShortDateFormatter internal constructor(
    private val locale: Locale,
    private val zone: TimeZone,
    is24h: Boolean,
    style: ShortDateStyle,
    private val todayLabel: String?,
    private val yesterdayLabel: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val zoneId: ZoneId = zone.toZoneId()
    private val timeFormat = pattern(if (is24h) "Hmm" else "hmm")
    private val dayFormat = pattern(style.daySkeleton)
    private val dayYearFormat = pattern(style.dayYearSkeleton)

    private fun pattern(skeleton: String) =
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).apply { timeZone = zone }

    /** Label for a TDLib-style unix timestamp in seconds. */
    fun format(epochSeconds: Long): String = formatMillis(epochSeconds * MILLIS_PER_SECOND)

    /** Label for an instant in epoch milliseconds. */
    fun formatMillis(epochMs: Long): String = when (dayBucket(epochMs, clock(), zoneId)) {
        DayBucket.Today -> todayLabel ?: time(epochMs)
        DayBucket.Yesterday -> yesterdayLabel
        DayBucket.ThisYear -> dayFormat.format(Date(epochMs))
        DayBucket.OtherYear -> dayYearFormat.format(Date(epochMs))
    }

    /** The time of day alone ("14:02" / "2:02 PM"), whatever the day. */
    fun time(epochMs: Long): String = timeFormat.format(Date(epochMs))

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
    }
}

/**
 * A [ShortDateFormatter] in the app's locale ([LocalLocale], which follows the per-app
 * language) and the device time zone and 12/24-hour setting. [todayLabel] null shows the
 * time for today; [yesterdayLabel] defaults to the shared "Yesterday" string.
 */
@Composable
fun rememberShortDateFormatter(
    style: ShortDateStyle = ShortDateStyle.Compact,
    todayLabel: String? = null,
    yesterdayLabel: String = stringResource(R.string.archive_day_yesterday),
): ShortDateFormatter {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24h = DateFormat.is24HourFormat(context)
    return remember(locale, is24h, style, todayLabel, yesterdayLabel) {
        ShortDateFormatter(locale, TimeZone.getDefault(), is24h, style, todayLabel, yesterdayLabel)
    }
}
