package dev.lyo.hortay.ui.widget

import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProviders
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.lyo.hortay.MainActivity
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ReplyMediaKind
import java.text.NumberFormat
import java.util.Date

/**
 * "Hortay — unread": the feed's unread total and its newest headlines on the home screen.
 *
 * Draws [WidgetSnapshotStore] and nothing else — every byte was pushed by [WidgetSync] while
 * the app ran in the foreground. The content collects the store, so a push redraws a live
 * session as well as a fresh one.
 *
 * Three states: no snapshot (never pushed, or signed out) → a hint to open the app; a
 * snapshot without rows, or a widget too short for one → the count alone; otherwise the
 * header plus as many rows as the height fits at the current font scale, newest first.
 *
 * Colours come from [GlanceTheme]'s default scheme — wallpaper-based dynamic colours on
 * Android 12+, the Material baseline below. Layout uses start/end only, so it mirrors under
 * RTL; text sizes are in sp and the row budget divides by the font scale, so 2× text gets
 * fewer rows rather than clipped ones.
 */
class UnreadWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val store = WidgetSnapshotStore(context)
        val initial = store.read()
        provideContent {
            val snapshot by store.snapshots.collectAsState(initial)
            GlanceTheme {
                WidgetBody(snapshot)
            }
        }
    }
}

/** Manifest entry point; Glance owns the update plumbing. */
class UnreadWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = UnreadWidget()
}

@Composable
private fun WidgetBody(snapshot: WidgetSnapshot?) {
    val context = LocalContext.current
    val size = LocalSize.current
    val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
    val available = size.height - OUTER_PADDING * 2 - HEADER_HEIGHT * fontScale
    val fittingRows = (available.value / (ROW_HEIGHT.value * fontScale)).toInt().coerceIn(0, WIDGET_MAX_ROWS)
    val rows = snapshot?.rows.orEmpty().take(fittingRows)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .widgetSurface()
            .appWidgetBackground()
            .padding(OUTER_PADDING),
    ) {
        when {
            snapshot == null -> {
                Header(unread = null)
                Spacer(GlanceModifier.height(8.dp))
                Text(
                    text = context.getString(R.string.widget_unread_empty_hint),
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp),
                    maxLines = 3,
                    modifier = GlanceModifier.clickable(openFeed()),
                )
            }
            rows.isEmpty() -> CountOnly(snapshot.unread)
            else -> {
                Header(unread = snapshot.unread)
                rows.forEach { row ->
                    Spacer(GlanceModifier.height(ROW_GAP))
                    HeadlineRow(row)
                }
            }
        }
    }
}

