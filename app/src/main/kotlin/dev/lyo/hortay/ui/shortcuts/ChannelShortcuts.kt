package dev.lyo.hortay.ui.shortcuts

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import dev.lyo.hortay.MainActivity
import dev.lyo.hortay.data.AccountSession
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.data.MediaCache
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.letterAvatarColorIndex
import dev.lyo.hortay.data.letterAvatarColors
import dev.lyo.hortay.data.letterAvatarInitials
import dev.lyo.hortay.data.web.WebPostAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Launcher shortcuts (long-press on the app icon) for the channels the reader opens most.
 *
 * Every channel open ([onChannelOpened], from the authenticated scaffold's channel push)
 * bumps a local open count; the top [MAX_SHORTCUTS] channels by a recency-weighted count
 * ([HALF_LIFE_MS]: an open a month ago counts half) are published as dynamic shortcuts.
 * When the top set or its order changes the whole set is replaced; otherwise only the
 * opened channel's shortcut is refreshed (title, avatar) with `pushDynamicShortcut`. Every
 * open is also reported as shortcut usage, which the launcher's own ranking reads.
 *
 * Everything here is local and offline: the counts live in a small private
 * SharedPreferences file (at most [MAX_ENTRIES] channels), the title / username / avatar
 * come from [ChannelDirectory]'s registry-first, offline lookups, and the avatar is used
 * only when [MediaCache] already holds its file — no download is started for a shortcut.
 * Without one, the icon is the Telegram-style letter avatar.
 *
 * A shortcut is a `VIEW https://t.me/<username>` intent aimed at [MainActivity] (so no
 * chooser with the official client), routed in-app by the existing deep-link resolver; a
 * private channel uses its `https://t.me/c/<id>` form, which the resolver types as a
 * private channel by id.
 *
 * Guest mode publishes too ([onWebChannelOpened], from the guest scaffold's channel push):
 * its counts live under their own key, the title and avatar URL come from the followed
 * channels in `web.db` ([guestChannel]), and the avatar is used only when the image loader
 * already holds it on disk ([cachedImageFile]) — again no download. While [isGuest] is true
 * only guest channels resolve, otherwise only signed-in ones, so the two sets never mix.
 *
 * Session-scoped: [clear] (registered on the account session's end) wipes the counts,
 * removes the dynamic shortcuts and disables pinned ones, so the next account's launcher
 * shows nothing of the previous one.
 */
class ChannelShortcuts(
    context: Context,
    private val directory: ChannelDirectory,
    private val mediaCache: MediaCache,
    private val session: AccountSession,
    /** True while the app reads in guest mode (no signed-in account). */
    private val isGuest: () -> Boolean = { false },
    /** A followed guest channel by its synthetic chat id, or null. */
    private val guestChannel: (chatId: Long) -> GuestShortcutChannel? = { null },
    /** The image loader's on-disk copy of a URL, or null; never fetches. */
    private val cachedImageFile: (url: String) -> java.io.File? = { null },
) {
    /** What a guest channel's shortcut shows; see [guestChannel]. */
    data class GuestShortcutChannel(val username: String, val title: String, val avatarUrl: String?)

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val mutex = Mutex()

    /**
     * Chat ids of the published set in rank order, and whether it was the guest set; null =
     * unknown this process. Under [mutex].
     */
    private var published: Pair<Boolean, List<Long>>? = null

    /** Count an open of [chatId] and update the launcher shortcuts. Fire-and-forget. */
    fun onChannelOpened(chatId: Long) {
        session.scope.launch(Dispatchers.IO) {
            try {
                record(chatId)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                // ShortcutManager throws IllegalStateException while the user is locked and
                // may rate-limit; a missed update is harmless, the next open retries.
                Log.w(TAG, "shortcut update failed", t)
            }
        }
    }

    /** Guest mode: count an open of the followed channel [username]. Fire-and-forget. */
    fun onWebChannelOpened(username: String) {
        onChannelOpened(WebPostAdapter.stableChatId(username))
    }

    /** Logout wipe: counts, dynamic shortcuts, and pinned channel shortcuts disabled. */
    suspend fun clear() {
        withContext(Dispatchers.IO) { mutex.withLock { wipe() } }
    }

    private fun wipe() {
        prefs.edit().clear().commit()
        published = null
        runCatching { ShortcutManagerCompat.removeAllDynamicShortcuts(appContext) }
            .onFailure { Log.w(TAG, "removeAllDynamicShortcuts failed", it) }
        runCatching {
            val pinned = ShortcutManagerCompat
                .getShortcuts(appContext, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .map { it.id }
                .filter { it.startsWith(ID_PREFIX) }
            if (pinned.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(appContext, pinned, null)
        }.onFailure { Log.w(TAG, "disabling pinned shortcuts failed", it) }
    }

    private suspend fun record(chatId: Long) {
        mutex.withLock { update(chatId) }
    }

    private suspend fun update(chatId: Long) {
        val now = System.currentTimeMillis()
        val guest = isGuest()
        val entriesKey = if (guest) KEY_GUEST_ENTRIES else KEY_ENTRIES
        val entries = load(entriesKey)
        val previous = entries[chatId]
        entries[chatId] = Entry(count = (previous?.count ?: 0) + 1, lastOpenedMs = now)
        while (entries.size > MAX_ENTRIES) {
            val weakest = entries.filterKeys { it != chatId }.minByOrNull { (_, e) -> e.score(now) }?.key ?: break
            entries.remove(weakest)
        }
        save(entriesKey, entries)

        val slots = min(MAX_SHORTCUTS, ShortcutManagerCompat.getMaxShortcutCountPerActivity(appContext))
        if (slots <= 0) return
        val ranked = entries.entries
            .sortedWith(compareByDescending<Map.Entry<Long, Entry>> { it.value.score(now) }
                .thenByDescending { it.value.lastOpenedMs })
            .map { it.key }

        // Build infos in rank order until [slots] channels resolved — an entry whose chat
        // TDLib no longer knows (left, deleted) is skipped instead of holding a slot.
        val infos = ArrayList<ShortcutInfoCompat>(slots)
        val top = ArrayList<Long>(slots)
        for (id in ranked) {
            if (infos.size == slots) break
            val info = if (guest) buildGuestShortcut(id, rank = infos.size) else buildShortcut(id, rank = infos.size)
            info?.let {
                infos += it
                top += id
            }
        }

        if ((guest to top) != published) {
            if (ShortcutManagerCompat.setDynamicShortcuts(appContext, infos)) published = guest to top
        } else {
            infos.getOrNull(top.indexOf(chatId))?.let { ShortcutManagerCompat.pushDynamicShortcut(appContext, it) }
        }
        ShortcutManagerCompat.reportShortcutUsed(appContext, shortcutId(chatId))
    }

    private suspend fun buildShortcut(chatId: Long, rank: Int): ShortcutInfoCompat? {
        val title = directory.chatTitle(chatId) ?: return null
        val link = channelLink(chatId) ?: return null
        val intent = Intent(Intent.ACTION_VIEW, link.toUri()).setClass(appContext, MainActivity::class.java)
        return ShortcutInfoCompat.Builder(appContext, shortcutId(chatId))
            .setShortLabel(title)
            .setLongLabel(title)
            .setIcon(icon(chatId, title))
            .setIntent(intent)
            .setRank(rank)
            .build()
    }

    private fun buildGuestShortcut(chatId: Long, rank: Int): ShortcutInfoCompat? {
        val channel = guestChannel(chatId) ?: return null
        val title = channel.title.ifBlank { "@${channel.username}" }
        val intent = Intent(Intent.ACTION_VIEW, "https://t.me/${channel.username}".toUri())
            .setClass(appContext, MainActivity::class.java)
        return ShortcutInfoCompat.Builder(appContext, shortcutId(chatId))
            .setShortLabel(title)
            .setLongLabel(title)
            .setIcon(iconFrom(chatId, title) { size -> channel.avatarUrl?.let { cachedPhoto(it, size) } })
            .setIntent(intent)
            .setRank(rank)
            .build()
    }

    /** `t.me/<username>` for a public channel, `t.me/c/<bare id>` for a private one. */
    private suspend fun channelLink(chatId: Long): String? {
        directory.publicUsername(chatId)?.let { return "https://t.me/$it" }
        // Supergroup / channel chat ids are -100<bare id>; anything else has no t.me form.
        val bare = -(chatId + CHANNEL_ID_OFFSET)
        return if (chatId < -CHANNEL_ID_OFFSET && bare > 0) "https://t.me/c/$bare" else null
    }

    private suspend fun icon(chatId: Long, title: String): IconCompat =
        iconFrom(chatId, title) { size -> avatarPhoto(chatId, size) }

    private inline fun iconFrom(chatId: Long, title: String, photoOf: (sizePx: Int) -> Bitmap?): IconCompat {
        val density = appContext.resources.displayMetrics.density
        val wanted = (ADAPTIVE_ICON_DP * density).roundToInt()
        val cap = ShortcutManagerCompat.getIconMaxWidth(appContext).takeIf { it > 0 } ?: wanted
        val size = min(wanted, cap).coerceAtLeast(MIN_ICON_PX)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val photo = photoOf(size)
        if (photo != null) {
            drawPhoto(canvas, photo, size)
            photo.recycle()
        } else {
            drawLetterAvatar(canvas, chatId, title, size)
        }
        return IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    /** The channel's small avatar when MediaCache already has it on disk; never downloads. */
    private suspend fun avatarPhoto(chatId: Long, targetPx: Int): Bitmap? {
        val fileId = directory.chatAvatar(chatId)?.first ?: return null
        val path = (mediaCache.observe(fileId).value as? MediaState.Ready)?.path ?: return null
        return decodeSampled(path, targetPx)
    }

    /** A guest avatar URL's on-disk copy (image loader cache); never downloads. */
    private fun cachedPhoto(url: String, targetPx: Int): Bitmap? {
        val file = runCatching { cachedImageFile(url) }.getOrNull()?.takeIf { it.isFile } ?: return null
        return decodeSampled(file.absolutePath, targetPx)
    }

    private fun decodeSampled(path: String, targetPx: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
                sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    /**
     * Adaptive icons show only the middle 72 of 108 dp (the rest is mask and parallax
     * margin). The photo is centre-cropped into exactly that safe zone, over a stretched
     * copy of itself filling the margin, so the launcher shows the whole avatar.
     */
    private fun drawPhoto(canvas: Canvas, photo: Bitmap, size: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val src = centreSquare(photo)
        canvas.drawBitmap(photo, src, RectF(0f, 0f, size.toFloat(), size.toFloat()), paint)
        val inset = size * SAFE_ZONE_INSET
        canvas.drawBitmap(photo, src, RectF(inset, inset, size - inset, size - inset), paint)
    }

    /** Telegram-style letter avatar: the peer's gradient, white bold initials. */
    private fun drawLetterAvatar(canvas: Canvas, chatId: Long, title: String, size: Int) {
        val index = letterAvatarColorIndex(nameColor = null, palette = null, peerId = chatId, name = title)
        val colors = letterAvatarColors(index, dark = false)
        val gradient = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, size.toFloat(),
                colors.topArgb, colors.bottomArgb,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), gradient)
        val initials = letterAvatarInitials(title)
        if (initials.isEmpty()) return
        val visible = size * (1f - 2 * SAFE_ZONE_INSET)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = visible * INITIALS_SIZE_FRACTION
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val baseline = size / 2f - (text.descent() + text.ascent()) / 2f
        canvas.drawText(initials, size / 2f, baseline, text)
    }

    private fun centreSquare(bitmap: Bitmap): Rect {
        val side = min(bitmap.width, bitmap.height)
        val left = (bitmap.width - side) / 2
        val top = (bitmap.height - side) / 2
        return Rect(left, top, left + side, top + side)
    }

    private fun load(key: String): MutableMap<Long, Entry> {
        val raw = prefs.getString(key, null).orEmpty()
        val out = LinkedHashMap<Long, Entry>()
        for (record in raw.split(';')) {
            val parts = record.split(',').takeIf { it.size == 3 } ?: continue
            val id = parts[0].toLongOrNull()
            val count = parts[1].toIntOrNull()
            val last = parts[2].toLongOrNull()
            if (id != null && count != null && last != null) out[id] = Entry(count, last)
        }
        return out
    }

    private fun save(key: String, entries: Map<Long, Entry>) {
        val raw = entries.entries.joinToString(";") { (id, e) -> "$id,${e.count},${e.lastOpenedMs}" }
        prefs.edit().putString(key, raw).apply()
    }

    private data class Entry(val count: Int, val lastOpenedMs: Long) {
        /** Open count halved per [HALF_LIFE_MS] since the last open. */
        fun score(now: Long): Double {
            val age = (now - lastOpenedMs).coerceAtLeast(0L).toDouble()
            return count * 0.5.pow(age / HALF_LIFE_MS)
        }
    }

    private companion object {
        const val TAG = "ChannelShortcuts"
        const val PREFS_NAME = "channel_shortcuts"
        const val KEY_ENTRIES = "entries"
        const val KEY_GUEST_ENTRIES = "guest_entries"
        const val ID_PREFIX = "channel:"
        const val MAX_SHORTCUTS = 4
        const val MAX_ENTRIES = 50
        const val HALF_LIFE_MS = 30.0 * 24 * 60 * 60 * 1000
        const val CHANNEL_ID_OFFSET = 1_000_000_000_000L
        const val ADAPTIVE_ICON_DP = 108
        const val MIN_ICON_PX = 48

        /** 18 of 108 dp on each side: the margin outside the adaptive icon's 72 dp safe zone. */
        const val SAFE_ZONE_INSET = 18f / 108f

        /** Initials at 36 % of the visible diameter, as the in-app letter avatars. */
        const val INITIALS_SIZE_FRACTION = 0.36f

        fun shortcutId(chatId: Long) = "$ID_PREFIX$chatId"
    }
}
