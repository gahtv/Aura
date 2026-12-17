package com.hans.aura.ui.common

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import com.hans.aura.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal val LocalFocusRuntime = staticCompositionLocalOf<FocusRuntime?> { null }
internal val LocalFocusScope = staticCompositionLocalOf<ScopeId?> { null }

internal class FocusRuntime {
    private data class Target(
        val resolve: (Dpad) -> Edge,
        val ownsMovement: Boolean,
        val request: () -> Boolean
    )

    private data class ModalReturn(
        val owner: ScopeId?,
        val target: FocusId?,
        val compatibility: () -> Boolean,
        val contentFallback: () -> Boolean
    )

    private val model = FocusCoordinator()
    private val targets = mutableMapOf<FocusId, Target>()
    private val materializers = mutableMapOf<Pair<ScopeId, RegionId>, suspend (TargetKey) -> Unit>()
    private val observed = mutableSetOf<FocusId>()
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handoff: Job? = null
    private var requesting: HandoffEffect.Request? = null
    private val claimedKeys = mutableSetOf<Int>()
    private val modalEntries = mutableMapOf<ScopeId, FocusId>()
    private val modalReturns = mutableMapOf<ScopeId, ModalReturn>()
    private val modalOwners = mutableStateOf<List<ScopeId>>(emptyList())
    var openRail: ((FocusId) -> Unit)? = null
    private var ids = 0L

    fun nextId(): Long = ++ids

    fun registerScope(id: ScopeId, kind: ScopeKind) {
        model.registerScope(id, ActivityWindow, object : FocusContract {
            override val kind = kind
            override fun resolve(from: FocusId, key: Dpad, state: ContentState): Edge =
                targets[from]?.resolve?.invoke(key) ?: Edge.Unmapped
        }, ContentState.Ready)
        refreshObservation()
    }

    fun unregisterScope(id: ScopeId) {
        if (model.owner == id) cancelHandoff()
        model.removeScope(id)
    }

    fun registerModal(
        id: ScopeId,
        explicitOrigin: FocusId?,
        restoreAfterFrame: Boolean,
        compatibilityReturn: () -> Boolean,
        contentFallback: () -> Boolean
    ): () -> Unit {
        val previous = model.owner
        val actual = (explicitOrigin ?: actualTarget())?.takeIf { it.scope == previous }
        modalReturns[id] = ModalReturn(previous, actual, compatibilityReturn, contentFallback)
        cancelHandoff()
        registerScope(id, ScopeKind.Modal)
        modalOwners.value = modalOwners.value + id
        return dispose@{
            val restore = modalReturns.remove(id) ?: return@dispose
            val wasTop = model.owner == id
            modalEntries.remove(id)
            unregisterScope(id)
            modalOwners.value = modalOwners.value - id
            if (!wasTop) {
                modalReturns.replaceAll { _, next -> if (next.owner == id) restore else next }
                return@dispose
            }
            val current = model.owner
            if (restoreAfterFrame) coroutineScope.launch {
                awaitFrame()
                if (model.owner == current) restoreModalReturn(current, restore)
            } else {
                restoreModalReturn(current, restore)
            }
        }
    }

    private fun restoreModalReturn(current: ScopeId?, restore: ModalReturn) {
        val sameOwner = current == restore.owner
        if (!sameOwner && actualTarget()?.scope == current) return
        val fallback: () -> Unit = {
            if (model.owner == current && !(sameOwner && restore.compatibility())) {
                val candidates = (model.recoveryCandidates() + listOfNotNull(modalEntries[current]) +
                    targets.keys.filter { it.scope == current }).filter(::canRestore).distinct()
                if (!startHandoff(candidates, FocusCause.ModalRestore) { restore.contentFallback() }) {
                    restore.contentFallback()
                }
            }
        }
        val origin = restore.target.takeIf { sameOwner }
        if (origin == null || !canRestore(origin) ||
            !startHandoff(model.restoreCandidates(origin), FocusCause.ModalRestore, fallback)
        ) fallback()
    }

    fun hasOtherOverlay(scope: ScopeId?): Boolean = modalOwners.value.any { it != scope }

    fun overlayOwnsFocus(scope: ScopeId?): Boolean = modalOwners.value.lastOrNull() == scope

    private fun canRestore(id: FocusId): Boolean =
        id in targets || (id.scope to id.region) in materializers

    fun activateDestination(id: ScopeId) = model.activateDestination(id)

    fun enter(target: FocusId) {
        if (model.isModal(target.scope)) modalEntries[target.scope] = target
        if (model.owner != target.scope) return
        startHandoff(listOf(target), FocusCause.Enter)
    }

