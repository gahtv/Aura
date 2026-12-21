package com.hans.aura.di

import android.content.Context
import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.CacheDisk
import com.hans.aura.data.Favorites
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.Lrclib
import com.hans.aura.data.PagedLibrary
import com.hans.aura.ui.library.SortMode
import com.hans.aura.ui.library.sortModesFor
import com.hans.aura.ui.theme.ArtworkSeedCache

/**
 * Session-owned Library browse view preferences: the selected sort per tab
 * (Liked has its own key) and the per-view "Only Atmos" pill override. Held
 * here instead of file-private singletons so sign-out and profile switches
 * clear them with the rest of the session.
 */
class LibraryViewPrefs {
    private val sortModes = mutableMapOf<String, SortMode>()
    private val atmosOverrides = mutableMapOf<String, Boolean>()

    @Synchronized
    fun sortMode(key: String, kind: String): SortMode =
        sortModes[key] ?: sortModesFor(kind).first()

    @Synchronized
    fun setSortMode(key: String, mode: SortMode) {
        sortModes[key] = mode
    }

    @Synchronized
    fun atmosOverride(key: String): Boolean = atmosOverrides[key] ?: false

    @Synchronized
    fun setAtmosOverride(key: String, on: Boolean) {
        atmosOverrides[key] = on
    }

    @Synchronized
    fun clear() {
        sortModes.clear()
        atmosOverrides.clear()
    }
}

/**
 * Owns every session-scoped in-memory and disk-backed cache store.
 *
 * Clearing a session (sign-out, server change, profile switch) funnels through
 * [reset] instead of scattered `.clear()` calls across global objects, so a
 * session-scoped store cannot silently leak across sessions.
 */
class SessionScope(
    val libraryCache: LibraryCache = LibraryCache(),
    val pagedLibrary: PagedLibrary = PagedLibrary(),
    val atmosFilter: AtmosFilter = AtmosFilter(),
    val atmosCatalog: AtmosCatalog = AtmosCatalog(atmosFilter),
    val favorites: Favorites = Favorites(libraryCache, pagedLibrary),
    val artworkSeeds: ArtworkSeedCache = ArtworkSeedCache(),
    val lrclib: Lrclib = Lrclib(),
    val libraryViewPrefs: LibraryViewPrefs = LibraryViewPrefs()
) {
    /** Pre-clear store sizes captured atomically by [reset] for `AURA_AUTH` logs. */
    data class EvictedCounts(
        val library: Int,
        val paged: Int,
        val atmos: Int,
        val palette: Int,
        val lrclib: Int
    )

    constructor(
        appContext: Context,
        cacheDisk: CacheDisk?,
        atmosFilter: AtmosFilter = AtmosFilter()
    ) : this(
        libraryCache = LibraryCache().apply {
            init(appContext)
            install(cacheDisk)
        },
        pagedLibrary = PagedLibrary(),
        atmosFilter = atmosFilter,
        atmosCatalog = AtmosCatalog(atmosFilter).apply {
            install(cacheDisk)
        }
    )

    @Synchronized
    fun reset(): EvictedCounts {
        val counts = EvictedCounts(
            library = libraryCache.size,
            paged = pagedLibrary.size,
            atmos = atmosCatalog.size,
            palette = artworkSeeds.size,
            lrclib = lrclib.size
        )
        libraryCache.clear()
        favorites.clear()
        pagedLibrary.clear()
        atmosCatalog.clear()
        atmosFilter.resetCatalog()
        artworkSeeds.clear()
        lrclib.clear()
        libraryViewPrefs.clear()
        // In-flight library-list refreshes and paged cursors belong to the old
        // session; reset them here so every teardown path owns this.
        LibraryFilter.onSessionChanged()
        return counts
    }
}
