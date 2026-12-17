package com.hans.aura.ui

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.hans.aura.AuraApp
import com.hans.aura.model.Track
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.player.controller.QueueRegistry
import com.hans.aura.ui.player.PlayerConnection
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class PlayerFocusSession(
    app: AuraApp,
    connection: PlayerConnection,
    tracks: List<Track>
) : AutoCloseable {
    val engine = ExoPlayer.Builder(app).build()
    private val player = object : ForwardingPlayer(engine) {
        private val listeners = mutableMapOf<Player.Listener, Player.Listener>()

        override fun getPlaybackState() = Player.STATE_READY
        override fun getDuration() = 90_000L
        override fun isCurrentMediaItemSeekable() = true
        override fun getCurrentTimeline() = object : ForwardingTimeline(engine.currentTimeline) {
            override fun getWindow(index: Int, window: Timeline.Window, projectionUs: Long):
                Timeline.Window = super.getWindow(index, window, projectionUs).apply {
                isSeekable = true
                durationUs = 90_000_000
            }
            override fun getPeriod(index: Int, period: Timeline.Period, setIds: Boolean):
                Timeline.Period = super.getPeriod(index, period, setIds).apply {
                if (durationUs == C.TIME_UNSET) durationUs = 90_000_000
            }
        }
        private fun seekable(commands: Player.Commands) = commands.buildUpon()
            .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build()

        override fun getAvailableCommands() = seekable(super.getAvailableCommands())
        override fun isCommandAvailable(command: Int) = command in availableCommands

        override fun addListener(listener: Player.Listener) {
            super.addListener(listeners.getOrPut(listener) {
                object : Player.Listener by listener {
                    override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                        listener.onAvailableCommandsChanged(seekable(availableCommands))
                    }
                }
            })
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)?.let { super.removeListener(it) }
        }
    }
    private val session = MediaSession.Builder(app, player).setId(UUID.randomUUID().toString()).build()
    private val playback = ReflectionHelpers.getField<PlaybackController>(connection, "playback")

    init {
        ReflectionHelpers.getField<QueueRegistry>(connection, "registry").putAll(tracks)
        setQueue(tracks)
        val future = MediaController.Builder(app, session.token).buildAsync()
        shadowOf(Looper.getMainLooper()).idle()
        val controller = future.get(5, TimeUnit.SECONDS)
        ReflectionHelpers.getField<MutableStateFlow<MediaController?>>(playback, "_controller").value = controller
        ReflectionHelpers.callInstanceMethod<Void>(
            playback, "attach",
            ReflectionHelpers.ClassParameter.from(MediaController::class.java, controller)
        )
    }

    fun setQueue(tracks: List<Track>, index: Int = 0) {
        val target = playback.controller.value ?: engine
        target.setMediaItems(tracks.map {
            MediaItem.Builder().setMediaId(it.id).setUri("https://example.test/audio.mp3").build()
        }, index, 0)
    }

    fun setPosition(positionMs: Long) {
        engine.seekTo(positionMs)
        shadowOf(Looper.getMainLooper()).idle()
        playback.publishPosition(positionMs)
    }

    override fun close() {
        playback.release()
        session.release()
        engine.release()
    }
}
