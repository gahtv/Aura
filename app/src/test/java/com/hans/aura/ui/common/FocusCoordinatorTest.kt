package com.hans.aura.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusCoordinatorTest {
    private val destination = ScopeId(1)
    private val modal = ScopeId(2)
    private val rail = ScopeId(3)
    private val first = leaf(destination, "first")
    private val next = leaf(destination, "next")
    private val railHome = leaf(rail, "home")
    private val coordinator = FocusCoordinator(candidateTimeoutMs = 50).apply {
        registerScope(destination, "activity", contract(ScopeKind.Destination, listOf(first, railHome)), ContentState.Ready)
        windowActive("activity", true)
        activateDestination(destination)
        registerTarget(first, true)
        registerTarget(next, true)
        observe(first, true, 0)
    }

    @Test fun newerKeyCancelsPendingRequest() {
        val attempt = request(next)
        coordinator.decide(FocusInput("activity", Dpad.Left))
        coordinator.observe(next, true, 5, attempt.generation)
        assertNull(coordinator.advance(attempt.generation, 6))
    }

    @Test fun successfulRequestNeedsObserverConfirmationAndAStableFrame() {
        val attempt = request(next)
        coordinator.requestResult(attempt.generation, next, true, 0)
        coordinator.observe(next, true, 1)
        assertNull(coordinator.advance(attempt.generation, 2))
        coordinator.observe(next, true, 3, attempt.generation)
        assertEquals(HandoffEffect.Accepted(attempt.generation, next), coordinator.advance(attempt.generation, 4))
    }

    @Test fun delayedFrameAcceptsObservedTargetRatherThanMovingToFallback() {
        val attempt = coordinator.begin(listOf(next, first), FocusCause.Enter, 0) as HandoffEffect.Request
        coordinator.observe(next, true, 49, attempt.generation)
        assertEquals(HandoffEffect.Accepted(attempt.generation, next), coordinator.advance(attempt.generation, 52))
    }

    @Test fun modalBeatsConcurrentPushAndCancelsPreviousHandoff() {
        val attempt = request(next)
        coordinator.registerScope(modal, "dialog", contract(ScopeKind.Modal), ContentState.Loading)
        val pushed = ScopeId(4)
        coordinator.registerScope(pushed, "activity", contract(ScopeKind.Destination), ContentState.Ready)
        coordinator.activateDestination(pushed)
        assertEquals(modal, coordinator.owner)
        assertEquals(Edge.DelegateToSystem, coordinator.decide(FocusInput("activity", Dpad.Right)).edge)
        assertNull(coordinator.advance(attempt.generation, 1))
        coordinator.removeScope(modal)
        assertEquals(pushed, coordinator.owner)
    }

    @Test fun detachedAfterObservationFallsBackInsteadOfAccepting() {
        val attempt = coordinator.begin(listOf(next, first), FocusCause.Enter, 0) as HandoffEffect.Request
        coordinator.observe(next, true, 1, attempt.generation)
        coordinator.removeTarget(next)
        assertEquals(HandoffEffect.Request(attempt.generation, first), coordinator.advance(attempt.generation, 2))
    }

    @Test fun windowLossCancelsAndDiscardsConfirmation() {
        val attempt = request(next)
        coordinator.windowActive("activity", false)
        coordinator.observe(next, true, 1, attempt.generation)
        assertNull(coordinator.advance(attempt.generation, 2))
        assertNull(coordinator.begin(listOf(first), FocusCause.Recovery, 0))
        coordinator.windowActive("activity", true)
        assertEquals(Edge.Unmapped, coordinator.decide(FocusInput("activity", Dpad.Right)).edge)
    }

    @Test fun lazyTargetExpiresAndAdvancesToFallback() {
        coordinator.setEligible(next, false)
        val reveal = coordinator.begin(listOf(next, first), FocusCause.Enter, 0) as HandoffEffect.Reveal
        assertNull(coordinator.advance(reveal.generation, 49))
        assertEquals(HandoffEffect.Request(reveal.generation, first), coordinator.advance(reveal.generation, 50))
        coordinator.setEligible(next, true)
        coordinator.observe(next, true, 51, reveal.generation)
        assertNull(coordinator.advance(reveal.generation, 52))
    }

    @Test fun recoveryNeverChoosesRailEvenWhenExplicitlyOpen() {
        coordinator.registerScope(rail, "activity", contract(ScopeKind.Rail, listOf(railHome)), ContentState.Ready)
        coordinator.registerTarget(railHome, true)
        assertEquals(Edge.Stay, coordinator.decide(FocusInput("activity", Dpad.Right)).edge)
        assertEquals(listOf(first), coordinator.recoveryCandidates())
        val explicit = coordinator.decide(FocusInput("activity", Dpad.Left))
        coordinator.activateRail(rail, explicit)
        assertEquals(rail, coordinator.owner)
        assertEquals(listOf(first), coordinator.recoveryCandidates())
        val recovery = coordinator.begin(listOf(railHome, first), FocusCause.Recovery, 1) as HandoffEffect.Request
        assertEquals(first, recovery.target)
        assertEquals(destination, coordinator.owner)
    }

    @Test fun activatingDestinationReleasesRailSoEnterSucceeds() {
        val search = ScopeId(5)
        val searchField = leaf(search, "field")
        coordinator.registerScope(rail, "activity", contract(ScopeKind.Rail, listOf(railHome)), ContentState.Ready)
        coordinator.registerTarget(railHome, true)
        coordinator.activateRail(rail, coordinator.decide(FocusInput("activity", Dpad.Left)))
        assertEquals(rail, coordinator.owner)

        coordinator.registerScope(search, "activity", contract(ScopeKind.Destination, listOf(searchField)), ContentState.Ready)
        coordinator.registerTarget(searchField, true)
        coordinator.activateDestination(search)
        assertEquals(search, coordinator.owner)

        val entered = coordinator.begin(listOf(searchField), FocusCause.Enter, 2) as HandoffEffect.Request
        assertEquals(searchField, entered.target)
    }

    private fun request(target: FocusId) =
        coordinator.begin(listOf(target), FocusCause.UserMove, 0) as HandoffEffect.Request

    private fun leaf(scope: ScopeId, key: String) = FocusId(scope, RegionId("content"), TargetKey(key))

    private fun contract(kind: ScopeKind, entries: List<FocusId> = emptyList()) = object : FocusContract {
        override val kind = kind
        override fun entry(state: ContentState, mode: EntryMode, region: RegionId?) = entries
        override fun resolve(from: FocusId, key: Dpad, state: ContentState) = Edge.OpenRail
    }
}
