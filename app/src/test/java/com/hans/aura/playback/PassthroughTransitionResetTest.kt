package com.hans.aura.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassthroughTransitionResetTest {

    @Test
    fun `auto transition resets sink for encoded passthrough formats`() {
        listOf("audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/true-hd").forEach { mime ->
            val player = RecordingPlayer(index = 2)
            val reset = resetPassthroughOnAutoTransition(
                player.proxy, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, mime
            )
            assertTrue(mime, reset)
            assertEquals(mime, listOf(2 to 0L), player.seeks)
        }
    }

    @Test
    fun `auto transition keeps gapless playback for PCM and decoded formats`() {
        listOf("audio/raw", "audio/flac", "audio/mp4a-latm", "audio/mpeg", null).forEach { mime ->
            val player = RecordingPlayer(index = 2)
            val reset = resetPassthroughOnAutoTransition(
                player.proxy, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, mime
            )
            assertFalse(mime.toString(), reset)
            assertTrue(mime.toString(), player.seeks.isEmpty())
        }
    }

    @Test
    fun `non auto transition reasons never reset the sink`() {
        listOf(
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ).forEach { reason ->
            val player = RecordingPlayer(index = 1)
            val reset = resetPassthroughOnAutoTransition(player.proxy, reason, "audio/eac3-joc")
            assertFalse("reason=$reason", reset)
            assertTrue("reason=$reason", player.seeks.isEmpty())
        }
    }

    @Test
    fun `unset index does not seek`() {
        val player = RecordingPlayer(index = C.INDEX_UNSET)
        val reset = resetPassthroughOnAutoTransition(
            player.proxy, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, "audio/eac3-joc"
        )
        assertFalse(reset)
        assertTrue(player.seeks.isEmpty())
    }

    private class RecordingPlayer(private val index: Int) {
        val seeks = mutableListOf<Pair<Int, Long>>()

        val proxy: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader, arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItemIndex" -> index
                "seekTo" -> {
                    seeks.add((args[0] as Int) to (args[1] as Long))
                    null
                }
                else -> error("Unexpected call: ${method.name}")
            }
        } as Player
    }
}
