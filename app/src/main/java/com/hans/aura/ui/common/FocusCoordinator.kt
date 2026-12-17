package com.hans.aura.ui.common

@JvmInline internal value class ScopeId(val value: Long)
@JvmInline internal value class RegionId(val value: String)
@JvmInline internal value class TargetKey(val value: String)
internal data class FocusId(val scope: ScopeId, val region: RegionId, val key: TargetKey)
internal enum class Dpad { Up, Down, Left, Right, Ok, Back }
internal enum class KeyPhase { Down, Up }
internal enum class ScopeKind { Destination, Modal, Rail }
internal enum class ContentState { Loading, Ready, Empty, Error }
internal enum class FocusCause { Enter, UserMove, BackRestore, ModalRestore, Recovery, RailEnter, RailReturn }
internal enum class EntryMode { First, Current, Restore }

internal data class FocusInput(
    val window: String,
    val key: Dpad,
    val phase: KeyPhase = KeyPhase.Down,
    val repeat: Int = 0
)

internal sealed interface Edge {
    data object Stay : Edge
    data class Move(val to: FocusId) : Edge
    data class EnterRegion(val region: RegionId, val mode: EntryMode) : Edge
    data class Run(val action: String) : Edge
    data object OpenRail : Edge
    data object DelegateToSystem : Edge
    data object Unmapped : Edge
}

internal interface FocusContract {
    val kind: ScopeKind
    fun entry(state: ContentState, mode: EntryMode, region: RegionId? = null): List<FocusId> = emptyList()
    fun resolve(from: FocusId, key: Dpad, state: ContentState): Edge = Edge.Unmapped
    fun restore(origin: FocusId, state: ContentState): List<FocusId> =
        listOf(origin) + entry(state, EntryMode.Restore)
}

internal data class FocusDecision(val owner: ScopeId?, val source: FocusId?, val edge: Edge)

internal sealed interface HandoffEffect {
    data class Reveal(val generation: Long, val target: FocusId) : HandoffEffect
    data class Request(val generation: Long, val target: FocusId) : HandoffEffect
    data class Accepted(val generation: Long, val target: FocusId) : HandoffEffect
    data class Exhausted(val generation: Long) : HandoffEffect
}

/**
 * Routes input for the top modal, the explicitly active rail, or the active destination.
 * Recovery stays in content; a handoff is accepted only when its eligible target is observed focused.
 */
internal class FocusCoordinator(private val candidateTimeoutMs: Long = 250) {
    private data class Scope(val window: String, val contract: FocusContract, var state: ContentState)
    private data class Target(var eligible: Boolean)
    private enum class Phase { Revealing, Requesting, Observed }
    private data class Attempt(
        val generation: Long,
        val candidates: List<FocusId>,
        var index: Int = 0,
        var deadline: Long = 0,
        var phase: Phase = Phase.Revealing
    ) {
        val target: FocusId get() = candidates[index]
    }

    private val scopes = mutableMapOf<ScopeId, Scope>()
    private val modals = mutableListOf<ScopeId>()
    private val activeWindows = mutableSetOf<String>()
    private val targets = mutableMapOf<FocusId, Target>()
    private val focused = mutableMapOf<String, FocusId>()
    private val remembered = mutableMapOf<ScopeId, FocusId>()
    private var destination: ScopeId? = null
    private var rail: ScopeId? = null
    private var generation = 0L
    private var pending: Attempt? = null

    val owner: ScopeId? get() = modals.lastOrNull() ?: rail ?: destination

    fun isModal(id: ScopeId?): Boolean = scopes[id]?.contract?.kind == ScopeKind.Modal

    fun isRail(id: ScopeId?): Boolean = scopes[id]?.contract?.kind == ScopeKind.Rail

