package com.hans.aura.ui.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget

internal val SearchChromeRegion = RegionId("search_chrome")
internal val SearchRecentRegion = RegionId("search_recent")
internal val SearchArtistsRegion = RegionId("search_artists")
internal val SearchAlbumsRegion = RegionId("search_albums")
internal val SearchTracksRegion = RegionId("search_tracks")
internal val SearchCatalogRegion = RegionId("search_catalog")

internal object SearchTargets {
    val Back = TargetKey("back")
    val Field = TargetKey("field")
    val Voice = TargetKey("voice")
    val TipDismiss = TargetKey("tip_dismiss")
    val ClearHistory = TargetKey("clear_history")
    val ErrorRetry = TargetKey("error_retry")
    fun recent(term: String) = TargetKey("recent:$term")
    fun item(id: String) = TargetKey(id)
}

internal val LocalSearchFocusGraph = staticCompositionLocalOf<SearchFocusGraph?> { null }

internal data class SearchFocusGraph(
    val scope: ScopeId,
    val showTip: Boolean,
    val recentTerms: List<String>,
    val showError: Boolean,
    val artistIds: List<String>,
    val albumIds: List<String>,
    val trackIds: List<String>,
    val catalogIds: List<String>,
    val rememberedShelfItem: Map<RegionId, String> = emptyMap()
) {
    val backId = FocusId(scope, SearchChromeRegion, SearchTargets.Back)
    val fieldId = FocusId(scope, SearchChromeRegion, SearchTargets.Field)
    val voiceId = FocusId(scope, SearchChromeRegion, SearchTargets.Voice)
    val tipDismissId = FocusId(scope, SearchChromeRegion, SearchTargets.TipDismiss)
    val clearHistoryId = FocusId(scope, SearchRecentRegion, SearchTargets.ClearHistory)
    val errorRetryId = FocusId(scope, SearchChromeRegion, SearchTargets.ErrorRetry)

    fun recentId(term: String) = FocusId(scope, SearchRecentRegion, SearchTargets.recent(term))
    fun artistId(id: String) = FocusId(scope, SearchArtistsRegion, SearchTargets.item(id))
    fun albumId(id: String) = FocusId(scope, SearchAlbumsRegion, SearchTargets.item(id))
    fun trackId(id: String) = FocusId(scope, SearchTracksRegion, SearchTargets.item(id))
    fun catalogId(id: String) = FocusId(scope, SearchCatalogRegion, SearchTargets.item(id))

    private data class Band(val id: String, val entry: FocusId, val items: List<FocusId>)

    private val contentBands: List<Band> = buildList {
        if (recentTerms.isNotEmpty()) {
            val chips = recentTerms.map(::recentId) + clearHistoryId
            add(Band("recent", chips.first(), chips))
        }
        if (showError) add(Band("error", errorRetryId, listOf(errorRetryId)))
        if (artistIds.isNotEmpty()) {
            val ids = artistIds.map(::artistId)
            val entry = rememberedEntry(SearchArtistsRegion, artistIds, ::artistId)
            add(Band("artists", entry, ids))
        }
        if (albumIds.isNotEmpty()) {
            val ids = albumIds.map(::albumId)
            val entry = rememberedEntry(SearchAlbumsRegion, albumIds, ::albumId)
            add(Band("albums", entry, ids))
        }
        if (trackIds.isNotEmpty()) {
            val ids = trackIds.map(::trackId)
            val entry = rememberedEntry(SearchTracksRegion, trackIds, ::trackId)
            add(Band("tracks", entry, ids))
        }
        catalogIds.forEachIndexed { idx, id ->
            val cid = catalogId(id)
            add(Band("catalog:$idx", cid, listOf(cid)))
        }
    }

    private val bands: List<Band> = buildList {
        add(Band("header", backId, listOf(backId)))
        add(Band("bar", fieldId, listOf(fieldId, voiceId)))
        if (showTip) add(Band("tip", tipDismissId, listOf(tipDismissId)))
        addAll(contentBands)
    }

    private fun rememberedEntry(
        region: RegionId,
        ids: List<String>,
        build: (String) -> FocusId
    ): FocusId {
        val saved = rememberedShelfItem[region]
        val chosen = if (saved != null && saved in ids) saved else ids.first()
        return build(chosen)
    }

    fun firstResultTarget(): FocusId? = when {
        artistIds.isNotEmpty() -> artistId(artistIds.first())
        albumIds.isNotEmpty() -> albumId(albumIds.first())
        trackIds.isNotEmpty() -> trackId(trackIds.first())
        catalogIds.isNotEmpty() -> catalogId(catalogIds.first())
        showError -> errorRetryId
        else -> null
    }

    fun belowSearchField(): FocusId? =
        contentBands.firstOrNull()?.entry ?: if (showTip) tipDismissId else null

    fun belowVoice(): FocusId? =
        if (showTip) tipDismissId else contentBands.firstOrNull()?.entry

    fun resolveSavedResult(region: RegionId, key: String): FocusId? = when (region) {
        SearchArtistsRegion -> key.takeIf { it in artistIds }?.let(::artistId)
        SearchAlbumsRegion -> key.takeIf { it in albumIds }?.let(::albumId)
        SearchTracksRegion -> key.takeIf { it in trackIds }?.let(::trackId)
        SearchCatalogRegion -> key.takeIf { it in catalogIds }?.let(::catalogId)
        else -> null
    }

    fun fallbackAfterCatalogImport(importedId: String): FocusId {
        val idx = catalogIds.indexOf(importedId)
        val remaining = catalogIds.filter { it != importedId }
        if (remaining.isNotEmpty()) {
            val nextIdx = idx.coerceIn(0, remaining.lastIndex)
            return catalogId(remaining[nextIdx])
        }
        val firstCatalogBand = bands.indexOfFirst { it.id.startsWith("catalog:") }
        return bands.getOrNull(firstCatalogBand - 1)?.entry ?: fieldId
    }

    fun resolve(
        from: FocusId,
        key: Dpad,
        pickVertical: ((FocusId, List<FocusId>) -> FocusId?)? = null
    ): Edge {
        val bandIdx = bands.indexOfFirst { from in it.items }
        if (bandIdx < 0) return Edge.Stay
        val band = bands[bandIdx]
        val col = band.items.indexOf(from)
        return when (key) {
            Dpad.Up -> when {
                from == tipDismissId -> Edge.Move(voiceId)
                band.id == contentBands.firstOrNull()?.id -> Edge.Move(fieldId)
                else -> verticalTarget(from, bands.getOrNull(bandIdx - 1), pickVertical)
            }
            Dpad.Down -> when (from) {
                backId -> Edge.Move(fieldId)
                fieldId -> belowSearchField()?.let { Edge.Move(it) } ?: Edge.Stay
                voiceId -> belowVoice()?.let { Edge.Move(it) } ?: Edge.Stay
                else -> verticalTarget(from, bands.getOrNull(bandIdx + 1), pickVertical)
            }
            Dpad.Left -> if (col == 0) Edge.OpenRail else Edge.Move(band.items[col - 1])
            Dpad.Right -> band.items.getOrNull(col + 1)?.let { Edge.Move(it) } ?: Edge.Stay
            Dpad.Ok, Dpad.Back -> Edge.DelegateToSystem
        }
    }

    private fun verticalTarget(
        from: FocusId,
        target: Band?,
        pickVertical: ((FocusId, List<FocusId>) -> FocusId?)?
    ): Edge {
        if (target == null) return Edge.Stay
        val chosen = if (from != tipDismissId && target.items.size > 1) {
            pickVertical?.invoke(from, target.items) ?: target.entry
        } else {
            target.entry
        }
        return Edge.Move(chosen)
    }
}

@Composable
internal fun Modifier.searchTarget(id: FocusId): Modifier {
    val runtime = LocalFocusRuntime.current ?: return this
    val graph = LocalSearchFocusGraph.current ?: return this
    return coordinatedFocusTarget(runtime, id, ownsMovement = true, textEditor = id == graph.fieldId) { key ->
        graph.resolve(id, key, runtime::nearestHorizontally)
    }
}
