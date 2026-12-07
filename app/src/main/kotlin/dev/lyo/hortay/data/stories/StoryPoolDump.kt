package dev.lyo.hortay.data.stories

import android.util.Log
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.timeline.StoryVectors
import dev.lyo.hortay.ui.timeline.feedKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * DEBUG builds only: writes the exact input of each "Головне" digest pass to
 * `no_backup/story_debug/` (the cache dir was seen wiped on device between passes), overwritten
 * every pass, so the pass can be replayed with the real engine off device.
 *
 * - `story_pool.jsonl`: one line per post of the digest's feed ([storyFeed]): `key`, `chat`,
 *   `date`, `text` (what the replay harness reads) plus id, album, edit date, views, channel,
 *   forward origin, media kind, the picture's dHash as the engine computes it, and the post's
 *   vector (base64 float32 LE) when the pass had one.
 * - `story_pool_meta.json`: pass time, raw pool size, prefs, break, vector count and threshold.
 *
 * [dir] is set by the graph in debug builds only; null = no dump. Never throws.
 */
internal object StoryPoolDump {
    @Volatile
    var dir: File? = null

    private val hasher = MinithumbPictureHasher()

    @Suppress("TooGenericExceptionCaught") // a debug aid must never break a pass
    fun write(
        pool: List<TimelinePost>,
        excluded: Set<String>,
        prefs: StoriesPrefs,
        storyBreak: StoryBreak?,
        nowMs: Long,
        vectors: StoryVectors?,
    ) {
        if (!BuildConfig.DEBUG) return
        val out = dir ?: return
        try {
            out.mkdirs()
            val feed = storyFeed(pool, excluded)
            val enc = Base64.getEncoder()
            val lines = StringBuilder()
            for (p in feed) {
                val key = p.feedKey()
                lines.append(postJson(p, key, vectors?.vectors?.get(key)?.let { enc.encodeToString(floatBytes(it)) }))
                lines.append('\n')
            }
            writeAtomically(File(out, "story_pool.jsonl"), lines.toString())
            val meta = buildJsonObject {
                put("nowMs", nowMs)
                put("rawPool", pool.size)
                put("feed", feed.size)
                put("excluded", excluded.size)
                put("minSources", prefs.minSources)
                put("minSourcesChosen", prefs.minSourcesChosen)
                put("reprintsOneSource", prefs.reprintsOneSource)
                put("pictureEvidence", prefs.pictureEvidence)
                put("order", prefs.order.name)
                put("breakStartMs", storyBreak?.startMs)
                put("breakEndMs", storyBreak?.endMs)
                put("vectors", vectors?.vectors?.size)
                put("candidateThreshold", vectors?.candidateThreshold)
                put("crossScriptLinkThreshold", vectors?.crossScriptLinkThreshold)
            }
            writeAtomically(File(out, "story_pool_meta.json"), meta.toString())
        } catch (e: Exception) {
            Log.w("StoryPoolDump", "dump failed", e)
        }
    }

    private fun postJson(p: TimelinePost, key: String, vector: String?): JsonObject = buildJsonObject {
        put("key", key)
        put("chat", p.chatId)
        put("date", p.date)
        put("text", p.publishedContent.captionPlain)
        put("id", p.id)
        put("album", p.mediaAlbumId)
        put("albumSize", p.albumMessageIds.size)
        put("edit", p.editDate)
        put("views", p.views)
        put("title", p.channelContext?.name ?: p.senderName)
        put("handle", p.channelContext?.handle ?: p.senderHandle)
        put("content", p.publishedContent::class.simpleName)
        when (val o = p.forwardOrigin) {
            is ForwardOrigin.Channel -> {
                put("fwdChat", o.sourceChatId)
                put("fwdMsg", o.sourceMessageId)
                put("fwdName", o.channelName)
            }
            is ForwardOrigin.Chat -> {
                put("fwdChat", o.sourceChatId)
                put("fwdName", o.chatName)
            }
            is ForwardOrigin.User -> put("fwdName", o.userName)
            is ForwardOrigin.HiddenUser -> put("fwdName", o.senderName)
            null -> Unit
        }
        p.reply?.let { r ->
            put("replyChat", r.replyToChatId)
            put("replyMsg", r.replyToMessageId)
            put("replyExcerpt", r.excerpt)
        }
        storyPictureOf(p)?.let { m ->
            put("media", m.kind.name)
            m.media.minithumbBytes?.let { bytes -> hasher.hash(key, bytes)?.let { put("pic", it) } }
        }
        vector?.let { put("vec", it) }
    }

    private fun floatBytes(v: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(v.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (f in v) buf.putFloat(f)
        return buf.array()
    }

    @Throws(IOException::class)
    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