    fun restoreFromModal(origin: FocusId) {
        startHandoff(model.restoreCandidates(origin), FocusCause.ModalRestore)
    }

    fun actualTarget(): FocusId? = model.observation(ActivityWindow)

    fun canEnterRail(): Boolean = model.canEnterRail()

    fun railFocused(id: ScopeId, focused: Boolean) {
        if (focused) {
            if (!model.canEnterRail() || model.owner == id) return
            model.activateRail(id, FocusDecision(model.owner, actualTarget(), Edge.OpenRail))
            refreshObservation()
        } else model.releaseRail(id)
    }

    fun returnFromRail(origin: FocusId, fallback: () -> Unit): Boolean =
        startHandoff(model.restoreCandidates(origin), FocusCause.RailReturn, fallback)

    fun registerTarget(
        id: FocusId,
        ownsMovement: Boolean,
        request: () -> Boolean,
        resolve: (Dpad) -> Edge
    ) {
        model.registerTarget(id, eligible = false)
        targets[id] = Target(resolve, ownsMovement, request)
    }

    fun unregisterTarget(id: FocusId) {
        observed.remove(id)
        targets.remove(id)
        model.removeTarget(id)
    }

    fun placed(id: FocusId, eligible: Boolean) {
        model.setEligible(id, eligible)
        if (eligible && id in observed) model.observe(id, true, SystemClock.uptimeMillis())
    }

    fun focused(id: FocusId, focused: Boolean) {
        if (focused) observed.add(id) else observed.remove(id)
        val generation = requesting?.takeIf { it.target == id }?.generation
        model.observe(id, focused, SystemClock.uptimeMillis(), generation)
    }

    fun windowActive(active: Boolean) {
        model.windowActive(ActivityWindow, active)
        if (active) {
            refreshObservation()
            val owner = model.owner
            if (model.isModal(owner) && actualTarget()?.scope != owner) {
                modalEntries[owner]?.let(::enter)
            }
        }
        else {
            cancelHandoff()
            claimedKeys.clear()
        }
    }

    fun close() = coroutineScope.cancel()

    fun registerMaterializer(scope: ScopeId, region: RegionId, reveal: suspend (TargetKey) -> Unit) {
        check(materializers.putIfAbsent(scope to region, reveal) == null)
    }

    fun removeMaterializer(scope: ScopeId, region: RegionId) {
        materializers.remove(scope to region)
    }

    private fun refreshObservation() {
        for (target in observed) model.observe(target, true, SystemClock.uptimeMillis())
    }

    fun dispatch(event: KeyEvent, legacy: () -> Boolean): Boolean {
        if (event.action == KeyEvent.ACTION_UP && claimedKeys.remove(event.keyCode)) return true
        val decision = decide(event)
        val handled = decision != null && route(event, decision)
        if (handled) return true
        return legacy().also { if (BuildConfig.DEBUG) compareLegacy(decision) }
    }

    private fun decide(event: KeyEvent): FocusDecision? {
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
        val owner = model.owner
        if (model.isModal(owner) && actualTarget()?.scope != owner) {
            return FocusDecision(owner, null, Edge.Stay)
        }
        cancelHandoff()
        val decision = model.decide(FocusInput(ActivityWindow, key, repeat = event.repeatCount))
        if (BuildConfig.DEBUG) {
            FocusTrace.shadow("decision keyName=$key owner=${decision.owner?.value ?: "none"} " +
                "source=${label(decision.source)} proposed=${label(decision.edge)}")
        }
        return decision
    }

