package dev.lyo.hortay.data.web

import android.app.NotificationManager
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebPostNotifierTest {

    @Test
    fun `only a category the reader turned off blocks notifications`() {
        assertFalse(WebPostNotifier.isCategoryOn(NotificationManager.IMPORTANCE_NONE))
        assertTrue(WebPostNotifier.isCategoryOn(NotificationManager.IMPORTANCE_MIN))
        assertTrue(WebPostNotifier.isCategoryOn(null), "a category not created yet is not blocked")
    }
}
