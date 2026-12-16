package com.hans.aura.di

import android.content.Context
import com.hans.aura.data.AtmosCatalog
import com.hans.aura.data.CacheDisk
import com.hans.aura.data.Favorites
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.Lrclib
import com.hans.aura.data.PagedLibrary
import com.hans.aura.ui.theme.ArtworkSeedCache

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
    val atmosCatalog: AtmosCatalog = AtmosCatalog(),
    val favorites: Favorites = Favorites(libraryCache, pagedLibrary),
    val artworkSeeds: ArtworkSeedCache = ArtworkSeedCache(),
    val lrclib: Lrclib = Lrclib()
) {
    /** Pre-clear store sizes captured atomically by [reset] for `AURA_AUTH` logs. */
    data class EvictedCounts(
        val library: Int,
        val paged: Int,
        val atmos: Int,
        val palette: Int,
        val lrclib: Int
    )

    constructor(appContext: Context, cacheDisk: CacheDisk?) : this(
        libraryCache = LibraryCache().apply {
            init(appContext)
            install(cacheDisk)
        },
        pagedLibrary = PagedLibrary(),
        atmosCatalog = AtmosCatalog().apply {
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
        artworkSeeds.clear()
        lrclib.clear()
        return counts
    }
}
