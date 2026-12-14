package com.hans.aura.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PassthroughTransitionResetTest {

    @Test
    fun `auto transition seeks to 1ms when at 0ms for encoded passthrough formats`() {
        listOf("audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/true-hd").forEach { mime ->
            val player = RecordingPlayer(index = 2, currentPosition = 0L)
            val reset = resetPassthroughOnAutoTransition(
                player.proxy,
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                mime,
                sinkEncoded = true
            )
            assertTrue(mime, reset)
            assertEquals(mime, listOf("seekTo(2, 1)"), player.actions)
        }
    }

    @Test
    fun `auto transition seeks to 0ms when past 0ms for encoded passthrough formats`() {
        listOf("audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/true-hd").forEach { mime ->
            val player = RecordingPlayer(index = 2, currentPosition = 42L)
            val reset = resetPassthroughOnAutoTransition(
                player.proxy,
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                mime,
                sinkEncoded = true
            )
            assertTrue(mime, reset)
            assertEquals(mime, listOf("seekTo(2, 0)"), player.actions)
        }
    }

    @Test
    fun `decoded dolby output skips the sink reset`() {
        val player = RecordingPlayer(index = 2, currentPosition = 0L)
        val reset = resetPassthroughOnAutoTransition(
            player.proxy,
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            "audio/eac3-joc",
            sinkEncoded = false
        )
        assertFalse(reset)
        assertTrue(player.actions.isEmpty())
        assertTrue(player.calls.isEmpty())
    }

    @Test
    fun `auto transition keeps gapless playback for PCM and decoded formats`() {
        listOf("audio/raw", "audio/flac", "audio/mp4a-latm", "audio/mpeg", null).forEach { mime ->
            listOf(true, false).forEach { encoded ->
                val player = RecordingPlayer(index = 2, currentPosition = 0L)
                val reset = resetPassthroughOnAutoTransition(
                    player.proxy,
                    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                    mime,
                    sinkEncoded = encoded
                )
                assertFalse("mime=$mime encoded=$encoded", reset)
                assertTrue("mime=$mime encoded=$encoded", player.actions.isEmpty())
                assertTrue("mime=$mime encoded=$encoded", player.calls.isEmpty())
            }
        }
    }

    @Test
    fun `non auto transition reasons never reset the sink`() {
        listOf(
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        ).forEach { reason ->
            val player = RecordingPlayer(index = 1, currentPosition = 0L)
            val reset = resetPassthroughOnAutoTransition(
                player.proxy,
                reason,
                "audio/eac3-joc",
                sinkEncoded = true
            )
            assertFalse("reason=$reason", reset)
            assertTrue("reason=$reason", player.actions.isEmpty())
            assertTrue("reason=$reason", player.calls.isEmpty())
        }
    }

    @Test
    fun `unset index does not reset the sink`() {
        val player = RecordingPlayer(index = C.INDEX_UNSET, currentPosition = 0L)
        val reset = resetPassthroughOnAutoTransition(
            player.proxy,
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            "audio/eac3-joc",
            sinkEncoded = true
        )
        assertFalse(reset)
        assertTrue(player.actions.isEmpty())
        assertEquals(listOf("getCurrentMediaItemIndex"), player.calls)
    }

    @Test
    fun `audio tap marks raw PCM decoded and passthrough encoded`() {
        val tap = AudioTap()

        tap.onConfigure(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build()
        )
        assertFalse(tap.encoded)

        tap.onConfigure(
            Format.Builder()
                .setSampleMimeType("audio/eac3-joc")
                .build()
        )
        assertTrue(tap.encoded)
    }

    private class RecordingPlayer(
        private val index: Int,
        private val currentPosition: Long
    ) {
        val calls = mutableListOf<String>()
        val actions = mutableListOf<String>()

        val proxy: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader, arrayOf(Player::class.java)
        ) { _, method, args ->
            calls.add(method.name)
            when (method.name) {
                "getCurrentMediaItemIndex" -> index
                "getCurrentPosition" -> currentPosition
                "seekTo" -> {
                    actions.add("seekTo(${args[0]}, ${args[1]})")
                    null
                }
                else -> error("Unexpected call: ${method.name}")
            }
        } as Player
    }
}
