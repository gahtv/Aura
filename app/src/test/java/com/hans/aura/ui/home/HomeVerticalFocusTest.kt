package com.hans.aura.ui.home

import android.content.ComponentName
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.HomeLayout
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.HomeSection
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.AppRoot
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.theme.AuraTheme
import java.time.Duration
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Vertical D-pad moves across Home shelves must land on the visually aligned card, not the same data index. */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HomeVerticalFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val runtime = FocusRuntime()
    private val session = Session("http://localhost", "home-vertical-user", "Test", "token", "device")

    @Before
    fun setUp() {
        app.container.atmosFilter.setEnabled(false)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        app.container.session.libraryCache.clear()
        // Hide Hero + Quick Access so Recent Albums (row 0) and Artists (row 1) are both on screen.
        app.container.homeLayouts.update(HomeLayout().toggled(HomeSection.HERO).toggled(HomeSection.QUICK_ACCESS))
        app.container.auth.installSession(session)
        val base = requireNotNull(MusicSources.current)
        fun items(prefix: String, type: String, count: Int) =
            (1..count).map { JellyfinItem(id = "$prefix$it", name = "$prefix $it", type = type) }
        MusicSources.install(object : MusicSource by base {
            override val id = "home-vertical-test"
            override val supportsLocalIndex = false
            override val usesRepositoryBrowse = false
            override val hasPlayHistory = false
            override suspend fun refreshLibraryList() = emptyList<LibraryRef>()
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
            override suspend fun artists(sortBy: String, sortOrder: String, limit: Int, startIndex: Int) =
                ItemsResponse(items = items("Artist", "MusicArtist", 15))

            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
                when (query.includeItemTypes) {
                    "MusicAlbum" -> ItemsResponse(items = items("Album", "MusicAlbum", 15))
                    else -> ItemsResponse()
                }
        })
    }

    @After
    fun tearDown() {
        compose.runOnIdle { runtime.close() }
        app.container.contextMenu.close()
        app.container.homeLayouts.reset()
        MusicSources.reset()
        app.container.session.libraryCache.clear()
        app.container.auth.clear()
    }

    private fun settleFocus() {
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.waitForIdle()
        }
    }

    private fun dispatchDpad(key: Int) {
        compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, key)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, key)) { false })
        }
        settleFocus()
    }

    private fun awaitHomeFocused() {
        compose.waitUntil(10_000) {
            compose.runOnIdle { runtime.actualTarget()?.key?.value?.let { it != "status" } == true }
        }
        settleFocus()
    }

    @Test
    fun downFromScrolledShelfItemTenLandsDirectlyBelowInsteadOfIndexTen() {
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) { AppRoot() }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Album 1").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Artist 1").fetchSemanticsNodes().isNotEmpty()
        }
        awaitHomeFocused()
        compose.onNodeWithText("Album 1").assertIsFocused()

        // Move right 9 times to reach Album 10 (scrolled well past the initial viewport).
        repeat(9) { dispatchDpad(KeyEvent.KEYCODE_DPAD_RIGHT) }
        val album10 = compose.onNodeWithText("Album 10").assertIsFocused().assertIsDisplayed()
        val album10Bounds = album10.getUnclippedBoundsInRoot()
        val album10CenterX = (album10Bounds.left.value + album10Bounds.right.value) / 2f

        // Press DOWN: must land on an Artist card visually below Album 10, NOT Artist 10.
        dispatchDpad(KeyEvent.KEYCODE_DPAD_DOWN)
        val focusedDown = compose.onNode(isFocused()).assertIsDisplayed()
        val focusedDownBounds = focusedDown.getUnclippedBoundsInRoot()
        val focusedDownCenterX = (focusedDownBounds.left.value + focusedDownBounds.right.value) / 2f

        assertTrue(
            "Expected focus on an Artist card, not Artist 10 (was ${runtime.actualTarget()?.key?.value})",
            compose.onAllNodes(isFocused() and hasText("Artist 10")).fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Expected Artist 1 to remain visible (next shelf must not jump-scroll to item 10)",
            compose.onAllNodesWithText("Artist 1").fetchSemanticsNodes().isNotEmpty()
        )
        assertTrue(
            "Expected focused Artist card (centerX=$focusedDownCenterX) to align horizontally with Album 10 (centerX=$album10CenterX)",
            abs(focusedDownCenterX - album10CenterX) < 120f
        )

        // Press UP: must return straight up to Album 10 (visually above the focused Artist card).
        dispatchDpad(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Album 10").assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun downFromScrolledShelfToOffscreenNextShelfDoesNotJumpToIndexTen() {
        // Keep Hero visible so Artists shelf starts below the viewport when Recent Albums is focused.
        app.container.homeLayouts.update(HomeLayout().toggled(HomeSection.QUICK_ACCESS))
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) { AppRoot() }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Album 1").fetchSemanticsNodes().isNotEmpty()
        }
        awaitHomeFocused()
        compose.onNode(hasText("Album 1") and isFocusable()).assertIsFocused()

        repeat(9) { dispatchDpad(KeyEvent.KEYCODE_DPAD_RIGHT) }
        compose.onNode(hasText("Album 10") and isFocusable()).assertIsFocused().assertIsDisplayed()

        // Press DOWN to the off-screen Artists shelf: must use viewport-relative offset, NOT Artist 10.
        dispatchDpad(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNode(isFocused()).assertIsDisplayed()
        assertTrue(
            "Expected focus on an Artist card, not Artist 10 (was ${runtime.actualTarget()?.key?.value})",
            compose.onAllNodes(isFocused() and hasText("Artist 10")).fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            "Expected Artist 1 to remain visible (off-screen shelf must not jump-scroll to item 10)",
            compose.onAllNodesWithText("Artist 1").fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    fun downFromRightmostQuickAccessTileLandsDirectlyBelowInShelf() {
        // Keep Quick Access (4 wide columns) above Recent Albums (narrower shelf cards), hide Hero.
        app.container.homeLayouts.update(HomeLayout().toggled(HomeSection.HERO))
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) { AppRoot() }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Album 1").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Album 8").fetchSemanticsNodes().isNotEmpty()
        }
        awaitHomeFocused()

        // Navigate to Quick Access bottom-right tile (row 1, col 3 = Album 8).
        dispatchDpad(KeyEvent.KEYCODE_DPAD_DOWN)
        repeat(3) { dispatchDpad(KeyEvent.KEYCODE_DPAD_RIGHT) }
        val quickTile = compose.onNode(isFocused()).assertIsDisplayed()
        val quickBounds = quickTile.getUnclippedBoundsInRoot()
        val quickCenterX = (quickBounds.left.value + quickBounds.right.value) / 2f

        // Press DOWN into Recent Albums shelf: must land on the card directly below the rightmost tile.
        dispatchDpad(KeyEvent.KEYCODE_DPAD_DOWN)
        val shelfCard = compose.onNode(isFocused()).assertIsDisplayed()
        val shelfBounds = shelfCard.getUnclippedBoundsInRoot()
        val shelfCenterX = (shelfBounds.left.value + shelfBounds.right.value) / 2f
        assertTrue(
            "Expected shelf card (centerX=$shelfCenterX) to align below quick tile (centerX=$quickCenterX)",
            abs(shelfCenterX - quickCenterX) < 120f
        )
    }
}