@Composable
private fun Header(unread: Int?) {
    val context = LocalContext.current
    val countText = unread?.let { countLabel(context, it) }
    val description = listOfNotNull(context.getString(R.string.widget_unread_open_feed), countText)
        .joinToString(", ")
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .clickable(openFeed())
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            provider = ImageProvider(R.drawable.ic_stat_notify),
            contentDescription = null,
            colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
            modifier = GlanceModifier.size(20.dp),
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(
            text = context.getString(R.string.app_name),
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
        )
        if (countText != null) {
            Text(
                text = countText,
                style = TextStyle(
                    color = GlanceTheme.colors.onPrimaryContainer,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                modifier = GlanceModifier
                    .background(GlanceTheme.colors.primaryContainer)
                    .cornerRadius(PILL_RADIUS)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

/** No rows to show (nothing loaded yet, or too short a widget): the number alone. */
@Composable
private fun CountOnly(unread: Int) {
    val context = LocalContext.current
    val label = context.getString(R.string.widget_unread_count_only_label)
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .clickable(openFeed())
            .semantics { contentDescription = "${countLabel(context, unread)}. $label" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = NumberFormat.getIntegerInstance().format(unread),
            style = TextStyle(
                color = GlanceTheme.colors.primary,
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
        Text(
            text = if (unread > 0) label else context.getString(R.string.widget_unread_all_read),
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp),
            maxLines = 2,
        )
    }
}

@Composable
private fun HeadlineRow(row: WidgetRow) {
    val context = LocalContext.current
    val headline = row.headline.ifEmpty { mediaLabel(context, row.mediaKind) }
    val time = formatTime(context, row.date)
    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .clickable(openPost(context, row))
            .semantics { contentDescription = "${row.channel}, $time. $headline" },
    ) {
        Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.channel,
                style = TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            Spacer(GlanceModifier.width(8.dp))
            Text(
                text = time,
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
                maxLines = 1,
            )
        }
        Text(
            text = headline,
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp),
            maxLines = 2,
        )
    }
}

/**
 * The 24 dp rounded surface. Android 12+ clips with `cornerRadius` (which also clips the
 * ripple); older launchers can't, so a rounded shape drawable tinted with the same colour
 * stands in.
 */
private fun GlanceModifier.widgetSurfaceFor(sdk: Int, colors: ColorProviders): GlanceModifier =
    if (sdk >= Build.VERSION_CODES.S) {
        background(colors.widgetBackground).cornerRadius(WIDGET_RADIUS)
    } else {
        background(
            imageProvider = ImageProvider(R.drawable.widget_unread_background),
            colorFilter = ColorFilter.tint(colors.widgetBackground),
        )
    }

@Composable
private fun GlanceModifier.widgetSurface(): GlanceModifier =
    widgetSurfaceFor(Build.VERSION.SDK_INT, GlanceTheme.colors)

/** Header tap: the app as the reader left it (MainActivity is singleTask), feed by default. */
private fun openFeed() = actionStartActivity<MainActivity>()

/**
 * Row tap: the post through MainActivity's existing VIEW-link routing. Explicit component so
 * no other Telegram client is offered; the per-row data URI keeps the PendingIntents distinct.
 */
private fun openPost(context: Context, row: WidgetRow) = actionStartActivity(
    Intent(Intent.ACTION_VIEW, row.link.toUri()).setClass(context, MainActivity::class.java),
)

private fun countLabel(context: Context, unread: Int): String =
    if (unread > 0) {
        context.resources.getQuantityString(R.plurals.widget_unread_count, unread, unread)
    } else {
        context.getString(R.string.widget_unread_all_read)
    }

private fun mediaLabel(context: Context, kindName: String): String {
    val kind = ReplyMediaKind.entries.firstOrNull { it.name == kindName } ?: ReplyMediaKind.None
    val res = when (kind) {
        ReplyMediaKind.None -> R.string.widget_unread_post_fallback
        ReplyMediaKind.Photo -> R.string.reply_kind_photo
        ReplyMediaKind.Video -> R.string.reply_kind_video
        ReplyMediaKind.Animation -> R.string.reply_kind_animation
        ReplyMediaKind.Document -> R.string.reply_kind_document
        ReplyMediaKind.Audio -> R.string.reply_kind_audio
        ReplyMediaKind.VoiceNote -> R.string.reply_kind_voice
        ReplyMediaKind.VideoNote -> R.string.reply_kind_video_note
        ReplyMediaKind.Sticker -> R.string.reply_kind_sticker
        ReplyMediaKind.Poll -> R.string.reply_kind_poll
    }
    return context.getString(res)
}

/** Time of day for today's posts, a short date otherwise — never "5 min ago", which would go stale. */
private fun formatTime(context: Context, epochMs: Long): String =
    if (DateUtils.isToday(epochMs)) {
        DateFormat.getTimeFormat(context).format(Date(epochMs))
    } else {
        DateUtils.formatDateTime(
            context,
            epochMs,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
        )
    }

private val OUTER_PADDING: Dp = 16.dp
private val HEADER_HEIGHT: Dp = 28.dp
/** Channel line + two headline lines + the gap above, at font scale 1. */
private val ROW_HEIGHT: Dp = 66.dp
private val ROW_GAP: Dp = 10.dp
private val WIDGET_RADIUS: Dp = 24.dp
private val PILL_RADIUS: Dp = 12.dp
