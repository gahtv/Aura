package com.hans.aura.ui.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.hans.aura.model.Track
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.TrackRow
import com.hans.aura.ui.common.coordinatedFocusTarget

internal const val DetailBio = "bio"
internal const val DetailBack = "back"
internal const val DetailRetry = "retry"
internal val DetailBody = RegionId("detail_body")
private val DetailHeader = RegionId("detail_header")

internal data class DetailRow(val key: String, val removable: Boolean) {
    val overflow = "$key/overflow"
    val remove = "$key/remove"
    val leaves = if (removable) listOf(key, overflow, remove) else listOf(key, overflow)
}

internal fun detailTrackKeys(tracks: List<Track>): List<String> {
    val occurrences = mutableMapOf<String, Int>()
    return tracks.map { track ->
        val entry = track.playlistItemId?.takeIf(String::isNotBlank)
        val identity = if (entry != null) "entry:$entry" else "track:${track.id}"
        val occurrence = occurrences.getOrDefault(identity, 0)
        occurrences[identity] = occurrence + 1
        "$occurrence/$identity"
    }
}

internal class DetailGraph(
    private val actions: List<String>,
    private val bio: Boolean,
    private val tabs: List<String> = emptyList(),
    private val activeTab: String? = null,
    private val cards: List<String> = emptyList(),
    private val rows: List<DetailRow> = emptyList(),
    private val retry: Boolean = false,
    private val artist: Boolean = false,
    /** A second row of header actions, between the primary actions and Back. */
    private val extraActions: List<String> = emptyList()
) {
    private val body = cards.ifEmpty { rows.map { it.key } }
    private val first = if (retry) DetailRetry else body.firstOrNull()
    private val leftAnchor = actions.first()
    private val primaryActions = actions.filterNot { it == DetailBack }
    private val lastHeaderRow = extraActions.ifEmpty { primaryActions }
    private val bodyIndices = buildMap {
        cards.forEachIndexed { i, key -> put(key, i) }
        rows.forEachIndexed { i, row -> row.leaves.forEach { put(it, i) } }
    }
    val entry = if (artist) first ?: leftAnchor else if (retry && body.isEmpty()) DetailRetry else leftAnchor
    val keys = (actions + extraActions + tabs + bodyIndices.keys + listOfNotNull(
        DetailBio.takeIf { bio }, DetailRetry.takeIf { retry }
    )).toSet()

    fun id(scope: ScopeId, key: String) =
        FocusId(scope, if (key in bodyIndices) DetailBody else DetailHeader, TargetKey(key))

    fun fallback(key: String?): String {
        val row = key?.let { candidate -> rows.firstOrNull { it.remove == candidate || it.overflow == candidate } }
        return row?.key ?: if (artist) activeTab ?: entry else entry
    }

    fun edge(scope: ScopeId, key: String, dpad: Dpad): Edge {
        if (dpad == Dpad.Ok || dpad == Dpad.Back) return Edge.DelegateToSystem
        if (dpad == Dpad.Left && (key == leftAnchor || key == DetailBio || key == extraActions.firstOrNull())) {
            return Edge.OpenRail
        }
        val target = when {
            key == DetailBio -> when (dpad) {
                Dpad.Down -> leftAnchor
                Dpad.Right -> activeTab ?: first
                else -> null
            }
            key == DetailBack -> when (dpad) {
                Dpad.Up, Dpad.Left -> lastHeaderRow.last()
                Dpad.Right -> activeTab ?: first
                else -> null
            }
            key in primaryActions -> {
                val i = primaryActions.indexOf(key)
                when (dpad) {
                    Dpad.Left -> primaryActions.getOrNull(i - 1)
                    Dpad.Right -> primaryActions.getOrNull(i + 1) ?: activeTab ?: first
                    Dpad.Up -> DetailBio.takeIf { bio }
                    Dpad.Down -> extraActions.getOrNull(i.coerceAtMost(extraActions.lastIndex)) ?: DetailBack
                    else -> null
                }
            }
            key in extraActions -> {
                val i = extraActions.indexOf(key)
                when (dpad) {
                    Dpad.Left -> extraActions.getOrNull(i - 1)
                    Dpad.Right -> extraActions.getOrNull(i + 1) ?: activeTab ?: first
                    Dpad.Up -> primaryActions[i.coerceAtMost(primaryActions.lastIndex)]
                    Dpad.Down -> DetailBack
                    else -> null
                }
            }
            key in tabs -> {
                val i = tabs.indexOf(key)
                when (dpad) {
                    Dpad.Left -> tabs.getOrNull(i - 1) ?: leftAnchor
                    Dpad.Right -> tabs.getOrNull(i + 1)
                    Dpad.Down -> first
                    else -> null
                }
            }
            key == DetailRetry -> when (dpad) {
                Dpad.Left -> DetailBack
                Dpad.Up -> activeTab
                Dpad.Down -> body.firstOrNull()
                else -> null
            }
            key in bodyIndices && cards.isNotEmpty() -> {
                val i = bodyIndices.getValue(key)
                val column = i % 3
                when (dpad) {
                    Dpad.Left -> if (column == 0) leftAnchor else cards[i - 1]
                    Dpad.Right -> cards.getOrNull(i + 1).takeIf { column != 2 }
                    Dpad.Up -> cards.getOrNull(i - 3) ?: activeTab
                    Dpad.Down -> if ((i / 3 + 1) * 3 < cards.size) cards[(i + 3).coerceAtMost(cards.lastIndex)] else null
                    else -> null
                }
            }
            key in bodyIndices -> {
                val i = bodyIndices.getValue(key)
                val row = rows[i]
                val slot = row.leaves.indexOf(key)
                when (dpad) {
                    Dpad.Left -> row.leaves.getOrNull(slot - 1) ?: leftAnchor
                    Dpad.Right -> row.leaves.getOrNull(slot + 1)
                    Dpad.Up -> rows.getOrNull(i - 1)?.let { it.leaves[slot.coerceAtMost(it.leaves.lastIndex)] }
                        ?: activeTab ?: DetailRetry.takeIf { retry }
                    Dpad.Down -> rows.getOrNull(i + 1)?.let { it.leaves[slot.coerceAtMost(it.leaves.lastIndex)] }
                    else -> null
                }
            }
            else -> null
        }
        return target?.let { Edge.Move(id(scope, it)) } ?: Edge.Stay
    }
}

