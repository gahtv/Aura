package com.hans.aura.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusTraceReplayTest {
    @Test fun capturedMovesProduceExpectedMatchesAndDivergences() {
        val expected = mapOf(
            "04-album-right:38" to ("album/track01" to false),
            "45-home-recent-edges:3810" to ("home/card04" to true),
            "45-home-recent-edges:3812" to ("home/card04" to false),
            "39-mirror-allow-left:3475" to ("mirror/deny" to true)
        )
        val matches = checkNotNull(javaClass.getResourceAsStream("/focus-shadow-replay.tsv"))
            .bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith('#') }.associate { line ->
                    val (alias, from, key, observed) = line.split('|')
                    val proposed = replayDecision(from, Dpad.valueOf(key))
                    alias to (proposed to (proposed == observed))
                }
            }
        assertEquals(expected, matches)
    }

    private fun replayDecision(from: String, key: Dpad): String {
        val section = from.substringBefore('/')
        val window = "activity"
        val destination = ScopeId(1)
        val modal = ScopeId(2)
        val scope = if (section == "mirror") modal else destination
        fun target(name: String) = FocusId(scope, RegionId(section), TargetKey(name))
        val rules = mapOf(
            (target("radio") to Dpad.Right) to Edge.EnterRegion(RegionId("album"), EntryMode.First),
            (target("card03") to Dpad.Right) to Edge.Move(target("card04")),
            (target("card04") to Dpad.Right) to Edge.Stay,
            (target("allow") to Dpad.Left) to Edge.Move(target("deny"))
        )
        val contract = object : FocusContract {
            override val kind = if (scope == modal) ScopeKind.Modal else ScopeKind.Destination
            override fun entry(state: ContentState, mode: EntryMode, region: RegionId?) = listOf(target("track01"))
            override fun resolve(from: FocusId, key: Dpad, state: ContentState) =
                rules[from to key] ?: Edge.Unmapped
        }
        val coordinator = FocusCoordinator()
        coordinator.registerScope(destination, window, if (scope == destination) contract else object : FocusContract {
            override val kind = ScopeKind.Destination
        }, ContentState.Ready)
        coordinator.activateDestination(destination)
        if (scope == modal) coordinator.registerScope(modal, window, contract, ContentState.Ready)
        coordinator.windowActive(window, true)
        val source = target(from.substringAfter('/'))
        coordinator.registerTarget(source, true)
        coordinator.observe(source, true, 0)
        val decision = coordinator.decide(FocusInput(window, key))
        val proposed = if (decision.edge == Edge.Stay) source else coordinator.candidates(decision).single()
        return "${proposed.region.value}/${proposed.key.value}"
    }
}
