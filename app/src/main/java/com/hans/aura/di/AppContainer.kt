package com.hans.aura.di

import android.content.Context
import androidx.room.Room
import com.hans.aura.BuildConfig
import com.hans.aura.R
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.AuthStore
import com.hans.aura.data.CacheDatabase
import com.hans.aura.data.CacheDisk
import com.hans.aura.data.DeviceNames
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.HomePins
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.LibraryIndex
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.PlaylistEditOutcome
import com.hans.aura.data.PlaylistWrites
import com.hans.aura.data.Prefs
import com.hans.aura.data.ResumePointStore
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.SmartPlaylists
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.playback.AudioTap
import com.hans.aura.playback.TrackWaveforms
import com.hans.aura.remote.MirrorServer
import com.hans.aura.remote.SmartPlaylistFeed
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.NavRequests
import com.hans.aura.ui.player.PlayerConnection
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Published once the last overlapping edit of [playlistId] finishes.
 * [outcome] lets observers skip the refetch after a definite failure (the
 * server list did not change, so a reload would only mask the error) while
 * still reconciling after an unknown outcome.
 */
data class PlaylistEditCompleted(val playlistId: String, val outcome: PlaylistEditOutcome)

/**
 * Scope for mutations a screen starts but must not own.
 *
 * Playlist edits are launched here instead of a destination's `viewModelScope`:
 * Navigation 3 clears a popped entry's ViewModelStore after its exit
 * transition, and cancelling [MediaRepository.removeFromPlaylist] mid-flight
 * loses the write (cancelled during the pre-read), or — worse — loses the
 * cache eviction after the server already applied the edit, so the next open
 * still shows the removed track.
 *
 * One scope per signed-in session: [reset] cancels everything still in flight
 * and starts a fresh scope, so a mutation started for the old profile can
 * never land after a profile switch or sign-out.
 *
 * It also publishes playlist edit lifecycles. A playlist reopened while an
 * earlier edit is still in flight must not trust `LibraryCache` (the eviction
 * has not happened yet), and the screen showing the old list must refetch once
 * the edit completes. [beginPlaylistEdit] / [finishPlaylistEdit] track that,
 * [playlistEditPending] answers the reopen question synchronously, and
 * [observePlaylistChanges] is the completion stream.
 */
class SessionMutations {
    private val lock = Any()
    private var supervisor = SupervisorJob()
    private var current = CoroutineScope(supervisor + Dispatchers.Default)

    /**
     * Session generation, bumped by [reset]. Tokens handed out by
     * [beginPlaylistEdit] carry the generation they started in, so a
     * cancelled old-profile mutation whose `finally` runs late can never
     * clear a new session's pending entry or publish a change event into it.
     */
    private var generation = 0L

    /** In-flight edit count per playlist id. */
    private val pending = mutableMapOf<String, Int>()

    private val _playlistChanges = MutableSharedFlow<PlaylistEditCompleted>(extraBufferCapacity = 16)

    /** Scope owned by the current session; cancelled by [reset]. */
    val scope: CoroutineScope get() = synchronized(lock) { current }

    /**
     * Marks an edit of [playlistId] as in flight and returns the token that
     * [finishPlaylistEdit] must pass back. Call before launching the write.
     */
    fun beginPlaylistEdit(playlistId: String): Long = synchronized(lock) {
        pending[playlistId] = (pending[playlistId] ?: 0) + 1
        generation
    }

    /**
     * Ends the edit started with [token], publishing how it [outcome]d once
     * the last overlapping edit completes. A token from an earlier session
     * (or an unknown/cleared entry) is ignored.
     */
    fun finishPlaylistEdit(playlistId: String, token: Long, outcome: PlaylistEditOutcome) {
        var completed = false
        synchronized(lock) {
            val remaining = pending[playlistId]
            if (token == generation && remaining != null) {
                if (remaining > 1) {
                    pending[playlistId] = remaining - 1
                } else {
                    pending.remove(playlistId)
                    completed = true
                }
            }
        }
        if (completed) _playlistChanges.tryEmit(PlaylistEditCompleted(playlistId, outcome))
    }

    /** True while an edit of [playlistId] is still in flight in this session. */
    fun playlistEditPending(playlistId: String): Boolean = synchronized(lock) {
        (pending[playlistId] ?: 0) > 0
    }

