package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reads a sticker's vector outline from TDLib. [TdApi.GetStickerOutlineSvgPath] is an offline
 * request — the outline ships with the sticker set's metadata — so it costs no network.
 */
class StickerOutlineSource(private val td: TdSender) {

    /**
     * The outline of the sticker file [fileId] as an SVG path, or null when TDLib has none
     * (its documented 404) or refuses the request, e.g. during a logout.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun svgPath(fileId: Int): String? = try {
        td.send(TdApi.GetStickerOutlineSvgPath(fileId, /* forAnimatedEmoji */ false, /* forClickedAnimatedEmojiMessage */ false))
            .text
            ?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}
