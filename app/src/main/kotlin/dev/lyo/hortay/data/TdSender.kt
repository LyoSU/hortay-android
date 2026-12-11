package dev.lyo.hortay.data

import kotlinx.coroutines.flow.SharedFlow
import org.drinkless.tdlib.TdApi

/**
 * Narrow surface that repositories actually need from the TDLib daemon: a request/response
 * channel and a hot stream of updates. Pulling this out of [TdClient] (which also owns auth
 * flow, process lifecycle and JNI startup) lets tests swap in a fake without standing up an
 * actual native client — and keeps the repo layer free of auth concerns.
 */
interface TdSender {
    suspend fun <T : TdApi.Object> send(query: TdApi.Function<T>): T

    /**
     * Waits out the FLOOD_WAIT gate, THEN calls [build] and sends its result without waiting again —
     * for requests whose arguments depend on state that may change during the wait (e.g. ViewMessages'
     * force_read follows whether the chat is open at send time). Fakes inherit `send(build())`.
     */
    suspend fun <T : TdApi.Object> sendBuilt(build: () -> TdApi.Function<T>): T = send(build())

    val updates: SharedFlow<TdApi.Update>
}
