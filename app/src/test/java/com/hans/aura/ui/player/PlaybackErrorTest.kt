package com.hans.aura.ui.player

import android.content.ComponentName
import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.player.controller.PlaybackController
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class PlaybackErrorTest {

    private fun error(code: Int) = PlaybackException("boom", null, code).toPlaybackError()

    @Test
    fun `network and IO errors are mapped to a connection message`() {
        val mapped = error(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        assertEquals(
            "Can't reach the music server. Check the connection and try again.",
            mapped.message
        )
        assertEquals("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", mapped.detail)
    }

    @Test
    fun `decoder and format errors are mapped to a device message`() {
        val mapped = error(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        assertEquals("This track can't be played on this device.", mapped.message)
        assertEquals("ERROR_CODE_DECODING_FORMAT_UNSUPPORTED", mapped.detail)
    }

    @Test
    fun `other errors are mapped to a generic message with the code name`() {
        val mapped = error(PlaybackException.ERROR_CODE_UNSPECIFIED)
        assertEquals("Playback failed.", mapped.message)
        assertEquals("ERROR_CODE_UNSPECIFIED", mapped.detail)
    }

    @Test
    fun `player error surfaces and clears on isPlaying true and disconnect`() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        unbindService(app)
        val connection = PlayerConnection(app, app.jellyfin) { null }
        try {
            val listener = playbackListener(connection)
            val failure = PlaybackException(
                "boom",
                null,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
            )
            listener.onPlayerError(failure)
            assertEquals(
                failure.toPlaybackError(),
                connection.playbackError.value
            )

            connection.clearPlaybackError()
            assertNull(connection.playbackError.value)

            listener.onPlayerError(failure)
            listener.onIsPlayingChanged(true)
            assertNull(connection.playbackError.value)

            listener.onPlayerError(failure)
            connection.disconnect()
            assertNull(connection.playbackError.value)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `retry clears the error and prepares and plays the loaded item`() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        unbindService(app)
        val account = Session("http://example.test", "error-test", "test", "token", "device")
        val connection = PlayerConnection(app, app.jellyfin) { account }
        val engine = ExoPlayer.Builder(app).build()
        val track = Track(id = "song", name = "Song")
        engine.setMediaItem(PlayerConnection.toMediaItem(track, account.serverUrl))
        var prepareCalls = 0
        var playCalls = 0
        val player = object : ForwardingPlayer(engine) {
            override fun prepare() {
                prepareCalls++
            }

            override fun play() {
                playCalls++
            }
        }
        val session = MediaSession.Builder(app, player).build()
        val future = MediaController.Builder(app, session.token).buildAsync()
        val looper = shadowOf(Looper.getMainLooper())
        try {
            looper.idle()
            val controller = future.get(5, TimeUnit.SECONDS)
            val playback = ReflectionHelpers.getField<PlaybackController>(connection, "playback")
            ReflectionHelpers.getField<MutableStateFlow<MediaController?>>(playback, "_controller")
                .value = controller
            playbackListener(connection).onPlayerError(
                PlaybackException("boom", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            )
            val preparesBefore = prepareCalls
            val playsBefore = playCalls

            connection.retryPlayback()
            looper.idle()

            assertNull(connection.playbackError.value)
            assertTrue(prepareCalls > preparesBefore)
            assertEquals(playsBefore + 1, playCalls)
            looper.idle()
        } finally {
            connection.teardown()
            session.release()
            engine.release()
        }
    }

    @Test
    fun `loaded media item keeps retry available when metadata lookup fails`() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        unbindService(app)
        val account = Session("http://example.test", "error-test", "test", "token", "device")
        val connection = PlayerConnection(app, app.jellyfin) { account }
        val engine = ExoPlayer.Builder(app).build()
        val track = Track(id = "missing-metadata", name = "Song")
        engine.setMediaItem(PlayerConnection.toMediaItem(track, account.serverUrl))
        var prepareCalls = 0
        var playCalls = 0
        val player = object : ForwardingPlayer(engine) {
            override fun prepare() {
                prepareCalls++
            }

            override fun play() {
                playCalls++
            }
        }
        val session = MediaSession.Builder(app, player).build()
        val future = MediaController.Builder(app, session.token).buildAsync()
        val looper = shadowOf(Looper.getMainLooper())
        val baseSource = MusicSources.current
        MusicSources.install(object : MusicSource by requireNotNull(baseSource) {
            override suspend fun item(itemId: String): JellyfinItem? = null
        })
        try {
            looper.idle()
            val controller = future.get(5, TimeUnit.SECONDS)
            val playback = ReflectionHelpers.getField<PlaybackController>(connection, "playback")
            ReflectionHelpers.getField<MutableStateFlow<MediaController?>>(playback, "_controller")
                .value = controller

            playbackListener(connection).onAttached(controller)
            looper.idle()

            assertTrue(connection.hasLoadedMedia.value)
            assertNull(connection.current.value)

            playbackListener(connection).onPlayerError(
                PlaybackException("boom", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
            )
            val preparesBefore = prepareCalls
            val playsBefore = playCalls

            connection.retryPlayback()
            looper.idle()

            assertNull(connection.playbackError.value)
            assertTrue(prepareCalls > preparesBefore)
            assertEquals(playsBefore + 1, playCalls)
        } finally {
            MusicSources.install(baseSource)
            connection.teardown()
            session.release()
            engine.release()
            looper.idle()
        }
    }

    private fun unbindService(app: AuraApp) {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    private fun playbackListener(connection: PlayerConnection): PlaybackController.Listener {
        val playback = ReflectionHelpers.getField<PlaybackController>(connection, "playback")
        return requireNotNull(ReflectionHelpers.getField<PlaybackController.Listener>(playback, "listener"))
    }
}
