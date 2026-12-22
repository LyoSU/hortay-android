package dev.lyo.hortay.data.transcribe

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * A file of tinyasr's `models/` directory at [AsrPacks.COMMIT], served gzip-compressed.
 *
 * Sizes: [gzBytes] is what crosses the network (the `.gz`); [unpackedBytes] is what the file
 * takes on the phone after install — read from each `.gz`'s gzip trailer (ISIZE) at the pinned
 * commit. The reader is shown the installed size ([AsrPack.diskBytes]), the number that stays.
 *
 * Integrity: [gitBlobSha1] is git's object id of the `.gz` file at that commit, i.e. SHA-1 over
 * `"blob <size>\0"` + the bytes, which binds the download to the pinned commit. SHA-1 is not
 * collision-resistant, so [sha256] of the same bytes is checked as well.
 */
@Immutable
data class AsrModelFile(
    val fileName: String,
    val gzBytes: Long,
    val unpackedBytes: Long,
    val gitBlobSha1: String,
    val sha256: String,
) {
    val url: String get() = "${AsrPacks.BASE_URL}/$fileName"

    /** Decompressed name on disk: `en-ru-uk.tzf.gz` → `en-ru-uk.tzf`. */
    val localName: String get() = fileName.removeSuffix(".gz")
}

/** One downloadable recognizer: the languages it covers and its file. */
@Immutable
data class AsrPack(
    val id: String,
    /** ISO 639-1 codes, in tinyasr's order; also the `langs` passed to a pass. */
    val languages: ImmutableList<String>,
    val model: AsrModelFile,
) {
    /** Space the pack takes once installed: the unpacked recognizer + the shared VAD it needs. */
    val diskBytes: Long get() = model.unpackedBytes + AsrPacks.VAD.unpackedBytes
}

object AsrPacks {
    /** tinyasr commit the packs (and `scripts/build-tinyasr.sh`) are pinned to. */
    const val COMMIT = "fd5849b95a9bc7512f0c834158451aae219191fe"
    const val BASE_URL = "https://raw.githubusercontent.com/dkaraush/tinyasr/$COMMIT/models"

    /** Silero VAD — `tinyasr_load` requires it next to every recognizer; downloaded with the first pack. */
    val VAD = AsrModelFile(
        "silero_vad.onnx.gz", 1_936_861, 2_204_103, "a7c248644718ed29544de783889463a292995045",
        sha256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
    )

    val ALL: ImmutableList<AsrPack> = persistentListOf(
        pack(
            "en-ru-uk", 33_400_935, 38_257_705,
            blob = "b3c9fc7d8f0270eaeae847dfb85d43e81450308f",
            sha256 = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
        ),
        pack(
            "en-es-it-pt", 32_201_841, 36_923_569,
            blob = "fa7fd4dd5521159511303a93b307cef17dfbd7b7",
            sha256 = "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
        ),
        pack(
            "fr-de", 32_274_593, 37_013_290,
            blob = "12ade73014b8d33d2b7b12fa23b8e8fd5e9180e0",
            sha256 = "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226",
        ),
        pack(
            "pl-cs-sk", 31_813_790, 39_697_123,
            blob = "793fdfaa21522e330f0e2d62b8bd8154be4d40df",
            sha256 = "571550b959e5214de3d8426db75cf108eda63bb532795200c32f0838fbb91849",
        ),
        pack(
            "tr-az", 31_313_514, 37_020_527,
            blob = "1aaa2c366bd33dc6d269f126d5704a2b4aecc2c7",
            sha256 = "84120b4649fa4d0d44888ef149d03cac9e4cdfd895d3dd17739f07cc63c85f67",
        ),
        pack(
            "id-ms", 31_307_751, 37_020_915,
            blob = "e62b09365ba24bfeb475a8704dd6c37104669bf6",
            sha256 = "6182c427226c7ac59e92690fb86cde8414eba8ecb41af1d048bfb19d0e552756",
        ),
        pack(
            "en-fa", 30_111_631, 34_619_127,
            blob = "7e05ada18689b74815f301c02157c898bbd855a5",
            sha256 = "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411",
        ),
        pack(
            "ar", 31_288_207, 47_732_701,
            blob = "e5b5af55e1ffcb6a8810ac80c3f84070c519e02d",
            sha256 = "5fe1ead077de58c3ad899b9ca8f25bf64797872ca8f8a380d41a8ed927e8cbb4",
        ),
        pack(
            "zh", 37_248_441, 49_852_403,
            blob = "ba43ae0609a817720c61a403bf7f7dd3039740b4",
            sha256 = "5c381dab6ed388ac485c957835e3fe0d67edaebf00c98163b0666dabab478eea",
        ),
        pack(
            "uz", 34_192_850, 39_151_265,
            blob = "c401f86636f691edb358866ac1deafed68cc812f",
            sha256 = "525696fb30a35ca5adb5615faec55553f451b9c2aa5401b33fa15bec2ae833b6",
        ),
        pack(
            "hi-mr-ur", 31_845_599, 42_916_681,
            blob = "27176a4e7ca0cb5f1b4fe709a5c60c257c372aeb",
            sha256 = "5f537351717b1770462a9d5b5c073e02a8f861b7610afcf517f7b7127cff3840",
        ),
        pack(
            "en-km", 30_127_841, 34_618_350,
            blob = "d27d2c9df9ecf6fdb60a7a4f5a08e22a402c2264",
            sha256 = "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590",
        ),
    )

    fun byId(id: String?): AsrPack? = ALL.firstOrNull { it.id == id }

    /**
     * The pack for an app / system language tag. Android's legacy `in` (Indonesian) maps to
     * `id`. English is in several packs; the first (`en-ru-uk`) wins, as the app's first
     * shipped languages.
     */
    fun forLanguage(tag: String?): AsrPack? {
        val lang = tag?.substringBefore('-')?.substringBefore('_')?.lowercase() ?: return null
        val code = when (lang) {
            "in" -> "id"
            "iw" -> "he"
            else -> lang
        }
        return ALL.firstOrNull { code in it.languages }
    }

    private fun pack(id: String, size: Long, unpacked: Long, blob: String, sha256: String) = AsrPack(
        id = id,
        languages = persistentListOf(*id.split('-').toTypedArray()),
        model = AsrModelFile("$id.tzf.gz", size, unpacked, blob, sha256),
    )
}
