package com.hans.aura.ui.library

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.PagedLibrary
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.FocusHandoffHost
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class LibraryEmptyLetterFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app: AuraApp get() = ApplicationProvider.getApplicationContext()
    private lateinit var player: PlayerConnection
    private val runtime = FocusRuntime()

    @After
    fun clearLibrary() {
        compose.runOnIdle { runtime.close() }
        if (::player.isInitialized) player.disconnect()
        app.jellyfin.auth.clear()
        app.container.session.pagedLibrary.clear()
    }

    @Test
    fun emptyLetterKeepsFocusOnStripAndAnotherLetterCanReachGrid() {
        val session = Session("http://localhost:1", "az-test", "Test", "token", "device")
        app.jellyfin.auth.installSession(session)
        val album = JellyfinItem(id = "album", name = "Atlas", type = "MusicAlbum")
        val titleKey = "lib_albums:${session.userId}:SortName:false"
        app.container.session.pagedLibrary.put(titleKey, listOf(album), total = 1)
        app.container.session.pagedLibrary.put("${titleKey}:az_#", emptyList(), total = 0)
        app.container.session.pagedLibrary.put("${titleKey}:az_A", listOf(album), total = 1)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        showLibrary("Albums")

        compose.onNodeWithText("A–Z").performSemanticsAction(SemanticsActions.RequestFocus)
        press("A–Z", Key.DirectionCenter)
        moveFrom("All", KeyEvent.KEYCODE_DPAD_RIGHT)
        press("#", Key.DirectionCenter)

        compose.onNodeWithText("#").assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        press("A–Z · #", Key.DirectionCenter)
        moveFrom("All", KeyEvent.KEYCODE_DPAD_RIGHT)
        moveFrom("#", KeyEvent.KEYCODE_DPAD_RIGHT)
        press("A", Key.DirectionCenter)
        compose.onNodeWithText("Atlas").assertIsFocused()
    }

    @Test
    fun reversingArtistsStartsAtFirstArtistInNewOrder() {
        val session = Session("http://localhost:1", "artist-sort-test", "Test", "token", "device")
        app.jellyfin.auth.installSession(session)
        val artists = (1..30).map {
            JellyfinItem(id = "artist-$it", name = "Artist %02d".format(it), type = "MusicArtist")
        }
        app.container.session.pagedLibrary.put("lib_artists:${session.userId}:SortName:false", artists, total = artists.size)
        app.container.session.pagedLibrary.put("lib_artists:${session.userId}:SortName:true", artists.reversed(), total = artists.size)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        showLibrary("Artists")

        compose.onNodeWithText("Artist 01").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Artist 01").assertIsFocused()
        compose.onNodeWithText("Title").performSemanticsAction(SemanticsActions.RequestFocus)
        press("Title", Key.DirectionCenter)

        compose.onNodeWithText("Artist 30").assertIsDisplayed().assertIsFocused()
    }

    @Test
    fun trackRowArrowsKeepTheirActionColumnAndOnlyLeftAtContentEdgeOpensRail() {
        val session = Session("http://localhost:1", "track-focus", "Test", "token", "device")
        app.jellyfin.auth.installSession(session)
        val tracks = (1..2).map { JellyfinItem(id = "track-$it", name = "Track $it", type = "Audio") }
        app.container.session.pagedLibrary.put("lib_tracks:${session.userId}:SortName:false", tracks, total = 2)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        var railEntries = 0
        showLibrary("Tracks")
        compose.runOnIdle { runtime.openRail = { railEntries++ } }

        moveFrom("Track 1", KeyEvent.KEYCODE_DPAD_RIGHT)
        val hearts = compose.onAllNodesWithContentDescription("Add to favorites")
        hearts[0].assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        hearts[1].assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onAllNodesWithText("•••")[1].assertIsFocused()
        compose.onAllNodesWithText("•••")[1].performClick()
        compose.onNodeWithText("Play next").assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("•••").filter(isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("•••")[1].assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onAllNodesWithText("•••")[1].assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_LEFT)
        hearts[1].assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithText("Track 2").assertIsFocused()
        assertEquals(0, railEntries)
        moveFrom("Track 2", KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(1, railEntries)
    }

    private fun press(label: String, key: Key) {
        compose.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
    }

    private fun moveFrom(label: String, code: Int) {
        compose.onNodeWithText(label).assertIsFocused()
        move(code)
    }

    private fun move(code: Int) {
        compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
    }

    private fun showLibrary(kind: String) {
        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(kind, ScopeKind.Destination) {
                            LibraryScreen(app, kind, player, onOpenCollection = {}, onOpenArtist = {})
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }
}
