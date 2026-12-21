package com.hans.aura.ui.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import com.hans.aura.model.MediaItem
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget
import kotlinx.coroutines.flow.first

internal val HomeRegion = RegionId("home")

internal data class HomeFocusSlot(
    val row: String,
    val outerIndex: Int,
    val itemIndex: Int,
    val lane: Int,
    val column: Int,
    val key: String,
    val horizontal: Boolean,
    val itemId: String? = null
)

internal fun homeFocusSlots(
    rows: List<HomeRow>,
    keep: (MediaItem) -> Boolean = { true }
): List<HomeFocusSlot> = rows.flatMapIndexed { index, row ->
    val items = row.items
    if (items == null) {
        if (row.control) listOf(HomeFocusSlot(row.key, index, 0, 0, 0, row.key, false))
        else emptyList()
    } else {
        val occurrences = mutableMapOf<String, Int>()
        val quick = row.key == "quickAccess"
        items.filter(keep).let { if (quick) it.take(8) else it }.mapIndexed { i, item: MediaItem ->
            val occurrence = occurrences.getOrDefault(item.id, 0)
            occurrences[item.id] = occurrence + 1
            HomeFocusSlot(row.key, index, i, if (quick) i / 4 else 0, if (quick) i % 4 else i,
                "${row.key}:${item.id}:$occurrence", horizontal = !quick, itemId = item.id)
        }
    }
}

internal class HomeFocusGraph(val slots: List<HomeFocusSlot>) {
    private val lanes = slots.groupBy { it.row to it.lane }.values.toList()
    private val byKey = slots.associateBy { it.key }

    fun verticalLane(from: HomeFocusSlot, direction: Dpad): List<HomeFocusSlot>? {
        val lane = lanes.indexOfFirst { it.first().row == from.row && it.first().lane == from.lane }
        if (lane < 0) return null
        return when (direction) {
            Dpad.Up -> lanes.getOrNull(lane - 1)
            Dpad.Down -> lanes.getOrNull(lane + 1)
            else -> null
        }
    }

    fun edge(from: HomeFocusSlot, direction: Dpad): HomeFocusSlot? {
        val lane = lanes.indexOfFirst { it.first().row == from.row && it.first().lane == from.lane }
        if (lane < 0) return null
        return when (direction) {
            Dpad.Left -> lanes[lane].getOrNull(from.column - 1)
            Dpad.Right -> lanes[lane].getOrNull(from.column + 1)
            Dpad.Up -> lanes.getOrNull(lane - 1)?.let { it[from.column.coerceAtMost(it.lastIndex)] }
            Dpad.Down -> lanes.getOrNull(lane + 1)?.let { it[from.column.coerceAtMost(it.lastIndex)] }
            else -> null
        }
    }

    fun candidates(key: String?, row: String?, column: Int): List<HomeFocusSlot> = buildList {
        byKey[key]?.let(::add)
        val peers = slots.filter { it.row == row }
        peers.sortedBy { kotlin.math.abs(it.itemIndex - column) }.forEach(::add)
        slots.firstOrNull()?.let(::add)
        addAll(slots)
    }.distinct()
}

internal class HomeFocusBindings(
    private val runtime: FocusRuntime?,
    private val scope: ScopeId?,
    private val graph: HomeFocusGraph,
    private val shelfStates: Map<String, LazyListState>,
    private val entry: HomeFocusSlot? = null,
    private val save: (HomeFocusSlot) -> Unit
) {
    fun slots(row: String) = graph.slots.filter { it.row == row }
    fun shelf(row: String) = shelfStates.getValue(row)

    @Composable
    fun modifier(slot: HomeFocusSlot, opensRail: Boolean = slot.itemId != null): Modifier {
        val modifier = Modifier
            .then(if (entry != null && entry != slot) Modifier.focusProperties { canFocus = false } else Modifier)
            .onFocusChanged { if (it.isFocused) save(slot) }
        val activeRuntime = runtime ?: return modifier
        val focusScope = scope ?: return modifier
        return modifier.coordinatedFocusTarget(activeRuntime, id(focusScope, slot), ownsMovement = true) { direction ->
            val nextId = if (direction == Dpad.Up || direction == Dpad.Down) {
                val targetLane = graph.verticalLane(slot, direction)
                if (targetLane != null) {
                    val laneIds = targetLane.map { id(focusScope, it) }
                    activeRuntime.nearestHorizontally(id(focusScope, slot), laneIds) ?: run {
                        // Target row is off-screen vertically: preserve viewport-relative column.
                        val fromOffset = if (slot.horizontal) {
                            (slot.column - shelf(slot.row).firstVisibleItemIndex).coerceAtLeast(0)
                        } else slot.column
                        val targetBase = if (targetLane.first().horizontal) {
                            shelf(targetLane.first().row).firstVisibleItemIndex
                        } else 0
                        id(focusScope, targetLane[(targetBase + fromOffset).coerceIn(0, targetLane.lastIndex)])
                    }
                } else null
            } else {
                graph.edge(slot, direction)?.let { id(focusScope, it) }
            }
            when {
                nextId != null -> Edge.Move(nextId)
                direction == Dpad.Left && slot.column == 0 && opensRail -> Edge.OpenRail
                direction == Dpad.Ok || direction == Dpad.Back -> Edge.DelegateToSystem
                else -> Edge.Stay
            }
        }
    }

    suspend fun reveal(key: TargetKey, outer: LazyListState, savedKey: String?, savedOffset: Int) {
        val slot = graph.slots.firstOrNull { it.key == key.value } ?: return
        revealHomeSlot(slot, outer, if (slot.horizontal) shelf(slot.row) else null,
            if (slot.key == savedKey) savedOffset else null)
    }

    companion object {
        fun id(scope: ScopeId, slot: HomeFocusSlot) = FocusId(scope, HomeRegion, TargetKey(slot.key))
    }
}

internal suspend fun revealHomeSlot(
    slot: HomeFocusSlot,
    outer: LazyListState,
    shelf: LazyListState?,
    savedOffset: Int?
) {
    val visible = outer.layoutInfo.visibleItemsInfo.firstOrNull { it.key == slot.row }
    if (visible == null || savedOffset != null && visible.offset != savedOffset) {
        outer.scrollToItem(slot.outerIndex, -(savedOffset ?: 0))
    }
    if (shelf == null) return
    val layout = snapshotFlow { shelf.layoutInfo }.first { it.totalItemsCount > slot.itemIndex }
    if (layout.visibleItemsInfo.none { it.key == slot.key }) shelf.scrollToItem(slot.itemIndex)
}
