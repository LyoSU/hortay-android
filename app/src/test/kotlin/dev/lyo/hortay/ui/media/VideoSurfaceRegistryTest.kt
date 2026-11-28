package dev.lyo.hortay.ui.media

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class VideoSurfaceRegistryTest {

    private class Surface(val name: String)

    @Test
    fun `no surface for an idle session or an unattached track`() {
        val registry = VideoSurfaceRegistry<Surface>()
        assertNull(registry.surfaceFor(null))
        registry.attach(7, Surface("feed"))
        assertNull(registry.surfaceFor(null))
        assertNull(registry.surfaceFor(9))
    }

    @Test
    fun `two bubbles of one note - last attached wins, detaching it hands back`() {
        val registry = VideoSurfaceRegistry<Surface>()
        val feed = Surface("feed")
        val anchor = Surface("comments anchor")
        registry.attach(7, feed)
        registry.attach(7, anchor)
        assertSame(anchor, registry.surfaceFor(7))
        registry.detach(anchor)
        assertSame(feed, registry.surfaceFor(7))
    }

    @Test
    fun `detaching the losing bubble leaves the winner's surface alone`() {
        val registry = VideoSurfaceRegistry<Surface>()
        val feed = Surface("feed")
        val anchor = Surface("comments anchor")
        registry.attach(7, feed)
        registry.attach(7, anchor)
        registry.detach(feed)
        assertSame(anchor, registry.surfaceFor(7))
    }

    @Test
    fun `a surface never shows another track`() {
        val registry = VideoSurfaceRegistry<Surface>()
        val note = Surface("note")
        registry.attach(7, note)
        // A voice note (key 3) becomes the active track: the note's view is not its picture.
        assertNull(registry.surfaceFor(3))
        assertSame(note, registry.surfaceFor(7))
    }

    @Test
    fun `re-attaching a view moves it to the top and detaching unknown views is a no-op`() {
        val registry = VideoSurfaceRegistry<Surface>()
        val a = Surface("a")
        val b = Surface("b")
        registry.attach(7, a)
        registry.attach(7, b)
        registry.attach(7, a)
        assertSame(a, registry.surfaceFor(7))
        registry.detach(Surface("stranger"))
        assertSame(a, registry.surfaceFor(7))
        registry.detach(a)
        registry.detach(b)
        assertNull(registry.surfaceFor(7))
    }
}
