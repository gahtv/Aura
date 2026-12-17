package com.hans.aura.ui

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRecovery
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.DestinationFocusGate
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import com.hans.aura.ui.theme.AuraMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class NavigationRailTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun railExpandsWithoutShiftingContentAndRightRestoresContentFocus() {
        var selected by mutableStateOf(RailDestination.Home)
        renderRail(onSelect = { selected = it }, selected = { selected })

        val details = compose.onNodeWithText("Second card").assertIsFocused()
        val contentBounds = details.getUnclippedBoundsInRoot()
        val home = compose.onNodeWithContentDescription("Home").assertIsSelected()
        val collapsedWidth = home.width()

        details.performKeyInput { pressKey(Key.DirectionLeft) }
        home.assertIsFocused()
        assertTrue(home.width() > collapsedWidth)
        assertEquals(contentBounds, details.getUnclippedBoundsInRoot())

        home.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithContentDescription("Library").assertIsFocused().assertIsNotSelected()
            .performKeyInput { pressKey(Key.DirectionDown) }
        val genres = compose.onNodeWithContentDescription("Genres").assertIsFocused()
        genres.performKeyInput { pressKey(Key.DirectionCenter) }
        genres.assertIsSelected()

        genres.performKeyInput { pressKey(Key.DirectionRight) }
        details.assertIsFocused()
        assertEquals(collapsedWidth, home.width())
        details.performKeyInput { pressKey(Key.DirectionLeft) }
        genres.assertIsFocused()
    }

    private fun SemanticsNodeInteraction.width() = getUnclippedBoundsInRoot().let { it.right - it.left }

    @Test
    fun coordinatedRailRejectsUnattributedFocusAndReturnsToExactContent() {
        val runtime = FocusRuntime()
        val detail = FocusRequester()
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        NavigationRailLayout(true, RailDestination.Home, null, onSelect = {}) {
                            CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                                val scope = checkNotNull(LocalFocusScope.current)
                                val origin = FocusId(scope, RegionId("sections"), TargetKey("second"))
                                Column(Modifier.fillMaxSize().padding(start = 30.dp)) {
                                    Button(onClick = {}) { Text("First subsection") }
                                    Button(
                                        onClick = {},
                                        modifier = Modifier.focusRequester(detail)
                                            .coordinatedFocusTarget(runtime, origin) { Edge.Unmapped }
                                    ) {
                                        Text("Second subsection")
                                    }
                                }
                                LaunchedEffect(Unit) { detail.requestFocus() }
                            }
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            val home = compose.onNodeWithContentDescription("Home")
            val content = compose.onNodeWithText("Second subsection").assertIsFocused()
            val collapsedWidth = home.width()
            home.performSemanticsAction(SemanticsActions.RequestFocus)
            home.assertIsNotFocused()
            content.assertIsFocused()
            assertEquals(collapsedWidth, home.width())

            content.performKeyInput { pressKey(Key.DirectionLeft) }
            home.assertIsFocused()
            compose.runOnIdle {
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)) { false })
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN)) { false })
            }
            compose.onNodeWithContentDescription("Library").assertIsFocused()
            compose.runOnIdle {
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)) { false })
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP)) { false })
            }
            home.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            content.assertIsFocused()
            assertEquals(collapsedWidth, home.width())
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    @Test
    fun automaticRailExpansionAndCollapseDoNotCancelPendingEntry() {
        val existing = FocusRequester()
        val runtime = FocusRuntime()
        var ready by mutableStateOf(false)
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    NavigationRailLayout(true, RailDestination.Home, null, onSelect = {}) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            val scope = requireNotNull(LocalFocusScope.current)
                            val region = RegionId("test")
                            val origin = FocusId(scope, region, TargetKey("existing"))
                            val loaded = FocusId(scope, region, TargetKey("loaded"))
                            Column(Modifier.fillMaxSize().padding(start = 30.dp)) {
                                Button(onClick = {}, modifier = Modifier.focusRequester(existing)
                                    .coordinatedFocusTarget(runtime, origin) { Edge.Unmapped }) { Text("Existing action") }
                                if (ready) Button(
                                    onClick = {},
                                    modifier = Modifier.coordinatedFocusTarget(runtime, loaded) { Edge.DelegateToSystem }
                                ) { Text("Loaded card") }
                            }
                            LaunchedEffect(Unit) { existing.requestFocus() }
                            LaunchedEffect(ready) { if (ready) runtime.enter(loaded) }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        try {
            val home = compose.onNodeWithContentDescription("Home")
            val collapsedWidth = home.width()
            compose.onNodeWithText("Existing action").performKeyInput { pressKey(Key.DirectionLeft) }
            home.assertIsFocused()
            assertTrue(home.width() > collapsedWidth)
            home.performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Existing action").assertIsFocused()
            assertEquals(collapsedWidth, home.width())
            compose.runOnIdle { ready = true }
            compose.onNodeWithText("Loaded card").assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    @Test
    fun returningFromRailNowPlayingRestoresItsFocus() {
        val nav = NavState()
        compose.setContent {
            AuraTheme {
                NavigationRailLayout(
                    showRail = nav.top != Screen.NowPlaying,
                    selected = RailDestination.forStack(nav.stack),
                    playback = null,
                    onSelect = { nav.openNowPlaying(fromRail = true) },
                    railReturnFrom = nav.railReturnFrom,
                    onRailReturn = nav::consumeRailReturn
                ) { }
            }
        }
        val nowPlaying = compose.onNodeWithContentDescription("Now Playing")
        nowPlaying.performSemanticsAction(SemanticsActions.RequestFocus)
        nowPlaying.performKeyInput { pressKey(Key.DirectionCenter) }
        nowPlaying.assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(nav.topEntry.openedFromRail)
            nav.pop()
            assertTrue(nav.railReturnFrom?.openedFromRail == true)
        }
        nowPlaying.assertIsFocused()
    }

    @Test
    fun navDisplayBackReturnsToNowPlayingRailInsteadOfRememberedContent() {
        val nav = NavState()
        val runtime = FocusRuntime()
        nav.openNowPlaying()
        nav.pop()
        assertEquals(null, nav.railReturnFrom)
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    SharedTransitionLayout {
                        NavigationRailLayout(
                            showRail = nav.top != Screen.NowPlaying,
                            selected = RailDestination.forStack(nav.stack),
                            playback = null,
                            onSelect = { nav.openNowPlaying(fromRail = true) },
                            insetContent = false,
                            railReturnFrom = nav.railReturnFrom,
                            onRailReturn = nav::consumeRailReturn
                        ) {
                            val transition = {
                                fadeIn(AuraMotion.scheme.fastEffectsSpec()) togetherWith
                                    fadeOut(AuraMotion.scheme.fastEffectsSpec())
                            }
                            NavDisplay(
                                backStack = nav.entries,
                                onBack = nav::pop,
                                sharedTransitionScope = this@SharedTransitionLayout,
                                transitionSpec = { transition() },
                                popTransitionSpec = { transition() },
                                predictivePopTransitionSpec = { transition() },
                                entryProvider = { entry ->
                                    NavEntry(entry) {
                                        val active = nav.topEntry == entry
                                        CompositionLocalProvider(LocalDestinationActive provides active) {
                                            CoordinatedFocusScope(entry, ScopeKind.Destination, active) {
                                                DestinationFocusGate(active) {
                                                    val runtime = checkNotNull(LocalFocusRuntime.current)
                                                    val scope = checkNotNull(LocalFocusScope.current)
                                                    val target = FocusId(scope, RegionId("test"), TargetKey("entry"))
                                                    val isNowPlaying = entry.screen == Screen.NowPlaying
                                                    FocusRecovery(runtime, scope, listOf(target))
                                                    Button(
                                                        onClick = {},
                                                        modifier = Modifier.padding(start = 250.dp)
                                                            .coordinatedFocusTarget(runtime, target) { Edge.Unmapped }
                                                    ) {
                                                        Text(if (isNowPlaying) "Pause" else "Glass Tides")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }

        try {
            compose.runOnIdle { runtime.windowActive(true) }
            val home = compose.onNodeWithText("Glass Tides")
            home.performSemanticsAction(SemanticsActions.RequestFocus)
            home.performKeyInput { pressKey(Key.DirectionLeft) }
            val nowPlaying = compose.onNodeWithContentDescription("Now Playing")
            nowPlaying.performSemanticsAction(SemanticsActions.RequestFocus)
            nowPlaying.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("Pause").assertIsFocused()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            nowPlaying.assertIsFocused()
            compose.runOnIdle { assertEquals(null, nav.railReturnFrom) }
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    @Test
    fun backExitsRailWithoutSelectingAndHiddenRailReservesNoSpace() {
        var showRail by mutableStateOf(true)
        renderRail(showRail = { showRail }, onSelect = { error("Unexpected selection: $it") })
        val details = compose.onNodeWithText("Second card").assertIsFocused()
        val inset = details.getUnclippedBoundsInRoot().left

        details.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithContentDescription("Home").assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        details.assertIsFocused()

        compose.runOnIdle { showRail = false }
        compose.onNodeWithContentDescription("Home").assertDoesNotExist()
        assertTrue(details.getUnclippedBoundsInRoot().left < inset)
    }

    private fun renderRail(
        showRail: () -> Boolean = { true },
        onSelect: (RailDestination) -> Unit,
        selected: () -> RailDestination = { RailDestination.Home }
    ) {
        val detailFocus = FocusRequester()
        compose.setContent {
            AuraTheme {
                NavigationRailLayout(showRail(), selected(), playback = null, onSelect = onSelect) {
                    Column(
                        Modifier.fillMaxSize().padding(start = 30.dp, top = 90.dp),
                        verticalArrangement = Arrangement.spacedBy(180.dp)
                    ) {
                        Button(onClick = {}) { Text("First card") }
                        Button(onClick = {}, modifier = Modifier.focusRequester(detailFocus)) {
                            Text("Second card")
                        }
                    }
                    LaunchedEffect(Unit) { detailFocus.requestFocus() }
                }
            }
        }
    }
}
