package com.hans.aura.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import com.hans.aura.BuildConfig
import com.hans.aura.model.VolumeNormalization
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** A Jellyfin library ("UserView") as offered in Settings > Libraries shown in Aura. */
@Serializable
data class LibraryRef(
    val id: String,
    val name: String,
    /** e.g. "music", "movies", "playlists", "boxsets" (BaseItemDto.CollectionType). */
    val collectionType: String? = null
)

/**
 * App preferences — the one SharedPreferences store for Aura's own settings
 * (file "aura_prefs"). Currently holds library selection: the ids of libraries
 * the user toggled OFF, plus the last library list fetched from the server so
 * the data layer can turn "hidden ids" into "visible parents to query".
 *
 * The session lives in AuthStore ("aura_session") and cache stamps in
 * LibraryCache ("aura_cache"); do not add a third store for either.
 */
object Prefs {
    private const val TAG = "AURA_LIBS"
    private const val FILE = "aura_prefs"
    private const val KEY_HIDDEN = "hidden_library_ids"
    private const val KEY_LIBRARIES = "known_libraries"
    private const val KEY_AUTOPLAY = "autoplay_music"
    private const val KEY_AMBIENT_NP = "ambient_now_playing"
    private const val KEY_NP_DIM_MODE = "now_playing_dim_mode"
    private const val KEY_SEARCH_TIP_DISMISSED = "search_remote_tip_dismissed"
    private const val KEY_TV_CHANNEL_ID = "tv_channel_id"
    private const val KEY_TV_BROWSABLE_REQUESTED_ID = "tv_browsable_requested_id"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val listSerializer = ListSerializer(LibraryRef.serializer())

    @Volatile
    private var prefs: SharedPreferences? = null

    /** Called once from AppContainer. */
    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    private fun p(): SharedPreferences? = prefs

    /** The aura_prefs file, for the small stores that live beside the toggles. */
    internal fun file(): SharedPreferences? = prefs

    /**
     * Libraries the user switched OFF. Empty = show everything (and the data
     * layer keeps its single-query path).
     */
    var hiddenLibraries: Set<String>
        get() = (p()?.getStringSet(KEY_HIDDEN, emptySet()) ?: emptySet()).toSet()
        set(value) {
            // toSet() again: SharedPreferences must never receive a set it may
            // later hand back by reference.
            p()?.edit()?.putStringSet(KEY_HIDDEN, value.toSet())?.apply()
        }

    /**
     * Last library list seen from GET /UserViews. Needed by the query layer:
     * without the full list, "everything except these ids" cannot be turned
     * into the per-library ParentId queries that make hiding real.
     */
    var knownLibraries: List<LibraryRef>
        get() {
            val raw = p()?.getString(KEY_LIBRARIES, null) ?: return emptyList()
            return runCatching { json.decodeFromString(listSerializer, raw) }
                .onFailure { Log.w(TAG, "known library list decode failed: ${it.message}") }
                .getOrDefault(emptyList())
        }
        set(value) {
            p()?.edit()
                ?.putString(KEY_LIBRARIES, json.encodeToString(listSerializer, value))
                ?.apply()
        }

    /**
     * "Keep the music going": when the queue reaches its last track with repeat
     * off, PlayerConnection appends an Instant Mix seeded from that track
     * instead of ending. On by default — this is the behaviour an endless queue
     * is expected to have; the Settings toggle exists to turn it off.
     */
    var autoplayMusic: Boolean
        get() = p()?.getBoolean(KEY_AUTOPLAY, true) ?: true
        set(value) {
            p()?.edit()?.putBoolean(KEY_AUTOPLAY, value)?.apply()
        }

    /** Fade out Now Playing chrome after ~6s of D-pad inactivity while playing. */
    var ambientNowPlaying: Boolean
        get() = p()?.getBoolean(KEY_AMBIENT_NP, true) ?: true
        set(value) {
            p()?.edit()?.putBoolean(KEY_AMBIENT_NP, value)?.apply()
        }

