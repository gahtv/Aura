package com.hans.aura.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget

internal const val BrowseRetry = "retry"
internal fun browseItem(key: String) = "item:$key"
internal fun browseFavorite(key: String) = "favorite:$key"
internal fun browseOverflow(key: String) = "overflow:$key"

internal class BrowseGraph(
    private val headers: List<List<String>>,
    content: List<List<String>>,
    val entry: String,
    private val rail: Boolean
) {
    private val rows = headers + content
    private val positions = buildMap {
        rows.forEachIndexed { row, keys -> keys.forEachIndexed { col, key -> put(key, row to col) } }
    }
    private val leaves = content.flatten()
    private val leafIndices = leaves.withIndex().associate { (index, key) -> key to index }

    fun contains(key: String) = key in positions
    fun contentIndex(key: String) = leafIndices[key] ?: -1
    fun isRailEdge(key: String) = rail && !key.startsWith("letter:") && positions[key]?.second == 0

    fun verticalRow(key: String, direction: Dpad): List<String>? {
        val (row, _) = positions[key] ?: return null
        return when (direction) {
            Dpad.Up -> rows.getOrNull(row - 1)
            Dpad.Down -> rows.getOrNull(row + 1)
            else -> null
        }
    }

    fun usesGeometricVertical(fromKey: String, targetRow: List<String>): Boolean {
        val fromRow = positions[fromKey]?.first ?: return false
        val targetRowIndex = targetRow.firstOrNull()?.let { positions[it]?.first } ?: return false
        val fromIsContent = fromRow >= headers.size
        val targetIsContent = targetRowIndex >= headers.size
        val involvesLetters = fromKey.startsWith("letter:") ||
            targetRow.firstOrNull()?.startsWith("letter:") == true
        return involvesLetters || (fromIsContent != targetIsContent)
    }

    fun neighbor(key: String, direction: Dpad): String? {
        val (row, col) = positions.getValue(key)
        fun vertical(index: Int): String? =
            rows.getOrNull(index)?.let { it[minOf(col, it.lastIndex)] }
        return when (direction) {
            Dpad.Up -> vertical(row - 1)
            Dpad.Down -> vertical(row + 1)
            Dpad.Left -> rows[row].getOrNull(col - 1)
            Dpad.Right -> rows[row].getOrNull(col + 1)
            else -> null
        }
    }

    fun candidates(key: String?, oldContentIndex: Int): List<String> =
        listOfNotNull(
            key?.takeIf(::contains),
            if (oldContentIndex >= 0 && leaves.isNotEmpty()) {
                leaves[oldContentIndex.coerceAtMost(leaves.lastIndex)]
            } else null,
            entry,
            headers.last().first()
        ).distinct()
}

internal class BrowseFocus(
    val runtime: FocusRuntime?,
    private val scope: ScopeId?,
    private val region: RegionId,
    val graph: BrowseGraph,
    private val onFocused: (String) -> Unit
) {
    fun id(key: String): FocusId? = scope?.let { FocusId(it, region, TargetKey(key)) }

    fun enter(key: String) {
        id(key)?.let { runtime?.enter(it) }
    }

    @Composable
    fun target(key: String): Modifier {
        val observer = Modifier.onFocusChanged { if (it.isFocused) onFocused(key) }
        val id = id(key) ?: return observer
        val runtime = runtime ?: return observer
        return observer.coordinatedFocusTarget(runtime, id, ownsMovement = true) { direction ->
            when {
                direction == Dpad.Ok || direction == Dpad.Back -> Edge.DelegateToSystem
                direction == Dpad.Left && graph.isRailEdge(key) -> Edge.OpenRail
                direction == Dpad.Up || direction == Dpad.Down -> {
                    val targetRow = graph.verticalRow(key, direction)
                    val geometric = targetRow
                        ?.takeIf { graph.usesGeometricVertical(key, it) }
                        ?.let { row -> runtime.nearestHorizontally(id, row.mapNotNull(::id)) }
                    val target = geometric ?: graph.neighbor(key, direction)?.let { requireNotNull(id(it)) }
                    target?.let { Edge.Move(it) } ?: Edge.Stay
                }
                else -> graph.neighbor(key, direction)?.let { Edge.Move(requireNotNull(id(it))) } ?: Edge.Stay
            }
        }
    }

    @Composable
    fun Materialize(indices: Map<String, Int>, scroll: suspend (Int) -> Unit) {
        if (runtime != null && scope != null) {
            FocusMaterializer(runtime, scope, region) { key -> indices[key.value]?.let { scroll(it) } }
        }
    }
}

@Composable
internal fun rememberBrowseFocus(
    name: String,
    graph: BrowseGraph,
    loading: Boolean = false,
    stagedEntry: String? = null,
    covered: Boolean = false
): BrowseFocus {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    val active = LocalDestinationActive.current
    val windowActive = runtime?.isWindowActive == true
    var savedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var savedIndex by rememberSaveable { mutableIntStateOf(-1) }
    val focus = BrowseFocus(runtime, scope, RegionId(name), graph) { key ->
        if (active && !covered) {
            savedKey = key
            savedIndex = graph.contentIndex(key)
        }
    }
    var stage by remember(active, scope) { mutableStateOf<Pair<String, Long>?>(null) }
    fun candidates(origin: FocusId? = null) =
        graph.candidates(origin?.key?.value ?: savedKey, savedIndex).mapNotNull(focus::id)
    val latestCandidates by rememberUpdatedState<(FocusId?) -> List<FocusId>> { origin ->
        if (origin == null && loading && savedKey == null && runtime != null) {
            stage = graph.entry to runtime.inputEpoch
        }
        candidates(origin)
    }
    if (runtime != null && scope != null) {
        DisposableEffect(runtime, scope) {
            runtime.registerDestinationReturn(scope) { latestCandidates(it) }
            onDispose { runtime.removeDestinationReturn(scope) }
        }
        LaunchedEffect(active, scope, graph, windowActive, loading, covered) {
            if (!active || !windowActive || covered || !runtime.owns(scope)) return@LaunchedEffect
            val actual = runtime.actualTarget()
            if (actual?.scope == scope && graph.contains(actual.key.value)) {
                savedKey = actual.key.value
                savedIndex = graph.contentIndex(actual.key.value)
                if (!loading && stage == (actual.key.value to runtime.inputEpoch) && stagedEntry != null) {
                    focus.enter(stagedEntry)
                }
            } else {
                if (loading && savedKey == null) stage = graph.entry to runtime.inputEpoch
                runtime.enter(candidates())
            }
            if (!loading) stage = null
        }
    }
    return focus
}
