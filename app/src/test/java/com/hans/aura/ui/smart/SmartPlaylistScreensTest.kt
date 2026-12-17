package com.hans.aura.ui.smart

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Text
import androidx.tv.material3.Button
import com.hans.aura.AuraApp
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.model.Playlist
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.collection.CollectionScreen
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusHandoffHost
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.library.LibraryScreen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Smart playlists in the Playlists tab and on the shared detail screen. Arrows go through
 * the focus runtime, as the activity sends them; OK goes to the focused node.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class SmartPlaylistScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(inputMode = InputMode.Keyboard))
    private val app: AuraApp get() = ApplicationProvider.getApplicationContext()
    private val session = Session("http://localhost:1", "smart-screens", "Test", "token", "device")
    private lateinit var player: PlayerConnection
    private val edited = mutableListOf<String>()
    private var closed = 0
    private val runtime = FocusRuntime()
    private val pages get() = app.container.session.pagedLibrary
    /** Stands in for the editor pushed over the screen; BACK pops it. */
    private val editorOpen = mutableStateOf(false)

    @Before
    fun setUp() {
        app.jellyfin.auth.installSession(session)
        Prefs.libraryIndex = true
        pages.put("lib_playlists:${session.userId}:SortName:false",
            listOf(JellyfinItem(id = "server", name = "From the server", type = "Playlist")), total = 1)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
    }

    @After
    fun tearDown() {
        compose.runOnIdle { runtime.close() }
        ContextMenuHost.close()
        player.disconnect()
        Prefs.libraryIndex = false
        app.jellyfin.auth.clear()
        pages.clear()
    }

    private fun library(pushEditor: Boolean = false) = host(pushEditor) { onEdit ->
        LibraryScreen(app, "Playlists", player, onOpenCollection = {}, onOpenArtist = {}, onEditSmartPlaylist = onEdit)
    }

    private fun host(pushEditor: Boolean, screen: @Composable ((String) -> Unit) -> Unit) {
        val onEdit: (String) -> Unit = {
            edited += it
            if (pushEditor) editorOpen.value = true
        }
        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        // Like the app's back stack: the covered screen leaves composition and
                        // keeps its saved state for the way back.
                        val saved = rememberSaveableStateHolder()
                        val covered = editorOpen.value
                        if (!covered) saved.SaveableStateProvider("screen") {
                            CoordinatedFocusScope("screen", ScopeKind.Destination) { screen(onEdit) }
                        }
                        if (covered) {
                            BackHandler { editorOpen.value = false }
                            CoordinatedFocusScope("editor", ScopeKind.Destination) {
                                Button(onClick = {}) { Text("Editor") }
                            }
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }

    /** The editor takes focus as soon as it is on screen. */
    private fun enterEditor() {
        compose.onNodeWithText("Editor").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Editor").assertIsFocused()
    }

    private fun back() {
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun press(label: String, key: Key) {
        compose.waitForIdle()
        compose.onNodeWithText(label).assertIsFocused()
        pressFocused(key)
    }

    private fun pressFocused(key: Key) {
        val code = when (key) {
            Key.DirectionUp -> KeyEvent.KEYCODE_DPAD_UP
            Key.DirectionDown -> KeyEvent.KEYCODE_DPAD_DOWN
            Key.DirectionLeft -> KeyEvent.KEYCODE_DPAD_LEFT
            Key.DirectionRight -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> null
        }
        if (code != null) {
            compose.runOnIdle {
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
                assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
            }
        } else {
            compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        }
        compose.waitForIdle()
    }

    private fun openMenu(card: String) {
        compose.onNodeWithText(card).performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter, pressDurationMillis = 700) }
        compose.waitForIdle()
    }

    @Test
    fun readyMadeCardsStandNextToServerPlaylistsWithABadge() {
        library()
        compose.waitForIdle()
        compose.onNodeWithText("From the server").assertExists()
        compose.onNodeWithText("Favourites shuffle").assertExists()
        assertEquals(4, compose.onAllNodesWithText("SMART", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun favoritesStandBeforeSmartPlaylistsAndTheRestAfter() {
        pages.put("lib_playlists:${session.userId}:SortName:false", listOf(
            JellyfinItem(id = "fav", name = "My favorite", type = "Playlist", userData = com.hans.aura.data.UserData(isFavorite = true)),
            JellyfinItem(id = "server", name = "From the server", type = "Playlist")
        ), total = 2)
        library()
        compose.waitForIdle()
        fun place(name: String) = compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.let { it.top * 10_000 + it.left }
        val places = listOf("My favorite", "Favourites shuffle", "From the server").map(::place)
        assertEquals(places.sorted(), places)
    }

    @Test
    fun withoutTheIndexOnlyTheOfferIsThere() {
        Prefs.libraryIndex = false
        library()
        compose.waitForIdle()
        compose.onNodeWithText("From the server").assertExists()
        compose.onNodeWithText("Favourites shuffle").assertDoesNotExist()
        compose.onNodeWithText("New smart playlist").performSemanticsAction(SemanticsActions.RequestFocus)
        press("New smart playlist", Key.DirectionCenter)
        assertEquals(listOf(""), edited)
    }

    @Test
    fun deletingFromTheMenuAsksFirstAndMovesToTheNextCard() {
        library()
        openMenu("Favourites shuffle")
        press("Play", Key.DirectionDown)
        press("Shuffle", Key.DirectionDown)
        press("Edit", Key.DirectionDown)
        press("Duplicate", Key.DirectionDown)
        press("Delete", Key.DirectionCenter)
        press("Cancel", Key.DirectionCenter)
        compose.onNodeWithText("Favourites shuffle").assertIsFocused()

        openMenu("Favourites shuffle")
        repeat(4) { pressFocused(Key.DirectionDown) }
        press("Delete", Key.DirectionCenter)
        press("Cancel", Key.DirectionDown)
        press("Delete", Key.DirectionCenter)
        compose.onNodeWithText("Favourites shuffle").assertDoesNotExist()
        compose.onNodeWithText("Never played").assertIsFocused()
    }

    @Test
    fun detailEditsDuplicatesAndDeletes() {
        val smart = app.container.smartPlaylists.all().first()
        var open by mutableStateOf(true)
        host(pushEditor = false) { onEdit ->
            if (open) CollectionScreen(app, Playlist(id = smart.id, name = smart.name), player,
                onBack = { closed++; open = false }, onEditSmartPlaylist = onEdit)
        }
        compose.onNodeWithText("Smart playlist").assertExists()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit").performSemanticsAction(SemanticsActions.RequestFocus)
        press("Edit", Key.DirectionCenter)
        press("Edit", Key.DirectionRight)
        press("Duplicate", Key.DirectionCenter)
        assertEquals(smart.id, edited[0])
        assertEquals("${smart.name} (copy)", app.container.smartPlaylists.find(edited[1])!!.name)

        press("Duplicate", Key.DirectionRight)
        press("Delete", Key.DirectionCenter)
        press("Cancel", Key.DirectionCenter)
        press("Delete", Key.DirectionCenter)
        press("Cancel", Key.DirectionRight)
        pressFocused(Key.DirectionCenter)
        compose.waitForIdle()
        assertEquals(1, closed)
        assertNull(app.container.smartPlaylists.find(smart.id))
    }

    @Test
    fun backFromTheEditorReturnsToNewSmartPlaylistOrTheCard() {
        library(pushEditor = true)
        compose.waitForIdle()
        compose.onNodeWithText("New smart playlist").performSemanticsAction(SemanticsActions.RequestFocus)
        press("New smart playlist", Key.DirectionCenter)
        enterEditor()
        back()
        compose.onNodeWithText("New smart playlist").assertIsFocused()

        openMenu("Never played")
        press("Play", Key.DirectionDown)
        press("Shuffle", Key.DirectionDown)
        press("Edit", Key.DirectionCenter)
        enterEditor()
        back()
        compose.onNodeWithText("Never played").assertIsFocused()
        assertEquals("", edited[0])
        assertTrue(edited[1].startsWith("smart:"))
    }

    @Test
    fun backFromTheEditorReturnsToTheDetailActionThatOpenedIt() {
        val smart = app.container.smartPlaylists.all().first()
        host(pushEditor = true) { onEdit ->
            CollectionScreen(app, Playlist(id = smart.id, name = smart.name), player, onBack = {}, onEditSmartPlaylist = onEdit)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Edit").performSemanticsAction(SemanticsActions.RequestFocus)
        press("Edit", Key.DirectionCenter)
        enterEditor()
        back()
        press("Edit", Key.DirectionRight)
        press("Duplicate", Key.DirectionCenter)
        enterEditor()
        back()
        press("Duplicate", Key.DirectionUp)
        compose.onNodeWithText("Shuffle").assertIsFocused()
        assertEquals(2, edited.size)
    }
}