    /** Completions of each playlist's last in-flight edit (no replay, no stale sessions). */
    fun observePlaylistChanges(): Flow<PlaylistEditCompleted> = _playlistChanges.asSharedFlow()

    /** Cancels in-flight mutations and starts a fresh session scope. */
    fun reset() {
        synchronized(lock) {
            supervisor.cancel()
            supervisor = SupervisorJob()
            current = CoroutineScope(supervisor + Dispatchers.Default)
            // Pending edits belong to the old session; their late finish()
            // calls now fail the generation check instead of notifying the
            // new session.
            generation++
            pending.clear()
        }
    }
}

/**
 * Manual dependency container — the single place the app's long-lived stores are
 * built, in a deterministic order.
 *
 * Deliberately not Hilt/Koin: Aura has exactly one graph, so a single
 * constructor is easier to follow (and to keep under R8) than an annotation
 * processor. The order matters and is asserted by the store contracts:
 *
 *  1. [Prefs]          — file-backed prefs; every other store reads it.
 *  2. [SessionScope]   — session-scoped caches (`LibraryCache`, `PagedLibrary`,
 *                        `AtmosCatalog`, `Favorites`, `ArtworkSeedCache`, `Lrclib`,
 *                        `LibraryViewPrefs`); keys are suffixed by the library
 *                        selection Prefs owns, so Prefs must be initialised first.
 *  3. [AtmosFilter]    — mirrors Prefs.atmosOnly as Compose state ("after Prefs");
 *                        [HomeLayouts] mirrors the Home layout the same way.
 *  4. [MirrorServer]   — device name + stored pairing token (needs the app ctx).
 *  5. [JellyfinClient] — session store + Retrofit; needs prefs to be readable.
 *  6. [LibraryIndex]   — local Room-backed library index, plus [SmartPlaylists]
 *                        (wired into `MirrorServer.smartPlaylists`).
 *  7. [MediaRepository] — main-safe facade over the browse layer, over (5)–(6).
 *  8. [MusicSource]    — the library backend this build targets, created by
 *                        [BackendFactory] and installed in [MusicSources].
 *  9. [TrackWaveforms] — decoded track shapes for the waveform seek bar, over (8).
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    /** This install's stable device id, shared by every backend client. */
    val deviceId: String = AuthStore.newDeviceId(appContext)

    /** This device's network-visible name (Google TV Cast name / model fallback). */
    val deviceNames: DeviceNames = DeviceNames().apply { init(appContext) }

    /** Backend-agnostic session store, shared by every backend client. */
    val auth: AuthStore = AuthStore(appContext, deviceNames)

    /** App-wide Home layout and pinned playlists, mirrored from Prefs as flows. */
    val homeLayouts = HomeLayouts()
    val homePins = HomePins()

    /** App-wide "Only Atmos" filter, mirroring Prefs.atmosOnly as Compose state. */
    val atmosFilter = AtmosFilter()

    /** Locally remembered resume positions, keyed by server, user and item. */
    val resumePoints = ResumePointStore()

    val cacheDatabase = Room.databaseBuilder(appContext, CacheDatabase::class.java, "aura-cache.db")
        .addMigrations(*CacheDatabase.MIGRATIONS).build()
    private val cacheDisk = CacheDisk(cacheDatabase.cacheDao())

    /** Session-scoped caches cleared atomically on sign-out / profile switch. */
    val session: SessionScope

    /** Retrofit-backed Jellyfin client (auth store, api, device id). */
    val jellyfin: JellyfinClient

    /**
     * Serializes every Aura write to the same playlist (removal's
     * read-modify-write, adds, moves). See [PlaylistWrites].
     */
    val playlistWrites = PlaylistWrites()

    /**
     * One-shot navigation requests raised by non-UI components (the player)
     * that the app root consumes. See [com.hans.aura.ui.common.NavRequests].
     */
    val navRequests = NavRequests()

    /**
     * State of the long-press context menu and the playlist picker it can
     * open; the shell renders it on top. See [com.hans.aura.ui.common.ContextMenuHost].
     */
    val contextMenu = ContextMenuHost()

    /** Opt-in local copy of the library, read by [media] when it is ready. */
    val libraryIndex: LibraryIndex

    /** Rule-based playlists kept on this device, evaluated by [libraryIndex]. */
    val smartPlaylists: SmartPlaylists

    /** Browse/query facade ViewModels and screens should prefer. */
    val media: MediaRepository

    /**
     * Session-owned scope for mutations that must outlive the screen that
     * started them (playlist edits). See [SessionMutations].
     */
    val mutations = SessionMutations()

    /**
     * The library backend currently active for browsing and streaming.
     *
     * Selected at runtime when signing in or switching profiles via [activateBackend]
     * and mirrored into [MusicSources] so callers outside this container read the
     * active backend.
     */
    @Volatile
    var source: MusicSource
        private set

    /** Read-only PCM channel from the playback service to the visualizer. */
    val audioTap = AudioTap()

    /**
     * The signed-in UI's player connection, for the screensaver, which must not open
     * one of its own. It outlives the Activity, as the connection itself does, and
     * `SessionActions` empties it when the session ends or changes.
     */
    val player = MutableStateFlow<PlayerConnection?>(null)

    /** Decoded track shapes for the waveform seek bar; cleared when a session ends. */
    val waveforms: TrackWaveforms

    /** Home Assistant REST/WebSocket client for AVR/TV volume bridging. */
    val haClient: HomeAssistantClient

    /** Capability-aware HA volume controller; never touches Media3 player.volume. */
    val haVolumeController: HomeAssistantVolumeController

    init {
        Prefs.init(appContext)
        homeLayouts.load()
        atmosFilter.load()
        session = SessionScope(appContext, cacheDisk, atmosFilter)
        MirrorServer.init(appContext, deviceNames)

        jellyfin = JellyfinClient(appContext, auth, deviceId)
        libraryIndex = LibraryIndex(
            cacheDatabase.libraryIndexDao(),
            { jellyfin.api },
            { auth.session },
            enabled = { Prefs.libraryIndex && source.supportsLocalIndex },
            sessionScope = session
        )
        smartPlaylists = SmartPlaylists({ auth.session }) {
            SmartPlaylists.readyMade(
                favorites = appContext.getString(R.string.smart_ready_favorites),
                neverPlayed = appContext.getString(R.string.smart_ready_never_played),
                forgotten = appContext.getString(R.string.smart_ready_forgotten),
                recent = appContext.getString(R.string.smart_ready_recent)
            )
        }
        MirrorServer.smartPlaylists = SmartPlaylistFeed(
            smartPlaylists,
            libraryIndex,
            enabled = { Prefs.libraryIndex && source.supportsLocalIndex }
        )
        media = MediaRepository(
            jellyfin,
            { auth.session },
            playlistWrites,
            libraryIndex,
            sessionScope = session,
            smartPlaylists = smartPlaylists
        )
        val initialBackend = auth.session?.backend?.let(ServerBackend::fromId)
            ?: auth.lastBackend
        source = BackendFactory.create(
            initialBackend, appContext, jellyfin, media, session.lrclib,
            auth = auth, deviceId = deviceId
        )
        // Hand the same instance to the call sites that live outside this graph
        // (the queue builder and the playback service).
        MusicSources.install(source)
        waveforms = TrackWaveforms(File(appContext.cacheDir, "waveforms"), sourceProvider = { source }) {
            auth.session?.let { "${it.backend}|${it.serverUrl}|${it.userId}" }
        }
        android.util.Log.i("AURA_SRC", "source=${source.id} backend=${BuildConfig.MUSIC_SOURCE}")
        // Proof for a device session that the gate is where it should be: the
        // Jellyfin-only session reporting / remote-control side is on or off.
        android.util.Log.i(
            "AURA_REPORT",
            "play-state reporting ${if (source.reportsPlayState) "on" else "off"} (source=${source.id})"
        )
        haClient = HomeAssistantClient()
        haVolumeController = HomeAssistantVolumeController(haClient)
        // Non-blocking: connects on startup only when the saved settings are enabled.
        haVolumeController.refreshConfig()
    }

    /** Switches the active [MusicSource] to [backend] and installs it in [MusicSources]. */
    @Synchronized
    fun activateBackend(backend: ServerBackend): MusicSource {
        if (source.id == backend.id) return source
        val next = BackendFactory.create(
            backend, appContext, jellyfin, media, session.lrclib,
            auth = auth, deviceId = deviceId
        )
        source = next
        MusicSources.install(next)
        android.util.Log.i("AURA_SRC", "activated source=${next.id}")
        return next
    }
}
