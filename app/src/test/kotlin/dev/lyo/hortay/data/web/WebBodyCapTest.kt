package dev.lyo.hortay.data.web

import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WebBodyCapTest {

    @Test
    fun `a body up to the cap is read whole`() {
        assertEquals("abcd", "abcd".toResponseBody().stringCapped(4))
        assertEquals("", "".toResponseBody().stringCapped(4))
    }

    @Test
    fun `a body over the cap is refused`() {
        assertNull("abcde".toResponseBody().stringCapped(4))
    }

    @Test
    fun `multi-byte text is decoded after the byte count`() {
        // "їжак" is 8 bytes of UTF-8: within an 8-byte cap, over a 7-byte one.
        assertEquals("їжак", "їжак".toResponseBody().stringCapped(8))
        assertNull("їжак".toResponseBody().stringCapped(7))
    }
}
