package com.hans.aura.ui.common

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import com.hans.aura.BuildConfig

internal val LocalFocusShadow = staticCompositionLocalOf<FocusShadow?> { null }
internal val LocalShadowScope = staticCompositionLocalOf<ScopeId?> { null }

internal class FocusShadow {
    private val model = FocusCoordinator()
    private val rules = mutableMapOf<FocusId, (Dpad) -> Edge>()
    private val observed = mutableSetOf<FocusId>()
    private var ids = 0L

    fun nextId(): Long = ++ids

    fun registerScope(id: ScopeId, kind: ScopeKind) {
        model.registerScope(id, ActivityWindow, object : FocusContract {
            override val kind = kind
            override fun resolve(from: FocusId, key: Dpad, state: ContentState): Edge =
                rules[from]?.invoke(key) ?: Edge.Unmapped
        }, ContentState.Ready)
        refreshObservation()
    }

    fun unregisterScope(id: ScopeId) = model.removeScope(id)

    fun activateDestination(id: ScopeId) = model.activateDestination(id)

    fun registerTarget(id: FocusId, resolve: (Dpad) -> Edge) {
        model.registerTarget(id, eligible = false)
        rules[id] = resolve
    }

    fun unregisterTarget(id: FocusId) {
        observed.remove(id)
        rules.remove(id)
        model.removeTarget(id)
    }

    fun placed(id: FocusId, eligible: Boolean) {
        model.setEligible(id, eligible)
        if (eligible && id in observed) model.observe(id, true, SystemClock.uptimeMillis())
    }

    fun focused(id: FocusId, focused: Boolean) {
        if (focused) observed.add(id) else observed.remove(id)
        model.observe(id, focused, SystemClock.uptimeMillis())
    }

    fun windowActive(active: Boolean) {
        model.windowActive(ActivityWindow, active)
        if (active) refreshObservation()
    }

    private fun refreshObservation() {
        for (target in observed) model.observe(target, true, SystemClock.uptimeMillis())
    }

    fun beforeKey(event: KeyEvent): FocusDecision? {
        if (event.action != KeyEvent.ACTION_DOWN) return null
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> Dpad.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> Dpad.Down
            KeyEvent.KEYCODE_DPAD_LEFT -> Dpad.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> Dpad.Right
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Dpad.Ok
            KeyEvent.KEYCODE_BACK -> Dpad.Back
            else -> return null
        }
        val decision = model.decide(FocusInput(ActivityWindow, key, repeat = event.repeatCount))
        FocusTrace.shadow("decision keyName=$key owner=${decision.owner?.value ?: "none"} " +
            "source=${label(decision.source)} proposed=${label(decision.edge)}")
        return decision
    }

    fun afterKey(decision: FocusDecision?) {
        val expected = when (val edge = decision?.edge) {
            Edge.Stay -> decision.source
            is Edge.Move -> edge.to
            else -> null
        } ?: return
        val actual = model.observation(ActivityWindow)
        val comparison = when (actual) {
            null -> "unobserved"
            expected -> "match"
            else -> "different"
        }
        FocusTrace.shadow("comparison phase=dispatch_end expected=${label(expected)} " +
            "observed=${label(actual)} result=$comparison")
    }

    private fun label(target: FocusId?): String =
        target?.let { "${it.scope.value}/${it.region.value}#${FocusTrace.alias("shadow", it.key.value)}" }
            ?: "unknown"

    private fun label(edge: Edge): String = when (edge) {
        is Edge.Move -> "Move:${label(edge.to)}"
        Edge.Stay -> "Stay"
        Edge.DelegateToSystem -> "DelegateToSystem"
        Edge.OpenRail -> "OpenRail"
        Edge.Unmapped -> "Unmapped"
        is Edge.EnterRegion -> "EnterRegion"
        is Edge.Run -> "Run"
    }

    private companion object {
        const val ActivityWindow = "activity"
    }
}

@Composable
internal fun ShadowFocusScope(
    instance: Any,
    kind: ScopeKind,
    active: Boolean = true,
    content: @Composable () -> Unit
) {
    val shadow = if (BuildConfig.DEBUG) LocalFocusShadow.current else null
    if (shadow == null) {
        content()
        return
    }
    val id = remember(shadow, instance, kind) { ScopeId(shadow.nextId()) }
    DisposableEffect(shadow, id) {
        shadow.registerScope(id, kind)
        onDispose { shadow.unregisterScope(id) }
    }
    SideEffect {
        if (kind == ScopeKind.Destination && active) shadow.activateDestination(id)
    }
    CompositionLocalProvider(LocalShadowScope provides id, content = content)
}

@Composable
internal fun Modifier.observeShadowFocus(
    shadow: FocusShadow,
    id: FocusId,
    resolve: (Dpad) -> Edge
): Modifier {
    val latest = rememberUpdatedState(resolve)
    val registration = remember(shadow, id) { ShadowTargetRegistration() }
    DisposableEffect(shadow, id) {
        shadow.registerTarget(id) { latest.value(it) }
        registration.registered = true
        shadow.placed(id, registration.placed)
        shadow.focused(id, registration.focused)
        onDispose {
            registration.registered = false
            shadow.unregisterTarget(id)
        }
    }
    return onGloballyPositioned {
        registration.placed = it.isAttached && it.size.width > 0 && it.size.height > 0
        if (registration.registered) shadow.placed(id, registration.placed)
    }.onFocusChanged {
        registration.focused = it.isFocused
        if (registration.registered) shadow.focused(id, it.isFocused)
    }
}

private class ShadowTargetRegistration(
    var registered: Boolean = false,
    var placed: Boolean = false,
    var focused: Boolean = false
)