    /** Drop dynamic color wash to near-black (#0E0C0A) in Now Playing. */
    var nowPlayingDimMode: Boolean
        get() = p()?.getBoolean(KEY_NP_DIM_MODE, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_NP_DIM_MODE, value)?.apply()
        }

    /** Whether the Aura Remote search tip coachmark was dismissed. */
    var searchRemoteTipDismissed: Boolean
        get() = p()?.getBoolean(KEY_SEARCH_TIP_DISMISSED, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_SEARCH_TIP_DISMISSED, value)?.apply()
        }

    /** Android TV Home Screen Channel id (-1L when not yet published). */
    var tvChannelId: Long
        get() = p()?.getLong(KEY_TV_CHANNEL_ID, -1L) ?: -1L
        set(value) {
            p()?.edit()?.putLong(KEY_TV_CHANNEL_ID, value)?.apply()
        }

    var tvBrowsableRequestedId: Long
        get() = p()?.getLong(KEY_TV_BROWSABLE_REQUESTED_ID, -1L) ?: -1L
        set(value) {
            p()?.edit()?.putLong(KEY_TV_BROWSABLE_REQUESTED_ID, value)?.apply()
        }

    // ---- Atmos filter ------------------------------------------------------
    // Global "only show Atmos content": hides anything that is not E-AC-3 JOC
    // from every browse list. Intended for the case where one library holds both
    // the standard and the Atmos copy of the same release. Per-view filtering
    // uses the icon pill instead (session-scoped, does not touch this).
    private const val KEY_ATMOS_ONLY = "atmos_only"

    var atmosOnly: Boolean
        get() = p()?.getBoolean(KEY_ATMOS_ONLY, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_ATMOS_ONLY, value)?.apply()
        }

    // ---- Lyrics (B10) ------------------------------------------------------
    // Appended at the END of the object on purpose: another branch adds its own
    // keys here in parallel, and both sides are purely additive.

    private const val KEY_LYRICS_WEB = "lyrics_web_fallback"
    private const val KEY_LYRICS_OFFSET = "lyrics_offset_"
    private const val KEY_LYRICS_GLOBAL_OFFSET = "lyrics_global_offset"

    /** Largest timing correction for every track, and its step in Settings. */
    const val LYRICS_GLOBAL_OFFSET_MAX_MS: Long = 2_000L
    const val LYRICS_GLOBAL_OFFSET_STEP_MS: Long = 50L

    /** Largest nudge a track may carry in either direction. */
    const val LYRICS_OFFSET_MAX_MS: Long = 10_000L

    /**
     * Settings > "Look up lyrics online": when Jellyfin has no lyrics for a
     * track, ask LRCLIB. OFF by default — it is a request to a third party.
     */
    var lyricsWebFallback: Boolean
        get() = p()?.getBoolean(KEY_LYRICS_WEB, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_LYRICS_WEB, value)?.apply()
        }

    /**
     * Per-track lyric timing nudge in milliseconds, key `lyrics_offset_<trackId>`.
     * Positive = the lyric line is shown EARLIER than the audio timestamp.
     * A zero offset removes the key instead of storing 0.
     */
    fun lyricsOffsetMs(trackId: String): Long {
        if (trackId.isBlank()) return 0L
        return (p()?.getLong(KEY_LYRICS_OFFSET + trackId, 0L) ?: 0L)
            .coerceIn(-LYRICS_OFFSET_MAX_MS, LYRICS_OFFSET_MAX_MS)
    }

    /**
     * Settings > Lyrics timing: one correction for every track, for a sound system
     * that delays the audio (an AV receiver, Bluetooth). Same sign as the per-track
     * nudge, added to it: positive shows the lyrics EARLIER.
     */
    var lyricsGlobalOffsetMs: Long
        get() = (p()?.getLong(KEY_LYRICS_GLOBAL_OFFSET, 0L) ?: 0L)
            .coerceIn(-LYRICS_GLOBAL_OFFSET_MAX_MS, LYRICS_GLOBAL_OFFSET_MAX_MS)
        set(value) {
            val clamped = value.coerceIn(-LYRICS_GLOBAL_OFFSET_MAX_MS, LYRICS_GLOBAL_OFFSET_MAX_MS)
            val edit = p()?.edit() ?: return
            if (clamped == 0L) edit.remove(KEY_LYRICS_GLOBAL_OFFSET).apply()
            else edit.putLong(KEY_LYRICS_GLOBAL_OFFSET, clamped).apply()
        }

    fun setLyricsOffsetMs(trackId: String, offsetMs: Long) {
        if (trackId.isBlank()) return
        val clamped = offsetMs.coerceIn(-LYRICS_OFFSET_MAX_MS, LYRICS_OFFSET_MAX_MS)
        val edit = p()?.edit() ?: return
        if (clamped == 0L) edit.remove(KEY_LYRICS_OFFSET + trackId).apply()
        else edit.putLong(KEY_LYRICS_OFFSET + trackId, clamped).apply()
    }

    // ---- Recent searches -------------------------------------------------
    // Appended at the end of the object on purpose: another branch also adds
    // keys here, and end-of-object keeps the merge additive.
    private const val KEY_SEARCH_RECENT = "search_recent_terms"
    private const val SEARCH_RECENT_LIMIT = 8
    private val stringListSerializer = ListSerializer(String.serializer())

    /**
     * Last [SEARCH_RECENT_LIMIT] submitted search terms, newest first.
     * Encoded as a JSON array: terms may contain commas, so a comma-joined
     * string would silently split a term like "AC/DC, live".
     */
    fun recentSearches(): List<String> {
        val raw = p()?.getString(KEY_SEARCH_RECENT, null) ?: return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }
            .onFailure { Log.w(TAG, "recent search decode failed: ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun writeRecentSearches(list: List<String>) {
        p()?.edit()?.putString(KEY_SEARCH_RECENT, json.encodeToString(stringListSerializer, list))?.apply()
    }

    /**
     * Record a submitted term. Case-insensitive dedupe (a re-run replaces the
     * older entry rather than duplicating it), newest first, capped at
     * [SEARCH_RECENT_LIMIT]. Returns the resulting list.
     */
    fun addRecentSearch(term: String): List<String> {
        val t = term.trim()
        if (t.length < 2) return recentSearches()
        val merged = ArrayList<String>(SEARCH_RECENT_LIMIT)
        merged.add(t)
        recentSearches().forEach { old ->
            if (!old.equals(t, ignoreCase = true) && merged.size < SEARCH_RECENT_LIMIT) merged.add(old)
        }
        writeRecentSearches(merged)
        return merged
    }

    /** Drop one entry (long-press on its chip). Returns the resulting list. */
    fun removeRecentSearch(term: String): List<String> {
        val remaining = recentSearches().filterNot { it.equals(term.trim(), ignoreCase = true) }
        writeRecentSearches(remaining)
        return remaining
    }

    /** Wipe the whole recent-search history. */
    fun clearRecentSearches() {
        p()?.edit()?.remove(KEY_SEARCH_RECENT)?.apply()
    }

    // ---- Volume normalization ----------------------------------------------
    private const val KEY_VOLUME_NORMALIZATION = "volume_normalization"

    /** Off by default: PCM then reaches the output exactly as decoded. */
    var volumeNormalization: VolumeNormalization
        get() {
            val name = p()?.getString(KEY_VOLUME_NORMALIZATION, null)
            return VolumeNormalization.entries.find { it.name == name } ?: VolumeNormalization.OFF
        }
        set(value) {
            p()?.edit()?.putString(KEY_VOLUME_NORMALIZATION, value.name)?.apply()
        }

    // ---- Home layout -------------------------------------------------------
    // Raw keys only: HomeLayout owns what they mean and how they merge with the
    // sections this version knows.
    private const val KEY_HOME_ORDER = "home_row_order"
    private const val KEY_HOME_HIDDEN = "home_hidden_rows"
    private const val KEY_HOME_PINS = "home_pins/"

    private fun stringList(key: String): List<String> {
        val raw = p()?.getString(key, null) ?: return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }
            .onFailure { Log.w(TAG, "$key decode failed: ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun putStringList(key: String, value: List<String>) {
        val edit = p()?.edit() ?: return
        if (value.isEmpty()) edit.remove(key).apply()
        else edit.putString(key, json.encodeToString(stringListSerializer, value)).apply()
    }

    /** Home section keys, top to bottom. Empty = the default order. */
    var homeRowOrder: List<String>
        get() = stringList(KEY_HOME_ORDER)
        set(value) = putStringList(KEY_HOME_ORDER, value)

    /** Home section keys the user switched off. */
    var homeHiddenRows: Set<String>
        get() = (p()?.getStringSet(KEY_HOME_HIDDEN, emptySet()) ?: emptySet()).toSet()
        set(value) {
            p()?.edit()?.putStringSet(KEY_HOME_HIDDEN, value.toSet())?.apply()
        }

    private fun homePinsKey(serverUrl: String, userId: String): String =
        KEY_HOME_PINS + Uri.encode(serverUrl.trimEnd('/')) + "/" + Uri.encode(userId)

    /** Playlist ids pinned to Home by this server + user, in pin order. */
    fun homePins(serverUrl: String, userId: String): List<String> = stringList(homePinsKey(serverUrl, userId))

    fun setHomePins(serverUrl: String, userId: String, ids: List<String>) = putStringList(homePinsKey(serverUrl, userId), ids)

    // ---- Start screen ------------------------------------------------------
    private const val KEY_START_SCREEN = "start_screen"

    /**
     * Saveable-state key of the screen a fresh launch opens on, or null for
     * Home. `NavSpec.startScreen` resolves it, so an unknown value is harmless.
     */
    var startScreen: String?
        get() = p()?.getString(KEY_START_SCREEN, null)
        set(value) {
            p()?.edit()?.putString(KEY_START_SCREEN, value)?.apply()
        }

    // ---- Local library index -------------------------------------------------
    private const val KEY_LIBRARY_INDEX = "library_index"

    /** Settings > "Fast library index": browse, sort and search from a local copy. */
    var libraryIndex: Boolean
        get() = p()?.getBoolean(KEY_LIBRARY_INDEX, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_LIBRARY_INDEX, value)?.apply()
        }

    // ---- Smart playlists -----------------------------------------------------
    private const val KEY_SMART_PLAYLISTS = "smart_playlists:"

    /** Stored definitions (JSON) of one server + user; null until the first change. */
    fun smartPlaylists(owner: String): String? = p()?.getString(KEY_SMART_PLAYLISTS + owner, null)

    fun setSmartPlaylists(owner: String, json: String) {
        p()?.edit()?.putString(KEY_SMART_PLAYLISTS + owner, json)?.apply()
    }

    private const val KEY_SMART_PLAYLISTS_UNREADABLE = "smart_playlists_unreadable:"

    /** Damaged definitions that a new one is about to replace, kept for a rescue by hand. */
    fun unreadableSmartPlaylists(owner: String): String? = p()?.getString(KEY_SMART_PLAYLISTS_UNREADABLE + owner, null)

    fun keepUnreadableSmartPlaylists(owner: String, json: String) {
        p()?.edit()?.putString(KEY_SMART_PLAYLISTS_UNREADABLE + owner, json)?.apply()
    }

    // ---- Visualizer --------------------------------------------------------
    private const val KEY_VISUALIZER = "visualizer_style"

    /** Settings > Visualizer. Off by default; an unknown stored id reads as off. */
    var visualizerStyle: VisualizerStyle
        get() = p()?.getString(KEY_VISUALIZER, null)
            .let { id -> VisualizerStyle.entries.firstOrNull { it.id == id } }
            ?: VisualizerStyle.OFF
        set(value) {
            p()?.edit()?.putString(KEY_VISUALIZER, value.id)?.apply()
        }

    // ---- Home Assistant AV volume bridging --------------------------------
    // Appended at the END of the object on purpose: another branch adds its own
    // keys here in parallel, and both sides are purely additive.

    private const val KEY_HA_ENABLED = "ha_volume_enabled"
    private const val KEY_HA_SERVER_URL = "ha_server_url"
    private const val KEY_HA_ACCESS_TOKEN = "ha_access_token"
    private const val KEY_HA_ENTITY_ID = "ha_entity_id"
    private const val KEY_HA_ENTITY_NAME = "ha_entity_name"
    private const val KEY_HA_VOLUME_STEP = "ha_volume_step_percent"
    private const val KEY_HA_BRIDGE_JELLYFIN = "ha_bridge_jellyfin_volume"
    private const val KEY_HA_CAPTURE_KEYS = "ha_capture_volume_keys"
    private const val KEY_HA_SHOW_NP_VOLUME = "ha_show_now_playing_volume"
    private val HA_VOLUME_STEPS = setOf(2, 5, 10)

    /** Settings > Home Assistant volume control. Off by default. */
    var haVolumeEnabled: Boolean
        get() = p()?.getBoolean(KEY_HA_ENABLED, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_HA_ENABLED, value)?.apply()
        }

    /** Base URL of the Home Assistant server (e.g. http://homeassistant.local:8123). */
    var haServerUrl: String
        get() = p()?.getString(KEY_HA_SERVER_URL, "") ?: ""
        set(value) {
            p()?.edit()?.putString(KEY_HA_SERVER_URL, value)?.apply()
        }

    /** Long-lived Home Assistant access token. */
    var haAccessToken: String
        get() = p()?.getString(KEY_HA_ACCESS_TOKEN, "") ?: ""
        set(value) {
            p()?.edit()?.putString(KEY_HA_ACCESS_TOKEN, value)?.apply()
        }

    /** Selected `media_player.*` entity id. */
    var haEntityId: String
        get() = p()?.getString(KEY_HA_ENTITY_ID, "") ?: ""
        set(value) {
            p()?.edit()?.putString(KEY_HA_ENTITY_ID, value)?.apply()
        }

    /** Friendly name shown in Settings/HUD for the selected entity. */
    var haEntityName: String
        get() = p()?.getString(KEY_HA_ENTITY_NAME, "") ?: ""
        set(value) {
            p()?.edit()?.putString(KEY_HA_ENTITY_NAME, value)?.apply()
        }

    /** Percentage points per volume step; valid values are 2, 5 and 10. */
    var haVolumeStepPercent: Int
        get() = (p()?.getInt(KEY_HA_VOLUME_STEP, 5) ?: 5)
            .takeIf { it in HA_VOLUME_STEPS } ?: 5
        set(value) {
            p()?.edit()?.putInt(KEY_HA_VOLUME_STEP, value.takeIf { it in HA_VOLUME_STEPS } ?: 5)?.apply()
        }

    /** Mirror Jellyfin playback volume/remote changes onto the HA entity. */
    var haBridgeJellyfinVolume: Boolean
        get() = p()?.getBoolean(KEY_HA_BRIDGE_JELLYFIN, true) ?: true
        set(value) {
            p()?.edit()?.putBoolean(KEY_HA_BRIDGE_JELLYFIN, value)?.apply()
        }

    /** Capture TV remote volume keys for HA. Off by default (pass to OS/CEC). */
    var haCaptureVolumeKeys: Boolean
        get() = p()?.getBoolean(KEY_HA_CAPTURE_KEYS, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_HA_CAPTURE_KEYS, value)?.apply()
        }

    /** Show the volume control overlay on Now Playing. Off by default. */
    var haShowNowPlayingVolume: Boolean
        get() = p()?.getBoolean(KEY_HA_SHOW_NP_VOLUME, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_HA_SHOW_NP_VOLUME, value)?.apply()
        }

    /** Saved server URL, falling back to the optional `.env` dev default. */
    fun effectiveHaServerUrl(): String = haServerUrl.ifBlank { BuildConfig.HA_URL }

    /** Saved access token, falling back to the optional `.env` dev default. */
    fun effectiveHaAccessToken(): String = haAccessToken.ifBlank { BuildConfig.HA_TOKEN }

    // ---- Screensaver -------------------------------------------------------
    private const val KEY_SCREENSAVER = "screensaver_content"
    private const val KEY_SCREENSAVER_IN_APP = "screensaver_in_app"

    /** Settings > Screensaver. An unknown stored id reads as the cover. */
    var screensaverContent: ScreensaverContent
        get() = p()?.getString(KEY_SCREENSAVER, null)
            .let { id -> ScreensaverContent.entries.firstOrNull { it.id == id } }
            ?: ScreensaverContent.COVER
        set(value) {
            p()?.edit()?.putString(KEY_SCREENSAVER, value.id)?.apply()
        }

    /** Show the screensaver over Aura itself while music plays. Off by default. */
    var screensaverInApp: Boolean
        get() = p()?.getBoolean(KEY_SCREENSAVER_IN_APP, false) ?: false
        set(value) {
            p()?.edit()?.putBoolean(KEY_SCREENSAVER_IN_APP, value)?.apply()
        }
}

