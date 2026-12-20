package com.hans.aura.data

import android.net.Uri
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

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
class ResumePointStore {
    private val TAG = "AURA_RESUME"
    private val KEY = "resume_points_by_profile"
    private val LEGACY_KEY = "resume_points"
    private val POSITION_LIMIT = 400
    internal val POSITION_TTL_MS = 30L * 24 * 60 * 60 * 1000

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