    private fun route(event: KeyEvent, decision: FocusDecision): Boolean {
        if (model.isModal(decision.owner) && decision.source == null &&
            (event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            claimedKeys.add(event.keyCode)
            return true
        }
        if (targets[decision.source]?.ownsMovement != true ||
            event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        ) return false
        when (decision.edge) {
            Edge.Stay -> Unit
            Edge.OpenRail -> decision.source?.let { openRail?.invoke(it) }
            is Edge.Move, is Edge.EnterRegion -> {
                if (!startHandoff(model.candidates(decision), FocusCause.UserMove)) return false
            }
            else -> return false
        }
        claimedKeys.add(event.keyCode)
        if (BuildConfig.DEBUG) FocusTrace.shadow("routing edge=${label(decision.edge)}")
        return true
    }

    private fun startHandoff(
        candidates: List<FocusId>,
        cause: FocusCause,
        onExhausted: () -> Unit = {}
    ): Boolean {
        if (candidates.isEmpty()) return false
        cancelHandoff()
        val start = model.begin(candidates, cause, SystemClock.uptimeMillis()) ?: return false
        handoff = coroutineScope.launch { execute(start, onExhausted) }
        return true
    }

    private suspend fun execute(start: HandoffEffect, onExhausted: () -> Unit) {
        val generation = when (start) {
            is HandoffEffect.Request -> start.generation
            is HandoffEffect.Reveal -> start.generation
            else -> return
        }
        var effect: HandoffEffect? = start
        var revealing: Job? = null
        try {
            while (model.isPending(generation) || effect != null) {
                when (val step = effect) {
                    is HandoffEffect.Request -> {
                        revealing?.cancel()
                        requesting = step
                        val requested = try {
                            targets[step.target]?.request?.invoke() ?: false
                        } catch (_: IllegalStateException) {
                            false
                        }
                        val now = SystemClock.uptimeMillis()
                        if (requested && actualTarget() == step.target) {
                            model.observe(step.target, true, now, generation)
                        }
                        effect = model.requestResult(generation, step.target, requested, now)
                        if (effect != null) continue
                    }
                    is HandoffEffect.Reveal -> {
                        requesting = null
                        revealing?.cancel()
                        val reveal = materializers[step.target.scope to step.target.region]
                        revealing = reveal?.let { coroutineScope.launch { it(step.target.key) } }
                    }
                    is HandoffEffect.Accepted -> {
                        if (BuildConfig.DEBUG) FocusTrace.shadow("handoff result=accepted target=${label(step.target)}")
                        return
                    }
                    is HandoffEffect.Exhausted -> {
                        if (BuildConfig.DEBUG) FocusTrace.shadow("handoff result=exhausted")
                        onExhausted()
                        return
                    }
                    null -> Unit
                }
                awaitFrame()
                effect = model.advance(generation, SystemClock.uptimeMillis())
            }
        } finally {
            revealing?.cancel()
            if (requesting?.generation == generation) requesting = null
        }
    }

    private fun cancelHandoff() {
        handoff?.cancel()
        handoff = null
        requesting = null
    }

    private fun compareLegacy(decision: FocusDecision?) {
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
internal fun CoordinatedFocusScope(
    instance: Any,
    kind: ScopeKind,
    active: Boolean = true,
    content: @Composable () -> Unit
) {
    val runtime = LocalFocusRuntime.current
    if (runtime == null) {
        content()
        return
    }
    val id = remember(runtime, instance, kind) { ScopeId(runtime.nextId()) }
    DisposableEffect(runtime, id) {
        runtime.registerScope(id, kind)
        onDispose { runtime.unregisterScope(id) }
    }
    SideEffect {
        if (kind == ScopeKind.Destination && active) runtime.activateDestination(id)
    }
    CompositionLocalProvider(LocalFocusScope provides id, content = content)
}

@Composable
internal fun Modifier.coordinatedFocusTarget(
    runtime: FocusRuntime,
    id: FocusId,
    ownsMovement: Boolean = false,
    resolve: (Dpad) -> Edge
): Modifier {
    val latest = rememberUpdatedState(resolve)
    val requester = remember(runtime, id) { FocusRequester() }
    val registration = remember(runtime, id, ownsMovement) { TargetRegistration() }
    DisposableEffect(runtime, id, ownsMovement) {
        runtime.registerTarget(id, ownsMovement, request = {
            requester.requestFocus()
        }) { latest.value(it) }
        registration.registered = true
        runtime.placed(id, registration.placed)
        runtime.focused(id, registration.focused)
        onDispose {
            registration.registered = false
            runtime.unregisterTarget(id)
        }
    }
    return focusRequester(requester).onGloballyPositioned {
        registration.placed = it.isAttached && it.size.width > 0 && it.size.height > 0
        if (registration.registered) runtime.placed(id, registration.placed)
    }.onFocusChanged {
        registration.focused = it.isFocused
        if (registration.registered) runtime.focused(id, it.isFocused)
    }
}

@Composable
internal fun FocusMaterializer(
    runtime: FocusRuntime,
    scope: ScopeId,
    region: RegionId,
    reveal: suspend (TargetKey) -> Unit
) {
    val latest = rememberUpdatedState(reveal)
    DisposableEffect(runtime, scope, region) {
        runtime.registerMaterializer(scope, region) { latest.value(it) }
        onDispose { runtime.removeMaterializer(scope, region) }
    }
}

private class TargetRegistration(
    var registered: Boolean = false,
    var placed: Boolean = false,
    var focused: Boolean = false
)