/** What the screensaver shows while music plays. [id] is the stored value. */
enum class ScreensaverContent(val id: String) {
    COVER("cover"),
    LYRICS("lyrics"),
    VISUALIZER("visualizer")
}

/** What Now Playing draws along with the music. [id] is the stored value. */
enum class VisualizerStyle(val id: String) {
    OFF("off"),
    SPECTRUM("spectrum"),
    WAVE("wave"),

    /** The whole track's shape as the seek bar. */
    WAVEFORM("waveform")
}

@Serializable
internal data class ResumePointEntry(
    val positionMs: Long,
    val savedAtMs: Long
)

/**
 * Resume points, kept LOCALLY.
 *
 * Jellyfin 12.2.0 does not write UserData.PlaybackPositionTicks from
 * /Sessions/Playing/Progress or /Stopped — verified against the live server by
 * posting spec-shaped reports with a 70 s position and reading the item back
 * (still 0). So "resume where you left off" has to be remembered by Aura.
 *
 * Stored as a JSON map keyed by server, user and item, pruned to the newest
 * [POSITION_LIMIT] entries per profile and expired after [POSITION_TTL_MS].
 */
object ResumePoints {
    private const val TAG = "AURA_RESUME"
    private const val KEY = "resume_points_by_profile"
    private const val LEGACY_KEY = "resume_points"
    private const val POSITION_LIMIT = 400
    internal const val POSITION_TTL_MS = 30L * 24 * 60 * 60 * 1000