private class DetailVisit {
    var entered = false
    var stagedEpoch: Long? = null
}

@Composable
internal fun DetailFocus(
    graph: DetailGraph,
    stageEntry: Boolean = false,
    blocked: Boolean = false,
    replacement: String? = null,
    onReplacementHandled: () -> Unit = {}
): @Composable (String) -> Modifier {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    val windowActive = runtime?.isWindowActive == true
    val active = LocalDestinationActive.current
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val visit = remember(active, scope) { DetailVisit() }
    val available = last in graph.keys
    LaunchedEffect(runtime, scope, active, graph.entry, available, stageEntry, blocked, windowActive, replacement) {
        if (runtime == null || scope == null || !active || blocked || !windowActive) return@LaunchedEffect
        val target = when {
            replacement != null -> {
                onReplacementHandled()
                replacement
            }
            !visit.entered -> {
                visit.entered = true
                if (last == null && stageEntry) visit.stagedEpoch = runtime.inputEpoch
                last?.takeIf { it in graph.keys } ?: graph.entry
            }
            visit.stagedEpoch != null && !stageEntry -> {
                val untouched = visit.stagedEpoch == runtime.inputEpoch
                visit.stagedEpoch = null
                if (untouched) graph.entry else null
            }
            last != null && !available -> graph.fallback(last)
            else -> null
        }
        if (target != null) {
            val id = graph.id(scope, target)
            if (runtime.actualTarget() == id) last = target
            runtime.enter(id)
        }
    }
    return { key ->
        if (runtime == null || scope == null) Modifier
        else Modifier.coordinatedFocusTarget(runtime, graph.id(scope, key), ownsMovement = true) {
            graph.edge(scope, key, it)
        }.onFocusChanged {
            if (it.isFocused && active && visit.entered && (last == null || last != key)) last = key
        }
    }
}

@Composable
internal fun DetailTrackRow(
    row: DetailRow,
    graph: DetailGraph,
    focus: @Composable (String) -> Modifier,
    index: Int,
    track: Track,
    isCurrent: Boolean,
    atmos: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)? = null,
    onMenu: ((() -> Unit)?) -> Unit
) {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    val currentGraph = rememberUpdatedState(graph)
    val compatibilityInvoker = if (runtime == null) remember { FocusRequester() } else null
    TrackRow(
        index = index,
        track = track,
        isCurrent = isCurrent,
        atmos = atmos,
        onClick = onClick,
        menuInvoker = compatibilityInvoker,
        focusId = row.key,
        contentModifier = focus(row.key).then(
            if (compatibilityInvoker != null) Modifier.focusRequester(compatibilityInvoker) else Modifier
        ),
        overflowModifier = focus(row.overflow),
        removeModifier = if (onRemove != null) focus(row.remove) else Modifier,
        onRemove = onRemove,
        onLongPress = {
            val origin = runtime?.actualTarget()?.takeIf { it.scope == scope && it.key.value in row.leaves }
                ?: scope?.let { graph.id(it, row.key) }
            onMenu(if (runtime != null && origin != null) {
                {
                    val updated = currentGraph.value
                    val key = origin.key.value
                    val target = if (key in updated.keys) origin else updated.id(origin.scope, updated.fallback(key))
                    runtime.restoreFromModal(target)
                }
            } else null)
        }
    )
}
