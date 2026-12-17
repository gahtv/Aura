package com.hans.aura.ui.login

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import com.hans.aura.data.ServerBackend
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget

internal const val ServerField = "server"
internal const val UsernameField = "username"
internal const val PasswordField = "password"
internal const val TokenField = "token"
internal const val SignIn = "signIn"
internal const val SignInWithCode = "code"
internal const val CancelCode = "cancel"
internal val LoginRegion = RegionId("login")
internal val QuickConnectRegion = RegionId("quick_connect")

internal fun backendFocusKey(backend: ServerBackend): String = "backend:${backend.id}"

internal class LoginFocusGraph(
    backends: List<String>,
    profiles: List<String>,
    private val fieldKeys: List<String>,
    canSignIn: Boolean,
    canUseCode: Boolean
) {
    private val rows = buildList {
        if (backends.isNotEmpty()) add(backends)
        if (profiles.isNotEmpty()) add(profiles)
        addAll(fieldKeys.map(::listOf))
        if (canSignIn) add(listOf(SignIn))
        if (canUseCode) add(listOf(SignInWithCode))
    }
    val targets = rows.flatten()

    fun neighbor(key: String, direction: Dpad): String? {
        val row = rows.indexOfFirst { key in it }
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
    fun modifier(
        runtime: FocusRuntime?,
        scope: ScopeId?,
        key: String,
        formVisible: Boolean,
        imeVisible: Boolean = false,
        onFocused: (String) -> Unit
    ): Modifier {
        if (!formVisible) return Modifier.focusProperties { canFocus = false }
        if (runtime == null || scope == null || key !in targets) return Modifier
        return Modifier.onFocusChanged { if (it.isFocused) onFocused(key) }
            .coordinatedFocusTarget(runtime, id(scope, key), ownsMovement = true, textEditor = key in fieldKeys) { direction ->
                when {
                    key in fieldKeys && imeVisible -> Edge.DelegateToSystem
                    direction == Dpad.Ok || direction == Dpad.Back -> Edge.DelegateToSystem
                    else -> neighbor(key, direction)?.let { Edge.Move(id(scope, it)) } ?: Edge.Stay
                }
            }
    }

    companion object {
        fun id(scope: ScopeId, key: String) = FocusId(scope, LoginRegion, TargetKey(key))
    }
}
