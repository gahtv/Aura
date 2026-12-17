package com.hans.aura.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget

internal val SettingsRegion = RegionId("settings")
internal val LocalSettingsRows = staticCompositionLocalOf<List<List<List<String>>>?> { null }

internal fun settingsId(scope: ScopeId, key: String) = FocusId(scope, SettingsRegion, TargetKey(key))

@Composable
internal fun Modifier.settingsTarget(key: String, adjustsValue: Boolean = false): Modifier {
    val runtime = LocalFocusRuntime.current ?: return this
    val scope = LocalFocusScope.current ?: return this
    val rows = LocalSettingsRows.current?.flatten() ?: return this
    val rowIndex = rows.indexOfFirst { key in it }
    check(rowIndex >= 0) { "Missing Settings focus target: $key" }
    val row = rows[rowIndex]
    val column = row.indexOf(key)
    fun move(to: String?) = to?.let { Edge.Move(settingsId(scope, it)) } ?: Edge.Stay
    fun vertical(index: Int) = move(rows.getOrNull(index)?.let { it[minOf(column, it.lastIndex)] })
    return coordinatedFocusTarget(runtime, settingsId(scope, key), ownsMovement = true) {
        when (it) {
            Dpad.Up -> vertical(rowIndex - 1)
            Dpad.Down -> vertical(rowIndex + 1)
            Dpad.Left -> when {
                adjustsValue -> Edge.DelegateToSystem
                column == 0 -> Edge.OpenRail
                else -> move(row[column - 1])
            }
            Dpad.Right -> if (adjustsValue) Edge.DelegateToSystem else move(row.getOrNull(column + 1))
            else -> Edge.DelegateToSystem
        }
    }
}
