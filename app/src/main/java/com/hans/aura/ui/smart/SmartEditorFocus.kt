package com.hans.aura.ui.smart

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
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
import com.hans.aura.ui.common.focusTraceItem
import com.hans.aura.ui.common.tryRequestFocus

internal val SmartEditorRegion = RegionId("smart_editor")

/**
 * Directional graph of the editor: [rows] lists the focusable controls of each row, top to
 * bottom. UP and DOWN land on the first control of the next row, LEFT and RIGHT move inside a
 * row, and LEFT from the first control opens the rail. Rows hold different controls, so a
 * search by position would skip rows with nothing straight above or below the cursor.
 */
internal class SmartEditorFocus(
    private val runtime: FocusRuntime?,
    private val scope: ScopeId?,
    private val rows: List<List<String>>
) {
    // Only for hosts without the focus runtime (previews and bare tests).
    private val requesters = mutableMapOf<String, FocusRequester>()
    private fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }

    fun id(key: String): FocusId? = scope?.let { FocusId(it, SmartEditorRegion, TargetKey(key)) }

    /** Lazy-list row of [key], counting the rows' items only. */
    fun rowOf(key: String): Int = rows.indexOfFirst { key in it }

    fun move(key: String) {
        val id = id(key)
        if (runtime != null && id != null) runtime.enter(id) else requester(key).tryRequestFocus()
    }

    private fun neighbour(key: String, direction: Dpad): String? {
        val row = rowOf(key)
        if (row < 0) return null
        val column = rows[row].indexOf(key)
        return when (direction) {
            Dpad.Up -> rows.getOrNull(row - 1)?.first()
            Dpad.Down -> rows.getOrNull(row + 1)?.first()
            Dpad.Left -> rows[row].getOrNull(column - 1)
            Dpad.Right -> rows[row].getOrNull(column + 1)
            else -> null
        }
    }

    @Composable
    fun target(key: String, textEditor: Boolean = false): Modifier {
        val id = id(key)
        if (runtime == null || id == null) {
            return Modifier.focusTraceItem(SmartEditorRegion.value, key).focusRequester(requester(key)).focusProperties {
                up = neighbour(key, Dpad.Up)?.let(::requester) ?: FocusRequester.Cancel
                down = neighbour(key, Dpad.Down)?.let(::requester) ?: FocusRequester.Cancel
                right = neighbour(key, Dpad.Right)?.let(::requester) ?: FocusRequester.Cancel
                neighbour(key, Dpad.Left)?.let { left = requester(it) }
            }
        }
        return Modifier.focusTraceItem(SmartEditorRegion.value, key)
            .coordinatedFocusTarget(runtime, id, ownsMovement = true, textEditor = textEditor) { direction ->
                when {
                    direction == Dpad.Ok || direction == Dpad.Back -> Edge.DelegateToSystem
                    direction == Dpad.Left && rows.getOrNull(rowOf(key))?.firstOrNull() == key -> Edge.OpenRail
                    else -> neighbour(key, direction)?.let { Edge.Move(FocusId(id.scope, id.region, TargetKey(it))) }
                        ?: Edge.Stay
                }
            }
    }

    /** Reveals a row of the lazy list before focus moves to it. */
    @Composable
    fun Materialize(reveal: suspend (Int) -> Unit) {
        if (runtime != null && scope != null) {
            FocusMaterializer(runtime, scope, SmartEditorRegion) { key -> rowOf(key.value).takeIf { it >= 0 }?.let { reveal(it) } }
        }
    }

    /** Puts focus on [key] once per [token], when this destination is the one on screen. */
    @Composable
    fun Entry(key: String, token: Any) {
        val active = LocalDestinationActive.current
        val windowActive = runtime?.isWindowActive ?: true
        val entered = remember(token) { booleanArrayOf(false) }
        LaunchedEffect(this, token, active, windowActive) {
            if (entered[0] || !active || !windowActive) return@LaunchedEffect
            withFrameNanos { }
            entered[0] = true
            move(key)
        }
    }
}

@Composable
internal fun rememberSmartEditorFocus(rows: List<List<String>>): SmartEditorFocus {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    return remember(runtime, scope, rows) { SmartEditorFocus(runtime, scope, rows) }
}
