package com.hans.aura.data

import com.hans.aura.di.SessionScope
import com.hans.aura.model.Artwork
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import com.hans.aura.util.runCatchingCancellable
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Opt-in local copy of the music library ([Prefs.libraryIndex]).
 *
 * Sits behind [MediaRepository]: every read answers in the same wire shape the
 * server would, or null, and null always means "ask the server". SQL queries live
 * in [LibraryIndexQueries] and wire/record mapping in [LibraryIndexMapping.kt].
 */
class LibraryIndex(
    internal val dao: LibraryIndexDao,
    private val api: () -> JellyfinApi,
    private val session: () -> Session?,
    private val enabled: () -> Boolean = { Prefs.libraryIndex },
    internal val now: () -> Long = System::currentTimeMillis,
    private val writer: CoroutineDispatcher = backgroundWriter(),
    internal val sessionScope: SessionScope = SessionScope()
) {
    sealed interface Status {
        data object Idle : Status
        /** [firstSync]: nothing is served from the index yet. */
        data class Syncing(val firstSync: Boolean, val done: Int, val total: Int) : Status
        data class Ready(val tracks: Int, val refreshedAtMs: Long) : Status
        data class Failed(val ready: Boolean) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status = _status.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    /** Bumped when a sync, or switching the index off, changed what the lists show. */
    val revision = _revision.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + writer)
    internal var running: Job? = null
        private set
    private var runningKey: String? = null
    private var runningForced = false
    /** A manual refresh asked for while an ordinary one was running. */
    private var forcePending = false

    /** Bumped by every local playlist edit, so an older server read cannot undo it. */
    private val playlistEdits = ConcurrentHashMap<String, Int>()

    /** Edited playlists whose new rows have not arrived yet; the server answers for them. */
    private val dirtyPlaylists = ConcurrentHashMap.newKeySet<String>()

    /** Keeps every Random browse stable while it is paged, also across syncs. */
    private val randomOrders = ConcurrentHashMap<String, List<Long>>()

    private val queries = LibraryIndexQueries(this, randomOrders, dirtyPlaylists)

    /** Bumped after every stored like, so a page read before it is not kept. */
    @Volatile
    internal var favoriteWrites = 0
        private set

    // ---- Lifecycle ------------------------------------------------------------

    @Synchronized
    fun refresh(force: Boolean = false) {
        if (!enabled()) return
        val session = session() ?: return
        val key = scopeKey(session)
        if (running?.isActive == true && runningKey == key) {
            if (force && !runningForced) forcePending = true
            return
        }
        running?.cancel()
        runningKey = key
        runningForced = force
        forcePending = false
        running = scope.launch {
            sync(session, key, force)
            if (forceAgain(coroutineContext[Job])) sync(session, key, force = true)
        }
    }

    @Synchronized
    private fun forceAgain(job: Job?): Boolean {
        if (job !== running) return false
        val again = forcePending
        forcePending = false
        runningForced = again
        if (!again) runningKey = null
        return again
    }

    private suspend fun sync(session: Session, key: String, force: Boolean) {
        val ready = try {
            dao.scope(key)?.ready == true
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            // Best-effort scope check: if the local DB read fails, treat index as not ready and let sync run.
            AuraLog.w(AuraTag.INDEX, "library index scope read failed, treating as not ready", e)
            false
        }
        val sync = LibraryIndexSync(this, api(), session.userId, key)
        try {
            val result = sync.run(force)
            if (result.changed) publishChange(sync.removed)
            _status.value = Status.Ready(result.tracks, result.refreshedAtMs)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            AuraLog.w(AuraTag.INDEX, "library index sync failed", e)
            if (ready && sync.changes > 0) publishChange(sync.removed)
            _status.value = Status.Failed(ready)
        }
    }

    /** Stops the sync and returns the background job that drops every row. */
    @Synchronized
    fun reset(): Job {
        running?.cancel()
        running = null
        runningKey = null
        forcePending = false
        randomOrders.clear()
        playlistEdits.clear()
        dirtyPlaylists.clear()
        _status.value = Status.Idle
        return scope.launch {
            runCatchingCancellable { dao.deleteAllScopes() }
                .onFailure { AuraLog.w(AuraTag.INDEX, "library index clear failed: ${it.message}") }
        }
    }

    fun switchedOff() {
        reset()
        _revision.update { it + 1 }
        sessionScope.pagedLibrary.evictWhere { it.startsWith("lib_") }
    }

    internal fun isOn(): Boolean = enabled()

    /** True when the lists are answered locally right now. */
    suspend fun isReady(): Boolean = read { true } == true

    internal fun progress(firstSync: Boolean, done: Int, total: Int) {
        _status.value = Status.Syncing(firstSync, done, total)
    }

    internal fun isCurrent(key: String): Boolean = enabled() && session()?.let(::scopeKey) == key

    private fun publishChange(removed: Set<String>) {
        if (removed.isNotEmpty()) sessionScope.pagedLibrary.removeItems(removed)
        _revision.update { it + 1 }
        sessionScope.pagedLibrary.evictWhere { it.startsWith("lib_") && ":Random:" !in it }
        sessionScope.libraryCache.evictWhere { key -> STALE_AFTER_SYNC.any(key::startsWith) }
    }

    private fun scopeKey(session: Session): String = listOf(
        session.serverUrl.trimEnd('/'), session.userId,
        LibraryFilter.musicParents().joinToString(",") { it ?: "*" },
        "v$PAYLOAD_VERSION"
    ).joinToString("|")

    // ---- Reads ----------------------------------------------------------------

    suspend fun libraryPage(
        kind: String,
        sortBy: String,
        desc: Boolean,
        likedOnly: Boolean,
        atmos: Boolean,
        letter: String?,
        startIndex: Int,
        limit: Int
    ): ItemsResponse? = queries.libraryPage(kind, sortBy, desc, likedOnly, atmos, letter, startIndex, limit)

    suspend fun browse(query: LibraryFilter.ItemsQuery, maxAgeMs: Long? = null): ItemsResponse? =
        queries.browse(query, maxAgeMs)

    suspend fun genres(): List<JellyfinItem>? = queries.genres()

    suspend fun playlistItems(playlistId: String): List<JellyfinItem>? = queries.playlistItems(playlistId)

    suspend fun smartTracks(rules: SmartRules): List<JellyfinItem>? = queries.smartTracks(rules)

    suspend fun smartCovers(playlist: SmartPlaylist): List<Artwork>? = queries.smartCovers(playlist)

    suspend fun smartMatches(rules: SmartRules): Int? = queries.smartMatches(rules)

    suspend fun genreNames(): List<String>? = queries.genreNames()

    suspend fun artistNames(): List<String>? = queries.artistNames()

    internal suspend fun <T> read(maxAgeMs: Long? = null, block: (IndexScope) -> T?): T? {
        if (!enabled()) return null
        val key = scopeKey(session() ?: return null)
        return withContext(Dispatchers.IO) {
            try {
                dao.scope(key)
                    ?.takeIf { it.ready && (maxAgeMs == null || now() - it.refreshedAtMs in 0 until maxAgeMs) }
                    ?.let(block)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                AuraLog.w(AuraTag.INDEX, "library index read failed, using the server", e)
                null
            }
        }
    }

    // ---- Local changes --------------------------------------------------------

    private suspend fun write(block: (IndexScope) -> Unit) {
        if (!enabled()) return
        val key = scopeKey(session() ?: return)
        withContext(writer) {
            try {
                dao.scope(key)?.let(block)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                AuraLog.w(AuraTag.INDEX, "library index update failed", e)
            }
        }
    }

    suspend fun setFavorite(itemId: String, favorite: Boolean) = write {
        dao.setFavorite(it.id, itemId, favorite)
        // Only the writer thread gets here.
        favoriteWrites += 1
    }

    /** The server counts a track as played when its playback starts; so does this. */
    suspend fun recordPlay(itemId: String) = write { dao.recordPlay(it.id, itemId, now()) }

    internal fun playlistEdit(playlistId: String): Int = playlistEdits[playlistId] ?: 0

    internal fun playlistStored(playlistId: String, edit: Int) = synchronized(playlistEdits) {
        if (edit == playlistEdit(playlistId)) dirtyPlaylists.remove(playlistId)
    }

    fun playlistChanged(playlistId: String) {
        if (!enabled()) return
        synchronized(playlistEdits) {
            dirtyPlaylists.add(playlistId)
            playlistEdits.merge(playlistId, 1, Int::plus)
        }
        refetchPlaylist(playlistId)
    }

    suspend fun playlistCreated(playlistId: String, name: String, trackIds: List<String>) {
        if (!enabled()) return
        playlistEdits.merge(playlistId, 1, Int::plus)
        write { scope ->
            val item = JellyfinItem(
                id = playlistId, name = name, type = IndexKind.PLAYLIST, sortName = sortShape(name),
                dateCreated = Instant.ofEpochMilli(now()).toString(), childCount = trackIds.size
            )
            dao.upsert(scope.id, listOf(item.toRecord(scope.id, IndexKind.PLAYLIST))) { _, new -> new }
        }
        refetchPlaylist(playlistId)
    }

    private fun refetchPlaylist(playlistId: String) {
        val session = session() ?: return
        val key = scopeKey(session)
        val client = api()
        // Not the sync job: an edit must land even while a long first sync is running.
        val job = scope.launch {
            try {
                LibraryIndexSync(this@LibraryIndex, client, session.userId, key).refetchPlaylist(playlistId)
            } catch (c: CancellationException) {
                throw c
            } catch (e: Exception) {
                AuraLog.w(AuraTag.INDEX, "playlist refetch failed id=$playlistId: ${e.message}")
            }
        }
        job.invokeOnCompletion { if (it == null) sessionScope.pagedLibrary.evictWhere { k -> k.startsWith("lib_playlists:") } }
    }

    companion object {
        /** Raised when the stored payload gains a field: 2 added the loudness gains. */
        internal const val PAYLOAD_VERSION = 2

        /** Lists in [LibraryCache] that repeat what the index holds. */
        private val STALE_AFTER_SYNC = listOf("lib_", "col:", "genre_albums:", "genre_tracks:", "genres:")

        private fun backgroundWriter(): CoroutineDispatcher = Executors.newSingleThreadExecutor { task ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                task.run()
            }, "aura-index").apply { isDaemon = true }
        }.asCoroutineDispatcher()

        /** The server's GetCleanValue: no accents, no case, punctuation as spaces. */
        fun cleanValue(value: String): String = LibraryIndexText.cleanValue(value)

        /** The server's GetSortName with its default settings; only for terms and new playlists. */
        internal fun sortShape(value: String): String = LibraryIndexText.sortShape(value)
    }
}