    private val entriesSerializer = MapSerializer(String.serializer(), ResumePointEntry.serializer())
    private val lock = Any()
    private var cache: MutableMap<String, ResumePointEntry>? = null
    internal var clock: () -> Long = System::currentTimeMillis

    private fun prefs() = Prefs.file()

    private fun profilePrefix(session: Session): String =
        "${Uri.encode(session.serverUrl.trimEnd('/'))}/${Uri.encode(session.userId)}/"

    private fun key(session: Session, itemId: String): String =
        profilePrefix(session) + Uri.encode(itemId)

    private fun decodeLegacy(raw: String): MutableMap<String, ResumePointEntry> =
        raw.split('|').mapNotNull { entry ->
            val id = entry.substringBefore(':', "")
            val value = entry.substringAfter(':', "")
            val positionMs = value.substringBefore(':', "").toLongOrNull()
            val savedAtMs = value.substringAfter(':', "").toLongOrNull()
            if (id.isBlank() || positionMs == null || savedAtMs == null) null
            else id to ResumePointEntry(positionMs, savedAtMs)
        }.toMap().toMutableMap()

    private fun persist(map: Map<String, ResumePointEntry>) {
        prefs()?.edit()?.putString(KEY, jellyfinJson.encodeToString(entriesSerializer, map))?.apply()
    }

