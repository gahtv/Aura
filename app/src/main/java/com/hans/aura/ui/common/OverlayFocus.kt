package com.hans.aura.ui.common

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

internal val LocalOverlayReturnGroups = staticCompositionLocalOf<List<FocusRequester>> { emptyList() }

internal fun FocusRequester.tryRequestFocus(): Boolean =
    try {
        requestFocus()
    } catch (e: IllegalStateException) {
        // A detached or not-yet-composed requester cannot take focus.
        android.util.Log.d("AURA_NAV", "tryRequestFocus failed: ${e.message}", e)
        false
    }

@Composable
internal fun OverlayFocusScope(
    instance: Any,
    invoker: FocusRequester? = null,
    origin: FocusId? = null,
    restoreAfterFrame: Boolean = false,
    authoredReturn: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val runtime = LocalFocusRuntime.current
    if (runtime == null) {
        content()
        return
    }
    val groups = LocalOverlayReturnGroups.current
    val id = remember(runtime, instance) { ScopeId(runtime.nextId()) }
    val latestInvoker = rememberUpdatedState(invoker)
    DisposableEffect(runtime, id) {
        val savedGroup = groups.firstOrNull { it.saveFocusedChild() }
        val initialInvoker = latestInvoker.value
        val dispose = runtime.registerModal(
            id,
            explicitOrigin = origin,
            authoredReturn = authoredReturn,
            restoreAfterFrame = restoreAfterFrame,
            compatibilityReturn = {
                initialInvoker?.tryRequestFocus() == true || savedGroup?.restoreFocusedChild() == true
            },
            contentFallback = { groups.any { it.tryRequestFocus() } }
        )
        onDispose(dispose)
    }
    CompositionLocalProvider(LocalFocusScope provides id, content = content)
}

@Composable
internal fun rememberOverlayFocus(region: String): OverlayFocus {
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    return remember(runtime, scope, region) { OverlayFocus(runtime, scope, RegionId(region)) }
}

internal class OverlayFocus(
    private val runtime: FocusRuntime?,
    private val scope: ScopeId?,
    private val region: RegionId
) {
    private val requesters = mutableMapOf<String, FocusRequester>()
    private fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    private fun id(scope: ScopeId, key: String) = FocusId(scope, region, TargetKey(key))

    fun move(key: String) {
        if (runtime != null && scope != null) runtime.enter(id(scope, key))
        else requester(key).tryRequestFocus()
    }

    @Composable
    fun Entry(key: String?, token: Any? = Unit) {
        LaunchedEffect(this, key, token) {
            if (key != null) {
                if (runtime == null || scope == null) withFrameNanos { }
                move(key)
            }
        }
    }

    @Composable
    fun target(
        key: String,
        enabled: Boolean = true,
        up: String? = null,
        down: String? = null,
        left: String? = null,
        right: String? = null,
        delegate: Set<Dpad> = emptySet()
    ): Modifier {
        if (!enabled) return Modifier
        if (runtime != null && scope != null) {
            return Modifier.focusTraceItem(region.value, key)
                .coordinatedFocusTarget(runtime, id(scope, key), ownsMovement = true) { direction ->
                if (direction in delegate) Edge.DelegateToSystem else {
                    val next = when (direction) {
                        Dpad.Up -> up
                        Dpad.Down -> down
                        Dpad.Left -> left
                        Dpad.Right -> right
                        Dpad.Back, Dpad.Ok -> null
                    }
                    next?.let { Edge.Move(id(scope, it)) } ?: Edge.Stay
                }
            }
        }
        return Modifier.focusTraceItem(region.value, key).focusRequester(requester(key)).focusProperties {
            this.up = if (Dpad.Up in delegate) FocusRequester.Default else up?.let(::requester) ?: FocusRequester.Cancel
            this.down = if (Dpad.Down in delegate) FocusRequester.Default else down?.let(::requester) ?: FocusRequester.Cancel
            this.left = if (Dpad.Left in delegate) FocusRequester.Default else left?.let(::requester) ?: FocusRequester.Cancel
            this.right = if (Dpad.Right in delegate) FocusRequester.Default else right?.let(::requester) ?: FocusRequester.Cancel
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.overlayInputTrap(): Modifier {
    val pressed = remember { mutableSetOf<Pair<Key, Int>>() }
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    return onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionCenter && event.key != Key.Enter) return@onPreviewKeyEvent false
        val native = event.nativeKeyEvent
        val key = event.key to native.deviceId
        when (event.type) {
            KeyEventType.KeyDown -> if (native.repeatCount != 0) true else {
                pressed.add(key)
                false
            }
            KeyEventType.KeyUp -> !pressed.remove(key)
            else -> false
        }
    }.focusProperties {
        onExit = { if (runtime?.overlayOwnsFocus(scope) != false) cancelFocusChange() }
    }.focusGroup()
}
