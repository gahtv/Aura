package com.hans.aura.ui.common

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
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

internal val KeyEvent.navigationKeyCode: Int
    get() = if (keyCode == KeyEvent.KEYCODE_ESCAPE) KeyEvent.KEYCODE_BACK else keyCode

/**
 * Bridges Android input and Compose scope, placement and focus callbacks to [FocusCoordinator].
 * Runs bounded materialization and focus requests without treating request success as focus.
 */
internal class FocusRuntime(
    private val uptimeMillis: () -> Long = SystemClock::uptimeMillis,
    private val awaitHandoffFrame: suspend () -> Unit = { awaitFrame() }
) {
    private data class Target(
        val resolve: (Dpad) -> Edge,
        val ownsMovement: Boolean,
        val request: () -> Boolean,
        val runAction: ((String) -> Unit)?,
        val textEditor: Boolean
    )

    private data class ModalReturn(
        val owner: ScopeId?,
        val target: FocusId?,
        val authored: (() -> Unit)?,
        val compatibility: () -> Boolean,
        val contentFallback: () -> Boolean
    )

    private val model = FocusCoordinator()
    private val targets = mutableMapOf<FocusId, Target>()
    private val bounds = mutableMapOf<FocusId, Rect>()
    private val materializers = mutableMapOf<Pair<ScopeId, RegionId>, suspend (TargetKey) -> Unit>()
    private val recovery = mutableMapOf<ScopeId, () -> List<FocusId>>()
    private var destination: ScopeId? = null
    private var recoveryJob: Job? = null
    private var initialOwner: ScopeId? = null
    private val observed = mutableSetOf<FocusId>()
    private val destinationReturns = mutableMapOf<ScopeId, (FocusId?) -> List<FocusId>>()
    private val keyInterceptors = mutableMapOf<ScopeId, (KeyEvent) -> Boolean>()
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var handoff: Job? = null
    private var requesting: HandoffEffect.Request? = null
    private var explicitHandoffEpoch = 0L
    private val claimedKeys = mutableSetOf<Int>()
    private val modalEntries = mutableMapOf<ScopeId, FocusId>()
    private val modalReturns = mutableMapOf<ScopeId, ModalReturn>()
    private val modalOwners = mutableStateOf<List<ScopeId>>(emptyList())
    private val interceptedKeys = mutableSetOf<Int>()
    var openRail: ((FocusId) -> Unit)? = null
    private var ids = 0L
    var inputEpoch: Long = 0
        private set
    var isWindowActive by mutableStateOf(false)
        private set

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
        if (destination == id) destination = null
        if (initialOwner == id) initialOwner = null
        keyInterceptors.remove(id)
        bounds.keys.removeAll { it.scope == id }
        model.removeScope(id)
        scheduleRecovery()
    }

    fun activateDestination(id: ScopeId) {
        if (destination == id) return
        destination = id
        model.activateDestination(id)
        initialOwner = id
        scheduleRecovery()
    }

    fun setRecovery(id: ScopeId, candidates: () -> List<FocusId>) {
        if (recovery.put(id, candidates) == null && model.owner == id) initialOwner = id
        scheduleRecovery()
    }

    fun removeRecovery(id: ScopeId) {
        recovery.remove(id)
    }

    private fun scheduleRecovery() {
        if (recoveryJob?.isActive == true || recovery.isEmpty()) return
        recoveryJob = coroutineScope.launch {
            awaitFrame()
            val initial = initialOwner
            val owner = model.owner
            val candidates = recovery[owner]?.invoke().orEmpty()
            if (candidates.isEmpty()) return@launch
            val actual = actualTarget()
            val enter = initial != null && initial == owner
            if (handoff?.isActive == true || !enter && actual in candidates) return@launch
            if (enter && actual == candidates.first()) {
                initialOwner = null
                return@launch
            }
            if (startHandoff(candidates, FocusCause.Recovery)) initialOwner = null
        }
    }
    fun registerModal(
        id: ScopeId,
        explicitOrigin: FocusId?,
        authoredReturn: (() -> Unit)?,
        restoreAfterFrame: Boolean,
        compatibilityReturn: () -> Boolean,
        contentFallback: () -> Boolean
    ): () -> Unit {
        val previous = model.owner
        val actual = (explicitOrigin ?: actualTarget())?.takeIf { it.scope == previous }
        modalReturns[id] = ModalReturn(previous, actual, authoredReturn, compatibilityReturn, contentFallback)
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
            val epoch = explicitHandoffEpoch
            if (restoreAfterFrame) coroutineScope.launch {
                awaitFrame()
                if (model.owner == current && explicitHandoffEpoch == epoch) restoreModalReturn(current, restore)
            } else {
                restoreModalReturn(current, restore)
            }
        }
    }

    private fun restoreModalReturn(current: ScopeId?, restore: ModalReturn) {
        val sameOwner = current == restore.owner
        if (sameOwner && restore.authored != null) {
            restore.authored.invoke()
            return
        }
        if (!sameOwner && actualTarget()?.scope == current) return
        val fallback: () -> Unit = {
            if (model.owner == current && !(sameOwner && restore.compatibility())) {
                val authored = destinationReturns[current]?.invoke(null) ?: recovery[current]?.invoke().orEmpty()
                val candidates = (authored + model.recoveryCandidates() + listOfNotNull(modalEntries[current]) +
                    targets.keys.filter { it.scope == current }).filter(::canRestore).distinct()
                if (!startHandoff(candidates, FocusCause.ModalRestore) { restore.contentFallback() }) {
                    restore.contentFallback()
                }
            }
        }
        val origin = restore.target.takeIf { sameOwner }
        val candidates = origin?.let(::restoreCandidates).orEmpty().filter(::canRestore)
        if (!startHandoff(candidates, FocusCause.ModalRestore, fallback)
        ) fallback()
    }

    fun hasOtherOverlay(scope: ScopeId?): Boolean = modalOwners.value.any { it != scope }

    fun overlayOwnsFocus(scope: ScopeId?): Boolean = modalOwners.value.lastOrNull() == scope

    private fun canRestore(id: FocusId): Boolean =
        id in targets || (id.scope to id.region) in materializers

    fun enter(target: FocusId) {
        if (model.isModal(target.scope)) modalEntries[target.scope] = target
        if (model.owner != target.scope && !(target.scope == destination && !model.isModal(model.owner))) return
        startHandoff(listOf(target), FocusCause.Enter)
    }

    fun enter(candidates: List<FocusId>) {
        startHandoff(candidates, FocusCause.Enter)
    }

    fun enterDestinationIfUnfocused(target: FocusId) {
        val focusedScope = actualTarget()?.scope
        if (model.owner == target.scope && destination == target.scope &&
            focusedScope != target.scope && !model.isRail(focusedScope)
        ) enter(target)
    }

    fun registerDestinationReturn(id: ScopeId, candidates: (FocusId?) -> List<FocusId>) {
        destinationReturns[id] = candidates
    }

    fun removeDestinationReturn(id: ScopeId) {
        destinationReturns.remove(id)
    }

    fun hasAuthoredDestinationReturn(): Boolean = destination in destinationReturns

    fun restoreFromModal(origin: FocusId, vararg fallback: FocusId) {
        val candidates = restoreCandidates(origin) + fallback
        if (actualTarget() == null || actualTarget() != candidates.firstOrNull()) {
            startHandoff(candidates, FocusCause.ModalRestore)
        }
    }

    fun interceptKeys(scope: ScopeId, intercept: ((KeyEvent) -> Boolean)?) {
        if (intercept == null) keyInterceptors.remove(scope) else keyInterceptors[scope] = intercept
    }

    fun actualTarget(): FocusId? = model.observation(ActivityWindow)

    fun owns(scope: ScopeId): Boolean = model.owner == scope

    fun canEnterRail(): Boolean = model.canEnterRail()

    fun railFocused(id: ScopeId, focused: Boolean) {
        if (focused) {
            if (!model.canEnterRail() || model.owner == id) return
            model.activateRail(id, FocusDecision(model.owner, actualTarget(), Edge.OpenRail))
            refreshObservation()
        } else model.releaseRail(id)
    }

    private fun restoreCandidates(origin: FocusId): List<FocusId> {
        destinationReturns[origin.scope]?.let { return it(origin) }
        val authored = recovery[origin.scope]?.invoke()
        return if (authored != null) {
            listOf(origin).filter { it in authored } + authored
        } else model.restoreCandidates(origin)
    }

    fun returnFromRail(origin: FocusId?, fallback: () -> Unit): Boolean {
        val owner = model.owner
        val candidates = destinationReturns[destination]?.invoke(origin?.takeIf { it.scope == destination }) ?: when {
            origin != null && origin.scope == owner -> restoreCandidates(origin)
            else -> recovery[owner]?.invoke().orEmpty()
        }
        return startHandoff(candidates, FocusCause.RailReturn, fallback).also { started ->
            if (started && initialOwner == owner) initialOwner = null
        }
    }

    fun registerTarget(
        id: FocusId,
        ownsMovement: Boolean,
        request: () -> Boolean,
        runAction: ((String) -> Unit)? = null,
        textEditor: Boolean = false,
        resolve: (Dpad) -> Edge
    ) {
        model.registerTarget(id, eligible = false)
        targets[id] = Target(resolve, ownsMovement, request, runAction, textEditor)
    }

    fun unregisterTarget(id: FocusId) {
        val hadFocus = actualTarget() == id
        observed.remove(id)
        targets.remove(id)
        bounds.remove(id)
        model.removeTarget(id)
        if (hadFocus) scheduleRecovery()
    }

    fun placed(id: FocusId, eligible: Boolean, rect: Rect? = null) {
        if (eligible && rect != null && !rect.isEmpty) bounds[id] = rect else bounds.remove(id)
        model.setEligible(id, eligible)
        if (eligible && id in observed) {
            model.observe(id, true, uptimeMillis(), requesting?.takeIf { it.target == id }?.generation)
        }
    }

    fun nearestHorizontally(from: FocusId, candidates: List<FocusId>): FocusId? {
        val origin = bounds[from]?.takeIf { !it.isEmpty } ?: return null
        return nearestHorizontalTarget(origin, candidates.mapNotNull { id ->
            bounds[id]?.takeIf { !it.isEmpty }?.let { id to it }
        })
    }

    fun focused(id: FocusId, focused: Boolean) {
        if (focused) observed.add(id) else observed.remove(id)
        val generation = requesting?.takeIf { it.target == id }?.generation
        model.observe(id, focused, uptimeMillis(), generation)
        if (!focused && model.owner == id.scope) scheduleRecovery()
    }

    fun windowActive(active: Boolean) {
        isWindowActive = active
        model.windowActive(ActivityWindow, active)
        if (active) {
            refreshObservation()
            scheduleRecovery()
            val owner = model.owner
            if (model.isModal(owner) && actualTarget()?.scope != owner) {
                modalEntries[owner]?.let(::enter)
            }
        }
        else {
            cancelHandoff()
            claimedKeys.clear()
            interceptedKeys.clear()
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
        for (target in observed) model.observe(target, true, uptimeMillis())
    }

    fun dispatch(event: KeyEvent, legacy: () -> Boolean): Boolean {
        if (event.action == KeyEvent.ACTION_UP &&
            (interceptedKeys.remove(event.keyCode) || claimedKeys.remove(event.keyCode))
        ) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in interceptedKeys) return true
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            keyInterceptors[model.owner]?.invoke(event) == true
        ) {
            interceptedKeys.add(event.keyCode)
            return true
        }
        val decision = decide(event)
        val handled = decision != null && route(event, decision)
        if (handled) return true
        return legacy().also { if (BuildConfig.DEBUG) compareLegacy(decision) }
    }

    private fun decide(event: KeyEvent): FocusDecision? {
        if (event.action != KeyEvent.ACTION_DOWN) return null
        val key = when (event.navigationKeyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> Dpad.Up
            KeyEvent.KEYCODE_DPAD_DOWN -> Dpad.Down
            KeyEvent.KEYCODE_DPAD_LEFT -> Dpad.Left
            KeyEvent.KEYCODE_DPAD_RIGHT -> Dpad.Right
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Dpad.Ok
            KeyEvent.KEYCODE_BACK -> Dpad.Back
            else -> return null
        }
        inputEpoch++
        val owner = model.owner
        if (model.isModal(owner) && actualTarget()?.scope != owner) {
            return FocusDecision(owner, null, Edge.Stay)
        }
        cancelHandoff()
        val proposed = model.decide(FocusInput(ActivityWindow, key, repeat = event.repeatCount))
        val decision = if ((key == Dpad.Left || key == Dpad.Right) &&
            targets[proposed.source]?.textEditor == true &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            (event.device?.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC ||
                event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD)
        ) proposed.copy(edge = Edge.DelegateToSystem) else proposed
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
        if (event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) return false
        if (decision.source == null && decision.edge == Edge.Unmapped && decision.owner in recovery &&
            recovery[decision.owner]?.invoke()?.isNotEmpty() == true
        ) {
            scheduleRecovery()
            claimedKeys.add(event.keyCode)
            return true
        }
        if (targets[decision.source]?.ownsMovement != true) return false
        when (decision.edge) {
            Edge.Stay -> Unit
            Edge.OpenRail -> decision.source?.let { openRail?.invoke(it) }
            is Edge.Move, is Edge.EnterRegion -> {
                if (!startHandoff(model.candidates(decision), FocusCause.UserMove)) return false
            }
            is Edge.Run -> {
                val action = targets[decision.source]?.runAction ?: return false
                if (event.repeatCount == 0) action(decision.edge.action)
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
        val start = model.begin(candidates, cause, uptimeMillis()) ?: return false
        if (cause != FocusCause.Recovery) explicitHandoffEpoch++
        handoff = coroutineScope.launch { execute(start, cause, onExhausted) }
        return true
    }

    private suspend fun execute(start: HandoffEffect, cause: FocusCause, onExhausted: () -> Unit) {
        val generation = when (start) {
            is HandoffEffect.Request -> start.generation
            is HandoffEffect.Reveal -> start.generation
            else -> return
        }
        var effect: HandoffEffect? = start
        var revealing: Job? = null
        var candidate: FocusId? = null
        var requestAt = 0L
        var resultAt = 0L
        var requestReturned = false
        var focusedAtResult = false
        try {
            while (model.isPending(generation) || effect != null) {
                when (val step = effect) {
                    is HandoffEffect.Request -> {
                        candidate = step.target
                        revealing?.cancel()
                        requesting = step
                        requestAt = uptimeMillis()
                        val requested = try {
                            if (actualTarget() == step.target) {
                                model.observe(step.target, true, uptimeMillis(), generation)
                                true
                            } else targets[step.target]?.request?.invoke() ?: false
                        } catch (e: IllegalStateException) {
                            // Requesting focus mid-composition is a known race; treat as "not focused".
                            android.util.Log.d("AURA_NAV", "focus handoff request failed: ${e.message}", e)
                            false
                        }
                        requestReturned = requested
                        focusedAtResult = step.target in observed && actualTarget() == step.target
                        resultAt = uptimeMillis()
                        if (requested && focusedAtResult) {
                            model.observe(step.target, true, resultAt, step.generation)
                        }
                        effect = model.requestResult(generation, step.target, requested, resultAt)
                        if (effect != null) continue
                    }
                    is HandoffEffect.Reveal -> {
                        candidate = step.target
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
                        if (BuildConfig.DEBUG) {
                            val stage = if (requesting == null) "phase=reveal" else
                                "phase=request returned=$requestReturned focused_at_result=$focusedAtResult " +
                                    "request_ms=${resultAt - requestAt} elapsed_ms=${uptimeMillis() - requestAt}"
                            FocusTrace.shadow(
                                "handoff result=exhausted cause=$cause target=${label(candidate)} " +
                                    "$stage actual=${label(actualTarget())}"
                            )
                        }
                        onExhausted()
                        return
                    }
                    null -> Unit
                }
                awaitHandoffFrame()
                effect = model.advance(generation, uptimeMillis())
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
    runAction: ((String) -> Unit)? = null,
    textEditor: Boolean = false,
    resolve: (Dpad) -> Edge
): Modifier {
    val latest = rememberUpdatedState(resolve)
    val latestAction = rememberUpdatedState(runAction)
    val requester = remember(runtime, id) { FocusRequester() }
    val registration = remember(runtime, id, ownsMovement, textEditor) { TargetRegistration() }
    DisposableEffect(runtime, id, ownsMovement, textEditor) {
        runtime.registerTarget(id, ownsMovement, request = {
            requester.requestFocus()
        }, runAction = if (runAction != null) ({ latestAction.value?.invoke(it) }) else null, textEditor = textEditor) {
            latest.value(it)
        }
        registration.registered = true
        runtime.placed(id, registration.placed, registration.bounds)
        runtime.focused(id, registration.focused)
        onDispose {
            registration.registered = false
            runtime.unregisterTarget(id)
        }
    }
    return focusRequester(requester).onGloballyPositioned {
        val placed = it.isAttached && it.size.width > 0 && it.size.height > 0
        registration.placed = placed
        registration.bounds = if (placed) it.boundsInRoot() else null
        if (registration.registered) runtime.placed(id, placed, registration.bounds)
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

@Composable
internal fun FocusRecovery(runtime: FocusRuntime, scope: ScopeId, candidates: List<FocusId>) {
    val latest = rememberUpdatedState(candidates)
    DisposableEffect(runtime, scope) {
        runtime.setRecovery(scope) { latest.value }
        onDispose { runtime.removeRecovery(scope) }
    }
    LaunchedEffect(runtime, scope, candidates) {
        runtime.setRecovery(scope) { latest.value }
    }
}

private class TargetRegistration(
    var registered: Boolean = false,
    var placed: Boolean = false,
    var focused: Boolean = false,
    var bounds: Rect? = null
)

internal fun nearestHorizontalTarget(
    origin: Rect,
    candidates: List<Pair<FocusId, Rect>>
): FocusId? {
    if (origin.isEmpty || candidates.isEmpty()) return null
    val originX = origin.center.x
    return candidates
        .filterNot { (_, rect) -> rect.isEmpty }
        .minWithOrNull(
            compareBy<Pair<FocusId, Rect>>(
                { (_, rect) ->
                    when {
                        originX < rect.left -> rect.left - originX
                        originX > rect.right -> originX - rect.right
                        else -> 0f
                    }
                },
                { (_, rect) -> kotlin.math.abs(rect.center.x - originX) }
            )
        )
        ?.first
}
