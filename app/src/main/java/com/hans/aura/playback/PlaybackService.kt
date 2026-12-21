package com.hans.aura.playback

import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.hans.aura.AuraApp
import com.hans.aura.BuildConfig
import com.hans.aura.R
import com.hans.aura.data.APP_NAME
import com.hans.aura.data.AuthStore
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.model.Track
import com.hans.aura.player.controller.RepeatPlaybackAnchor
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** A replayed track inside this window is not a second play. */
private const val PLAY_REPORT_INTERVAL_MS = 30L * 60L * 1000L

/**
 * Compressed passthrough bitstreams (E-AC-3 JOC / Dolby Atmos among them) need
 * a fresh sink flush on gapless auto-transition: reusing the previous track's
 * AudioTrack leaves AudioTrackPositionTracker drifted. PCM and decoded Dolby
 * keep gapless playback. Seeking to a non-matching position (1 ms when already
 * at 0 ms, else 0 ms) avoids Media3's same-position seek short-circuit so
 * DefaultAudioSink.flush() releases and recreates AudioTrack without calling
 * stop() (preserving the prepared MediaSource and avoiding a STATE_IDLE flash).
 */
internal fun resetPassthroughOnAutoTransition(
    player: Player,
    reason: Int,
    audioMimeType: String?,
    sinkEncoded: Boolean
): Boolean {
    if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return false
    if (!sinkEncoded || !shouldReleasePausedAudioOutput(audioMimeType)) return false
    val index = player.currentMediaItemIndex
    if (index == C.INDEX_UNSET) return false
    val targetMs = if (player.currentPosition == 0L) 1L else 0L
    AuraLog.i(AuraTag.PLAY, "passthrough auto-transition sink flush idx=$index targetMs=$targetMs mime=$audioMimeType")
    player.seekTo(index, targetMs)
    return true
}

