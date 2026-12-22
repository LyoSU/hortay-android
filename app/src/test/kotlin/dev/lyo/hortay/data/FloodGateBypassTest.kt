package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FloodGateBypassTest {

    @Test
    fun `file transfer control skips the flood gate`() {
        assertTrue(TdClient.isOfflineRequest(TdApi.DownloadFile(1, 1, 0, 0, false)))
        assertTrue(TdClient.isOfflineRequest(TdApi.CancelDownloadFile(1, true)))
        assertTrue(TdClient.isOfflineRequest(TdApi.GetRemoteFile("remote", TdApi.FileTypePhoto())))
    }

    @Test
    fun `client-state control and proxy calls skip the flood gate`() {
        listOf(
            TdApi.LogOut(),
            TdApi.SetTdlibParameters(),
            TdApi.SetOption(),
            TdApi.SetNetworkType(),
            TdApi.OpenChat(),
            TdApi.CloseChat(),
            TdApi.GetProxies(),
            TdApi.AddProxy(),
            TdApi.EnableProxy(),
            TdApi.DisableProxy(),
            TdApi.RemoveProxy(),
            TdApi.PingProxy(),
        ).forEach { assertTrue(TdClient.isOfflineRequest(it), it.javaClass.simpleName) }
    }

    @Test
    fun `message link is an offline method and skips the flood gate`() {
        assertTrue(TdClient.isOfflineRequest(TdApi.GetMessageLink(1, 1, 0, 0, "", false, false)))
    }

    @Test
    fun `internal link parsing is local and skips the flood gate`() {
        assertTrue(TdClient.isOfflineRequest(TdApi.GetInternalLinkType("https://t.me/durov")))
    }

    @Test
    fun `the signed-in user comes from TDLib's store and skips the flood gate`() {
        assertTrue(TdClient.isOfflineRequest(TdApi.GetMe()))
    }

    @Test
    fun `server message fetch still waits on the flood gate`() {
        assertFalse(TdClient.isOfflineRequest(TdApi.GetMessage()))
    }

    @Test
    fun `server history calls still wait on the flood gate`() {
        assertFalse(TdClient.isOfflineRequest(TdApi.GetChatHistory(1, 0, 0, 10, false)))
    }
}
