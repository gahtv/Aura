package com.hans.aura.ui

import android.content.ComponentName
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.HomeLayout
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.HomePins
import com.hans.aura.data.HomeSection
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryCache
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.theme.AuraTheme
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** Where D-pad focus lands when the Home layout or the pins change, in the real shell. */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HomeLayoutFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val runtime = FocusRuntime()
    private val session = Session("http://localhost", "home-layout-user", "Test", "token", "device")
    private val homeList get() = compose.onAllNodes(hasScrollToIndexAction()).onFirst()
    private var artistsReady: CompletableDeferred<Unit>? = null

    private class TouchAtLaunch : InputModeManager {
        override var inputMode by mutableStateOf(InputMode.Touch)
            private set

        override fun requestInputMode(inputMode: InputMode): Boolean {
            this.inputMode = inputMode
            return true
        }
    }

    @Before
    fun setUp() {
        app.container.atmosFilter.setEnabled(false)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        app.container.session.libraryCache.clear()
        app.container.homeLayouts.reset()
        app.container.auth.installSession(session)
        val base = requireNotNull(MusicSources.current)
        fun items(name: String, type: String, count: Int) =
            (1..count).map { JellyfinItem(id = "$name$it", name = "$name $it", type = type) }
        MusicSources.install(object : MusicSource by base {
            override val id = "home-layout-test"
            override val supportsLocalIndex = false
            override val usesRepositoryBrowse = false
            override val hasPlayHistory = false
            override suspend fun refreshLibraryList() = emptyList<LibraryRef>()
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
            override suspend fun similarArtists(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun artistAlbums(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun artistTopTracks(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun artists(sortBy: String, sortOrder: String, limit: Int, startIndex: Int): ItemsResponse {
                artistsReady?.await()
                return ItemsResponse(items = items("Artist", "MusicArtist", 12))
            }

            // Six albums and two playlists fill quick access, so artists appear once on Home.
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
                when (query.includeItemTypes) {
                    "MusicAlbum" -> ItemsResponse(items = items("Album", "MusicAlbum", 6))
                    "Playlist" -> ItemsResponse(items = items("List", "Playlist", 2)
                        .filter { query.ids == null || it.id in query.ids!!.split(",") })
                    else -> ItemsResponse()
                }
        })
    }

    @After
    fun tearDown() {
        compose.runOnIdle { runtime.close() }
        app.container.contextMenu.close()
        app.container.homePins.ids(session).forEach { app.container.homePins.toggle(session, it) }
        app.container.homeLayouts.reset()
        MusicSources.reset()
        app.container.session.libraryCache.clear()
        app.container.auth.clear()
    }

    private fun showHome(inputMode: InputModeManager? = null) {
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    if (inputMode == null) AppRoot()
                    else CompositionLocalProvider(LocalInputModeManager provides inputMode) { AppRoot() }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }

    private fun renderHome(waitFor: String = "Album 1") {
        showHome()
        waitForText(waitFor)
        compose.waitUntil(10_000) {
            compose.runOnIdle { runtime.actualTarget()?.key?.value?.let { it != "status" } == true }
        }
        settleFocus()
    }

    private fun settleFocus() {
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.waitForIdle()
        }
    }

    private fun waitForText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun rail(destination: String) = compose.onNodeWithContentDescription(destination)

    private fun focusArtist(): SemanticsNodeInteraction {
        homeList.performScrollToNode(hasText("Artist 3"))
        return compose.onNodeWithText("Artist 3").also {
            it.requestFocus()
            it.assertIsFocused()
        }
    }

    /** Leaves for Settings through the rail, edits the layout there and comes back. */
    private fun editLayoutInSettings(edit: (HomeLayout) -> HomeLayout) {
        compose.runOnIdle { runtime.openRail?.invoke(checkNotNull(runtime.actualTarget())) }
        rail("Settings").requestFocus()
        rail("Settings").performKeyInput { pressKey(Key.DirectionCenter) }
        waitForText("Signed in as")
        compose.runOnIdle { app.container.homeLayouts.update(edit(app.container.homeLayouts.current.value)) }
        rail("Home").requestFocus()
        rail("Home").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Signed in as", substring = true).fetchSemanticsNodes().isEmpty()
        }
        rail("Home").performKeyInput { pressKey(Key.DirectionRight) }
        settleFocus()
    }

    private fun hold(node: SemanticsNodeInteraction) {
        node.performKeyInput { keyDown(Key.DirectionCenter) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNode(isFocused()).performKeyInput { keyUp(Key.DirectionCenter) }
        compose.waitForIdle()
    }

    /** Chooses a context-menu action with the remote. */
    private fun choose(action: String) {
        compose.onNode(hasText(action) and isFocusable()).requestFocus()
        compose.onNode(hasText(action) and isFocusable()).performKeyInput { pressKey(Key.DirectionCenter) }
        settleFocus()
    }

    private fun assertContentFocused(vararg names: String) {
        val focused = compose.onNode(isFocused())
        assertTrue("focus must be on one of ${names.toList()}",
            compose.onAllNodes(isFocused() and names.map { hasText(it) }.reduce { a, b -> a or b })
                .fetchSemanticsNodes().size == 1)
        focused.assertIsDisplayed()
    }

    private fun awaitContentFocus(name: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.onAllNodes(isFocused() and hasText(name)).fetchSemanticsNodes().isNotEmpty()
        }
        assertContentFocused(name)
    }

    @Test
    fun coldLaunchRecoversEntryWhenThePlatformStartsInTouchMode() {
        showHome(TouchAtLaunch())
        awaitContentFocus("Album 1")
        assertNoExhaustedHandoffs()
    }

    @Test
    fun coldLaunchFocusesLoadingThenTheFirstConfiguredShelf() {
        val ready = CompletableDeferred<Unit>()
        artistsReady = ready
        app.container.homeLayouts.update(HomeLayout().moved(HomeSection.ARTISTS, 1))
        showHome(TouchAtLaunch())
        val loading = app.getString(com.hans.aura.R.string.home_loading_shelves)
        awaitContentFocus(loading)
        ready.complete(Unit)
        awaitContentFocus("Artist 1")
        assertNoExhaustedHandoffs()
    }

    @Test
    fun launchKeepsFocusOnTheFirstQuickAccessTile() {
        renderHome()
        assertContentFocused("Album 1")
        settleFocus()
        assertContentFocused("Album 1")
        assertNoExhaustedHandoffs()
    }

    @Test
    fun launchFocusesTheFirstConfiguredShelfWhenQuickAccessIsLower() {
        app.container.homeLayouts.update(HomeLayout().moved(HomeSection.ARTISTS, 1))
        renderHome(waitFor = "Artist 1")
        assertContentFocused("Artist 1")
        assertNoExhaustedHandoffs()
    }

    @Test
    fun launchWithQuickAccessHiddenFocusesTheFirstShelfCard() {
        app.container.homeLayouts.update(HomeLayout().toggled(HomeSection.QUICK_ACCESS))
        renderHome()
        assertContentFocused("Album 1")
        settleFocus()
        assertContentFocused("Album 1")
        assertNoExhaustedHandoffs()
    }

    @Test
    fun quickAccessLeftMoveCompletesBeforeTheLeftEdgeOpensRail() {
        renderHome()
        dispatchDpad(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertContentFocused("Album 2")
        dispatchDpad(KeyEvent.KEYCODE_DPAD_LEFT)
        assertContentFocused("Album 1")
        dispatchDpad(KeyEvent.KEYCODE_DPAD_LEFT)
        rail("Home").assertIsFocused()
        assertNoExhaustedHandoffs()
    }

    @Test
    fun leftFromEmptyHomeRetryExplicitlyOpensRail() {
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) = ItemsResponse()
            override suspend fun artists(sortBy: String, sortOrder: String, limit: Int, startIndex: Int) = ItemsResponse()
        })
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) { AppRoot() }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        waitForText("No music to show")
        settleFocus()
        compose.onNodeWithText("Retry").assertIsFocused()
        dispatchDpad(KeyEvent.KEYCODE_DPAD_LEFT)
        rail("Home").assertIsFocused()
    }

    private fun dispatchDpad(key: Int) {
        compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, key)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, key)) { false })
        }
        settleFocus()
    }

    private fun assertNoExhaustedHandoffs() {
        assertTrue(ShadowLog.getLogsForTag("AuraFocus").none { "handoff result=exhausted" in it.msg })
    }

    @Test
    fun tabReturnKeepsTheFocusedRowInPlaceAfterAReorder() {
        renderHome()
        val before = focusArtist().getUnclippedBoundsInRoot().top
        editLayoutInSettings { it.moved(HomeSection.ARTISTS, 3).moved(HomeSection.PLAYLISTS, 1) }

        compose.onNodeWithText("Artist 3").assertIsDisplayed()
        assertEquals(before.value, compose.onNodeWithText("Artist 3").getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    fun tabReturnStartsFromTheTopWhenTheFocusedRowWasHidden() {
        renderHome()
        focusArtist()
        editLayoutInSettings { it.toggled(HomeSection.ARTISTS) }

        compose.onNodeWithText("Artist 3").assertDoesNotExist()
        assertContentFocused("Album 1", "Album 2", "Album 3", "List 1", "List 2")
    }

    @Test
    fun backRestoresTheCardAfterItsRowMoved() {
        renderHome()
        focusArtist().performKeyInput { pressKey(Key.DirectionCenter) }
        waitForText("Radio")
        compose.runOnIdle { app.container.homeLayouts.update(HomeLayout().moved(HomeSection.ARTISTS, 1)) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settleFocus()
        compose.onNode(hasText("Artist 3") and isFocusable()).assertIsFocused().assertIsDisplayed()
    }

    @Test
    fun backFocusesTheTopRowWhenTheCardsRowWasHidden() {
        renderHome()
        focusArtist().performKeyInput { pressKey(Key.DirectionCenter) }
        waitForText("Radio")
        compose.runOnIdle { app.container.homeLayouts.update(HomeLayout().toggled(HomeSection.ARTISTS)) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        settleFocus()
        assertContentFocused("Album 1")
    }

    @Test
    fun unpinningHandsFocusToTheNextCardThenToTheNextRow() {
        app.container.homePins.toggle(session, "List1")
        app.container.homePins.toggle(session, "List2")
        renderHome(waitFor = "Pinned")
        homeList.performScrollToNode(hasText("Pinned"))
        waitForText("List 2")
        // The Pinned row leads, so its cards come first in the tree.
        fun card(name: String) = compose.onAllNodes(hasText(name) and isFocusable()).onFirst()
        card("List 1").requestFocus()
        hold(card("List 1"))
        choose("Unpin from Home")
        assertEquals(listOf("List2"), app.container.homePins.ids(session))
        card("List 2").assertIsFocused()
        compose.onNodeWithText("Pinned").assertIsDisplayed()

        hold(card("List 2"))
        choose("Unpin from Home")
        compose.onNodeWithText("Pinned").assertDoesNotExist()
        assertContentFocused("Album 1", "Album 2", "Album 3", "List 1", "List 2")
    }

    @Test
    fun pinningFromAPlaylistMenuAddsThePinnedRowAndKeepsFocus() {
        renderHome()
        homeList.performScrollToNode(hasText("Playlists"))
        val card = compose.onAllNodes(hasText("List 1") and isFocusable())
            .let { it[it.fetchSemanticsNodes().lastIndex] }
        card.requestFocus()
        hold(compose.onNode(isFocused() and hasText("List 1")))
        settleFocus()
        val pinIndex = requireNotNull(app.container.contextMenu.current).actions.indexOfFirst { it.name == "Pin to Home" }
        repeat(pinIndex) { dispatchDpad(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNode(hasText("Pin to Home") and isFocusable()).assertIsFocused()
        choose("Pin to Home")
        assertEquals(listOf("List1"), app.container.homePins.ids(session))
        assertContentFocused("List 1")
        assertTrue(compose.runOnIdle { runtime.actualTarget()?.key?.value?.startsWith("shelf_pinned:List1:") == true })
        homeList.performScrollToNode(hasText("Pinned"))
        compose.onNodeWithText("Pinned").assertIsDisplayed()
    }

    @Test
    fun aHomeWithEveryRowHiddenOffersAWayToSettings() {
        app.container.homeLayouts.update(HomeLayout(hidden = HomeSection.entries.toSet()))
        renderHome("Nothing to show on Home")
        val button = compose.onNode(hasText("Open Settings") and isFocusable())
        button.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        waitForText("Signed in as")
        settleFocus()
        assertEquals("something must hold focus", 1, compose.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitForText("Nothing to show on Home")
        settleFocus()
        button.assertIsFocused()
    }

    @Test
    fun settingsMovesHidesAndResetsRowsWithTheRemote() {
        renderHome()
        rail("Settings").performClick()
        waitForText("Signed in as")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Quick access"))
        val row = compose.onNode(hasText("Quick access") and isFocusable())
        row.requestFocus()
        hold(row)
        compose.onNode(hasText("Move up") and isFocusable()).assertIsFocused()
        choose("Move down")
        assertEquals(HomeSection.QUICK_ACCESS, app.container.homeLayouts.current.value.order[3])
        row.assertIsFocused().assertIsDisplayed()

        row.performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(setOf(HomeSection.QUICK_ACCESS), app.container.homeLayouts.current.value.hidden)
        row.assertIsFocused()

        compose.onNodeWithText("Reset to default").requestFocus()
        compose.onNodeWithText("Reset to default").performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(HomeLayout(), app.container.homeLayouts.current.value)
    }
}
