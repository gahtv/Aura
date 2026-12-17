package com.hans.aura.ui.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalWindowInfo
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget

internal class PlayerFocus(
    val runtime: FocusRuntime?,
    val scope: ScopeId?,
    region: String
) {
    val region = RegionId(region)
    fun id(key: String) = scope?.let { FocusId(it, region, TargetKey(key)) }
    fun move(key: String?): Edge = key?.let(::id)?.let { Edge.Move(it) } ?: Edge.Stay

    fun enter(key: String) {
        id(key)?.let { runtime?.enter(it) }
    }

    fun restore(key: String, fallback: String) {
        val origin = id(key) ?: return
        runtime?.restoreFromModal(origin, checkNotNull(id(fallback)))
    }

    @Composable
    fun leaf(
        key: String,
        action: ((String) -> Unit)? = null,
        resolve: (Dpad) -> Edge
    ): Modifier {
        val target = id(key) ?: return Modifier
        return Modifier.coordinatedFocusTarget(
            runtime ?: return Modifier, target, ownsMovement = true, runAction = action, resolve = resolve
        )
    }
}

@Composable
internal fun playerFocus(region: String) =
    PlayerFocus(LocalFocusRuntime.current, LocalFocusScope.current, region)

@Composable
internal fun PlayerFocusWindow(
    kind: ScopeKind,
    platformDialog: Boolean = false,
    content: @Composable (Modifier) -> Unit
) {
    val runtime = remember { FocusRuntime() }
    val window = LocalWindowInfo.current
    val active = !platformDialog || window.isWindowFocused
    SideEffect { runtime.windowActive(active) }
    DisposableEffect(runtime) { onDispose { runtime.close() } }
    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
        CoordinatedFocusScope(Unit, kind) {
            content(Modifier.onPreviewKeyEvent { runtime.dispatch(it.nativeKeyEvent) { false } })
        }
    }
}

internal fun List<String>.neighbor(key: String, delta: Int): String? =
    indexOf(key).takeIf { it >= 0 }?.let { getOrNull(it + delta) }