    private fun load(): MutableMap<String, ResumePointEntry> = synchronized(lock) {
        cache?.let { return it }
        val prefs = prefs()
        // Legacy bookmarks have no owner and cannot be safely assigned.
        if (prefs?.contains(LEGACY_KEY) == true) prefs.edit().remove(LEGACY_KEY).apply()
        val raw = prefs?.getString(KEY, null)
        val parsed = if (raw.isNullOrBlank()) mutableMapOf() else
            // Best-effort decode: corrupt resume-points string resets to empty map rather than blocking playback.
            runCatching {
                if (raw.trimStart().startsWith("{")) {
                    jellyfinJson.decodeFromString(entriesSerializer, raw).toMutableMap()
                } else {
                    // Backwards-compatible read of pre-JSON "key:positionMs:epochMs" pipe-delimited prefs.
                    decodeLegacy(raw)
                }
            }.onFailure { e ->
                Log.w(TAG, "resume points decode failed: ${e::class.java.simpleName}")
            }.getOrElse { mutableMapOf() }
        cache = parsed
        parsed
    }

    /** Remember where [itemId] was left. Called from the reporter every ~10 s. */
    fun save(session: Session, itemId: String, positionMs: Long) {
        if (itemId.isBlank() || positionMs < 5_000L) return
        synchronized(lock) {
            val map = load()
            val prefix = profilePrefix(session)
            map[prefix + Uri.encode(itemId)] = ResumePointEntry(positionMs, clock())
            if (map.size > POSITION_LIMIT) {
                val profileEntries = map.entries.filter { it.key.startsWith(prefix) }
                if (profileEntries.size > POSITION_LIMIT) {
                    profileEntries.sortedByDescending { it.value.savedAtMs }
                        .drop(POSITION_LIMIT)
                        .forEach { map.remove(it.key) }
                }
            }
            persist(map)
        }
    }

    /** Saved position for [itemId], or null when stale/unknown. */
    fun position(session: Session, itemId: String): Long? = synchronized(lock) {
        val entry = load()[key(session, itemId)] ?: return null
        if (clock() - entry.savedAtMs > POSITION_TTL_MS) return null
        entry.positionMs
    }

    fun forget(session: Session, itemId: String) {
        synchronized(lock) {
            val map = load()
            if (map.remove(key(session, itemId)) != null) {
                persist(map)
            }
        }
    }

    /** Drops all cached and persisted resume points and restores the default clock. */
    fun clear() = synchronized(lock) {
        cache = null
        clock = System::currentTimeMillis
        prefs()?.edit()?.remove(KEY)?.remove(LEGACY_KEY)?.apply()
    }

    /** Drops only the in-memory cache so the next read reloads from SharedPreferences. */
    internal fun reset() = synchronized(lock) {
        cache = null
    }
}
