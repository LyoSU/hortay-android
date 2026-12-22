package dev.lyo.hortay.ui.media

import androidx.compose.runtime.staticCompositionLocalOf
import okhttp3.OkHttpClient

/**
 * Process-wide [OkHttpClient] used by media composables that need to fetch raw
 * remote bytes (TGS Lottie payloads, sometimes WebM stickers without TDLib file
 * ids). Provided once from [dev.lyo.hortay.MainActivity] as `AppGraph.webAssetHttpClient`.
 *
 * No default client: every app HTTP client must be `webHttpClient` or derived from it,
 * so URL fetches follow the reader's proxy ([dev.lyo.hortay.data.proxy.WebProxyRouting]).
 * A fresh `OkHttpClient` fallback would silently connect around the proxy for any
 * composable mounted outside the provider; failing loudly surfaces that instead.
 */
val LocalWebHttpClient = staticCompositionLocalOf<OkHttpClient> {
    error("LocalWebHttpClient not provided")
}