    fun registerScope(id: ScopeId, window: String, contract: FocusContract, state: ContentState) {
        check(scopes.putIfAbsent(id, Scope(window, contract, state)) == null)
        if (contract.kind == ScopeKind.Modal) {
            modals.add(id)
            cancel()
        }
    }

    fun removeScope(id: ScopeId) {
        val previouslyOwned = owner == id
        scopes.remove(id)
        modals.remove(id)
        if (destination == id) destination = null
        if (rail == id) rail = null
        targets.keys.removeAll { it.scope == id }
        focused.values.removeAll { it.scope == id }
        remembered.remove(id)
        if (previouslyOwned) cancel()
    }

    fun activateDestination(id: ScopeId) {
        check(scopes[id]?.contract?.kind == ScopeKind.Destination)
        if (destination == id) return
        destination = id
        rail = null
        cancel()
    }

    fun activateRail(id: ScopeId, decision: FocusDecision) {
        check(scopes[id]?.contract?.kind == ScopeKind.Rail)
        if (modals.isNotEmpty() || decision.owner != owner || decision.edge != Edge.OpenRail) return
        rail = id
        cancel()
    }

    fun canEnterRail(): Boolean = modals.isEmpty() && destination != null

    fun releaseRail(id: ScopeId) {
        if (rail != id) return
        rail = null
        if (pending?.target?.scope == id) cancel()
    }

    fun updateState(id: ScopeId, state: ContentState) {
        val scope = scopes[id] ?: return
        if (scope.state == state) return
        scope.state = state
        if (owner == id) cancel()
    }

    fun windowActive(window: String, active: Boolean) {
        if (active) {
            activeWindows.add(window)
        } else {
            activeWindows.remove(window)
            focused.remove(window)
            if (scopes[owner]?.window == window) cancel()
        }
    }

    fun registerTarget(id: FocusId, eligible: Boolean) {
        check(targets.putIfAbsent(id, Target(eligible)) == null)
    }

    fun setEligible(id: FocusId, eligible: Boolean) {
        targets[id]?.eligible = eligible
        if (!eligible) clearTarget(id)
    }

    fun removeTarget(id: FocusId) {
        targets.remove(id)
        clearTarget(id)
    }

    private fun clearTarget(id: FocusId) {
        focused.values.removeAll { it == id }
    }

    fun observe(id: FocusId, hasFocus: Boolean, now: Long, requestGeneration: Long? = null) {
        val window = scopes[id.scope]?.window ?: return
        if (!hasFocus) {
            if (focused[window] == id) focused.remove(window)
            pending?.takeIf { it.target == id && it.phase == Phase.Observed }?.phase = Phase.Requesting
            return
        }
        if (targets[id]?.eligible != true || window !in activeWindows) return
        focused[window] = id
        if (owner == id.scope) remembered[id.scope] = id
        val attempt = pending ?: return
        if (attempt.target == id && attempt.phase == Phase.Requesting &&
            requestGeneration == attempt.generation && now < attempt.deadline
        ) attempt.phase = Phase.Observed
    }

    fun observation(window: String): FocusId? = focused[window]

    fun decide(input: FocusInput): FocusDecision {
        val id = owner
        val scope = scopes[id]
        val source = focused[input.window]?.takeIf { it.scope == id }
        val edge = when {
            scope == null || scope.window != input.window || input.window !in activeWindows ->
                Edge.DelegateToSystem
            input.phase != KeyPhase.Down || (input.repeat > 0 && (input.key == Dpad.Ok || input.key == Dpad.Back)) ->
                Edge.Stay
            else -> {
                cancel()
                if (source == null) Edge.Unmapped
                else {
                    val proposed = scope.contract.resolve(source, input.key, scope.state)
                    when {
                        proposed == Edge.OpenRail &&
                            (scope.contract.kind != ScopeKind.Destination ||
                                (input.key != Dpad.Left && input.key != Dpad.Back)) ->
                            Edge.Stay
                        proposed is Edge.Move && proposed.to.scope != id -> Edge.Stay
                        else -> proposed
                    }
                }
            }
        }
        return FocusDecision(id, source, edge)
    }