/**
 * Owns the ExoPlayer instance. Direct play only: the container is fetched
 * progressively over HTTP and handed to the platform MediaCodec renderer,
 * which bitstreams E-AC-3 / E-AC-3 JOC (Dolby Digital Plus with Atmos) to
 * the HDMI sink when the AVR advertises support. Nothing on this pipeline
 * decodes to PCM, because PCM conversion strips the Atmos object metadata.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var reporter: PlaybackReporter? = null
    private var remote: PlaybackRemote? = null
    private var pausedAudioOutput: PausedAudioOutput? = null

    /**
     * Backends that keep their own play history (the index) are told once per
     * track start. Reporting runs off the player thread: a slow or dead history
     * endpoint must never stall a transition.
     */
    private val playScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reportedPlays = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        val app = application as AuraApp

        val player = buildPlayer(app)
        val audioOutput = PausedAudioOutput(player)
        pausedAudioOutput = audioOutput
        player.addListener(audioOutput)
        player.volume = 1f
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                reporter?.onError(error)
            }

            @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem != null) {
                    resetPassthroughOnAutoTransition(
                        player,
                        reason,
                        player.audioFormat?.sampleMimeType,
                        sinkEncoded = app.container.audioTap.encoded
                    )
                }
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    mediaSession?.broadcastCustomCommand(
                        RepeatPlaybackAnchor.command, RepeatPlaybackAnchor.snapshot(player)
                    )
                }
                if (player.volume != 1f) {
                    AuraLog.i(AuraTag.VOL, "restoring unity gain (was ${player.volume})")
                    player.volume = 1f
                }
                val source = MusicSources.current ?: app.container.source
                if (mediaItem == null || !source.hasPlayHistory) return
                val id = mediaItem.mediaId
                if (id.isBlank()) return
                val now = System.currentTimeMillis()
                val last = reportedPlays[id] ?: 0L
                if (now - last < PLAY_REPORT_INTERVAL_MS) return
                reportedPlays[id] = now
                playScope.launch {
                    runCatchingCancellable { source.recordPlay(id) }
                        .onFailure { AuraLog.w(AuraTag.PLAY, "play report failed id=$id") }
                }
            }
        })

        mediaSession = MediaSession.Builder(this, player).build()

        if (MusicSources.current?.reportsPlayState == true) {
            reporter = PlaybackReporter(
                app.jellyfin,
                player,
                onPlayReported = app.container.libraryIndex::recordPlay,
                libraryCache = app.container.session.libraryCache,
                resumePoints = app.container.resumePoints
            ) {
                audioOutput.released
            }.also { it.start() }
            fun enqueue(items: List<Track>, at: Int) {
                val wasEmpty = player.mediaItemCount == 0
                val idx = if (wasEmpty) 0 else at
                items.forEachIndexed { i, item ->
                    player.addMediaItem(idx + i, buildMediaItem(item))
                }
                if (wasEmpty) {
                    player.prepare()
                    player.playWhenReady = true
                }
            }
            remote = PlaybackRemote(
                jellyfin = app.jellyfin,
                player = player,
                haVolume = app.container.haVolumeController
            ) { items, mode, startMs, startIndex ->
                runOnMain {
                    when (mode) {
                        PlaybackRemote.MODE_INSERT_NEXT ->
                            enqueue(items, player.currentMediaItemIndex + 1)
                        PlaybackRemote.MODE_APPEND_END ->
                            enqueue(items, player.mediaItemCount)
                        else -> {
                            player.setMediaItems(
                                items.map { buildMediaItem(it) },
                                startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
                                startMs.coerceAtLeast(0)
                            )
                            player.prepare()
                            player.playWhenReady = true
                        }
                    }
                }
            }.also { it.start() }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    private fun buildMediaItem(item: Track): MediaItem {
        val app = application as AuraApp
        val source = MusicSources.current ?: app.container.source
        val uri = source.streamUri(
            itemId = item.id,
            container = item.container,
            serverUrl = source.sessionSnapshot()?.serverUrl
        )
        return MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(uri)
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(item.name)
                    .setArtist(item.artistNames.ifBlank { getString(R.string.unknown_artist) })
                    .setLoudness(item)
                    .build()
            )
            .build()
    }

    private fun buildPlayer(app: AuraApp): ExoPlayer {
        val context = this
        val httpFactory = AuthDataSourceFactory(app.container.auth) {
            MusicSources.current?.sessionSnapshot()
        }

        val renderersFactory = NormalizingRenderersFactory(
            context,
            wrapSink = { TapAudioSink(it, app.container.audioTap) }
        ) { Prefs.volumeNormalization }
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                /* bufferForPlaybackMs = */ 2000,
                /* bufferForPlaybackAfterRebufferMs = */ 4000
            )
            .build()

        return ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        pausedAudioOutput?.close()
        pausedAudioOutput = null
        playScope.cancel()
        remote?.stop()
        remote = null
        reporter?.stop()
        reporter = null
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}

/**
 * DataSource factory that resolves per-backend request headers EVERY time
 * a data source is created (never cached across sign-in or backend switches).
 */
internal class AuthDataSourceFactory(
    private val auth: AuthStore,
    private val snapshotProvider: () -> SourceSessionSnapshot? = { MusicSources.current?.sessionSnapshot() }
) : DataSource.Factory {

    // media3 marks the header-setter as unstable; the surface is unchanged in 1.6.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun createDataSource(): DataSource {
        val factory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
        val source = MusicSources.current
        val headers = when {
            source != null -> source.streamHeaders()
            else -> snapshotProvider()?.let { snapshot ->
                mapOf(
                    "Authorization" to auth.authHeader(
                        snapshot,
                        APP_NAME,
                        BuildConfig.VERSION_NAME
                    )
                )
            }.orEmpty()
        }
        if (headers.isNotEmpty()) {
            factory.setDefaultRequestProperties(headers)
        }
        return factory.createDataSource()
    }
}
