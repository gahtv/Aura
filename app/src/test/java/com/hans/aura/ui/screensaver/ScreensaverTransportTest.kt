package com.hans.aura.ui.screensaver

import android.content.ComponentName
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.hans.aura.AuraApp
import com.hans.aura.playback.PlaybackService
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.ui.player.PlayerConnection
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * The screensaver's transport keys against a real media controller, so they act as the
 * media session would: on the playback intent, and Previous restarts a track under way.
 */
@RunWith(RobolectricTestRunner::class)
class ScreensaverTransportTest {
    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val looper = shadowOf(Looper.getMainLooper())
    private lateinit var fake: QueuePlayer
    private lateinit var session: MediaSession
    private lateinit var connection: PlayerConnection

    @Before
    fun setUp() {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        fake = QueuePlayer(Looper.getMainLooper())
        session = MediaSession.Builder(app, fake).build()
        connection = PlayerConnection(app) { null }
    }

    @After
    fun tearDown() {
        connection.teardown()
        session.release()
        looper.idle()
    }

    private fun connect(): MediaController {
        val future = MediaController.Builder(app, session.token).buildAsync()
        looper.idle()
        val controller = future.get(5, TimeUnit.SECONDS)
        val playback = ReflectionHelpers.getField<PlaybackController>(connection, "playback")
        ReflectionHelpers.getField<MutableStateFlow<MediaController?>>(playback, "_controller").value = controller
        return controller
    }

    private fun press(transport: Transport) {
        connection.perform(transport)
        looper.idle()
    }

    @Test
    fun pauseCancelsPlaybackPendingWhileBuffering() {
        fake.buffering(playWhenReady = true)
        val controller = connect()
        assertTrue(controller.playWhenReady)
        assertFalse(controller.isPlaying)

        press(Transport.PAUSE)

        assertFalse(fake.current.playWhenReady)
    }

    @Test
    fun playPauseCancelsPlaybackPendingWhileBuffering() {
        fake.buffering(playWhenReady = true)
        connect()

        press(Transport.TOGGLE)
        assertFalse(fake.current.playWhenReady)

        press(Transport.TOGGLE)
        assertTrue(fake.current.playWhenReady)
    }

    @Test
    fun playNeverTogglesPlaybackOff() {
        fake.buffering(playWhenReady = false)
        connect()

        press(Transport.PLAY)
        press(Transport.PLAY)

        assertTrue(fake.current.playWhenReady)
    }

    @Test
    fun previousRestartsATrackPastTheThreshold() {
        fake.at(index = 1, positionMs = 30_000)
        connect()

        press(Transport.PREVIOUS)

        assertEquals(1, fake.current.currentMediaItemIndex)
        assertEquals(0L, fake.positionMs)
    }

    @Test
    fun previousRestartsTheFirstTrack() {
        fake.at(index = 0, positionMs = 1_000)
        connect()

        press(Transport.PREVIOUS)

        assertEquals(0, fake.current.currentMediaItemIndex)
        assertEquals(0L, fake.positionMs)
    }

    @Test
    fun previousGoesBackEarlyInATrack() {
        fake.at(index = 1, positionMs = 1_000)
        connect()

        press(Transport.PREVIOUS)

        assertEquals(0, fake.current.currentMediaItemIndex)
    }

    @Test
    fun anExplicitQueueSkipStillGoesToThePreviousTrack() {
        fake.at(index = 1, positionMs = 30_000)
        connect()

        connection.previous()
        looper.idle()

        assertEquals(0, fake.current.currentMediaItemIndex)
    }

    /** Two seekable tracks; its state is what the session reports to the controller. */
    private class QueuePlayer(looper: Looper) : SimpleBasePlayer(looper) {
        var current: State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(listOf(track("a"), track("b")))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(Player.STATE_READY)
            .build()
            private set

        val positionMs: Long get() = current.contentPositionMsSupplier.get()

        fun buffering(playWhenReady: Boolean) {
            current = current.buildUpon()
                .setPlaybackState(Player.STATE_BUFFERING)
                .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()
            invalidateState()
        }

        fun at(index: Int, positionMs: Long) {
            current = current.buildUpon()
                .setCurrentMediaItemIndex(index)
                .setContentPositionMs(positionMs)
                .build()
            invalidateState()
        }

        override fun getState(): State = current

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            current = current.buildUpon()
                .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            current = current.buildUpon()
                .setCurrentMediaItemIndex(mediaItemIndex)
                .setContentPositionMs(if (positionMs == C.TIME_UNSET) 0 else positionMs)
                .build()
            return Futures.immediateVoidFuture()
        }

        private companion object {
            fun track(uid: String) = MediaItemData.Builder(uid)
                .setIsSeekable(true)
                .setDurationUs(180_000_000)
                .build()
        }
    }
}
