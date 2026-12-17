package com.hans.aura.ui.screensaver

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ScreensaverKeysTest {
    private val done = mutableListOf<Transport>()
    private val perform: (Transport) -> Unit = { done += it }

    @Test
    fun eachTransportKeyAsksForItsAction() {
        assertEquals(Transport.TOGGLE, transportFor(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(Transport.TOGGLE, transportFor(KeyEvent.KEYCODE_HEADSETHOOK))
        assertEquals(Transport.PLAY, transportFor(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertEquals(Transport.PAUSE, transportFor(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertEquals(Transport.NEXT, transportFor(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(Transport.PREVIOUS, transportFor(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertNull(transportFor(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun aTransportKeyActsOnceOnThePressAndKeepsItsRelease() {
        val code = KeyEvent.KEYCODE_MEDIA_NEXT
        assertTrue(performTransportKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0), perform))
        assertTrue("held", performTransportKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 1), perform))
        assertTrue(performTransportKey(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0), perform))
        assertEquals(listOf(Transport.NEXT), done)
    }

    @Test
    fun withoutAPlayerOrForVolumeThePlatformHasTheKey() {
        assertFalse(performTransportKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), null))
        assertFalse(performTransportKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN), perform))
        assertTrue(done.isEmpty())
    }
}