    fun candidates(decision: FocusDecision): List<FocusId> {
        val scope = scopes[decision.owner] ?: return emptyList()
        return when (val edge = decision.edge) {
            is Edge.Move -> listOf(edge.to)
            is Edge.EnterRegion -> scope.contract.entry(scope.state, edge.mode, edge.region)
                .filter { it.scope == decision.owner && it.region == edge.region }
            else -> emptyList()
        }
    }

    fun recoveryCandidates(): List<FocusId> {
        val id = modals.lastOrNull() ?: destination ?: return emptyList()
        val scope = scopes.getValue(id)
        return (listOfNotNull(remembered[id]) + scope.contract.entry(scope.state, EntryMode.Restore))
            .filter { it.scope == id }.distinct()
    }

    fun restoreCandidates(origin: FocusId): List<FocusId> {
        val id = owner ?: return emptyList()
        val scope = scopes.getValue(id)
        if (origin.scope != id) return emptyList()
        return scope.contract.restore(origin, scope.state).filter { it.scope == id }.distinct()
    }

    fun begin(candidates: List<FocusId>, cause: FocusCause, now: Long): HandoffEffect? {
        cancel()
        if ((cause == FocusCause.Recovery || cause == FocusCause.Enter) &&
            rail != null && modals.isEmpty()
        ) rail = null
        val id = owner ?: return null
        val scope = scopes.getValue(id)
        if (scope.window !in activeWindows || (scope.contract.kind == ScopeKind.Rail &&
                cause != FocusCause.RailEnter && cause != FocusCause.UserMove)
        ) return null
        val allowed = candidates.filter { it.scope == id }.distinct()
        if (allowed.isEmpty()) return null
        return startCandidate(Attempt(generation, allowed).also { pending = it }, now)
    }

    fun advance(generation: Long, now: Long): HandoffEffect? {
        val attempt = pending?.takeIf { it.generation == generation } ?: return null
        val target = attempt.target
        val window = scopes.getValue(target.scope).window
        val eligible = targets[target]?.eligible == true
        if (attempt.phase == Phase.Observed && eligible && focused[window] == target) {
            pending = null
            return HandoffEffect.Accepted(generation, target)
        }
        if (now >= attempt.deadline || attempt.phase != Phase.Revealing && target !in targets) {
            return nextCandidate(attempt, now)
        }
        return when (attempt.phase) {
            Phase.Revealing -> if (eligible) request(attempt) else null
            Phase.Requesting, Phase.Observed -> null
        }
    }

    fun isPending(generation: Long): Boolean = pending?.generation == generation

    fun requestResult(generation: Long, target: FocusId, requested: Boolean, now: Long): HandoffEffect? {
        val attempt = pending?.takeIf {
            it.generation == generation && it.target == target && it.phase != Phase.Revealing
        } ?: return null
        return if (!requested && attempt.phase != Phase.Observed) nextCandidate(attempt, now) else null
    }

    private fun nextCandidate(attempt: Attempt, now: Long): HandoffEffect {
        if (++attempt.index < attempt.candidates.size) return startCandidate(attempt, now)
        pending = null
        return HandoffEffect.Exhausted(attempt.generation)
    }

    private fun startCandidate(attempt: Attempt, now: Long): HandoffEffect {
        attempt.deadline = now + candidateTimeoutMs
        if (targets[attempt.target]?.eligible == true) return request(attempt)
        attempt.phase = Phase.Revealing
        return HandoffEffect.Reveal(attempt.generation, attempt.target)
    }

    private fun request(attempt: Attempt): HandoffEffect {
        attempt.phase = Phase.Requesting
        return HandoffEffect.Request(attempt.generation, attempt.target)
    }

    private fun cancel() {
        generation++
        pending = null
    }
}
