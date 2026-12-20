package com.hans.aura.ui.common

import android.content.ComponentName
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.Fixtures
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.Session
import com.hans.aura.data.PlaylistEditOutcome
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.collection.trackRowFocusId
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.QueueEntry
import com.hans.aura.ui.queue.QueueScreen
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.model.Playlist
import com.hans.aura.ui.collection.CollectionScreen
import com.hans.aura.ui.collection.entryOccurrences
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowSystemClock

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class ContextMenuFocusReturnTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()

    @After
    fun tearDown() {
        app.container.contextMenu.close()
        app.container.mutations.reset()
        MusicSources.reset()
        app.container.auth.clear()
    }

    @Test
    fun albumMenuSwallowsOpeningHoldAndAcceptsImmediateFreshOk() =
        assertAlbumMenuAcceptsFreshOk(releaseHasOwnDownTime = false)

    @Test
    fun albumMenuAcceptsFreshOkWhenCecReleaseHasItsOwnDownTime() =
        assertAlbumMenuAcceptsFreshOk(releaseHasOwnDownTime = true)

    private fun assertAlbumMenuAcceptsFreshOk(releaseHasOwnDownTime: Boolean) {
        val album = Fixtures.domainAlbum("A")
        var albumClicks = 0
        var menuClicks = 0
        compose.setContent {
            AuraTheme {
                Box {
                    ArtworkCard(
                        item = album,
                        serverUrl = "",
                        size = 120.dp,
                        onLongPress = {
                            app.container.contextMenu.open(
                                ContextMenuSpec(album.name, actions = listOf(
                                    ContextAction("Album action", R.string.menu_view_album) { menuClicks++ }
                                ))
                            )
                        },
                        onClick = { albumClicks++ }
                    )
                    ContextMenuHosts(app)
                }
            }
        }
        compose.onNodeWithText(album.name).performSemanticsAction(SemanticsActions.RequestFocus)
        val openingDown = SystemClock.uptimeMillis()
        sendOk(KeyEvent.ACTION_DOWN, openingDown)
        compose.mainClock.advanceTimeBy(600)
        val action = compose.onNodeWithText("View album")
        action.assertIsFocused()

        assertTrue(sendOk(KeyEvent.ACTION_DOWN, openingDown, repeatCount = 1))
        assertTrue(sendOk(KeyEvent.ACTION_UP, openingDown))
        action.assertIsFocused()
        assertEquals(0, menuClicks)
        assertEquals(0, albumClicks)

        val freshDown = SystemClock.uptimeMillis()
        sendOk(KeyEvent.ACTION_DOWN, freshDown)
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        sendOk(KeyEvent.ACTION_UP, if (releaseHasOwnDownTime) SystemClock.uptimeMillis() else freshDown)
        assertEquals(1, menuClicks)
        action.assertDoesNotExist()
        assertEquals(0, albumClicks)
    }

    private fun sendOk(action: Int, downTime: Long, repeatCount: Int = 0): Boolean =
        compose.runOnUiThread {
            compose.activity.dispatchKeyEvent(
                KeyEvent(downTime, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, repeatCount)
            )
        }

    @Test
    fun longPressPickerReturnsFocusToTheExactRepeatedEntry() {
        setUpPlaylistAba()
        // First "Song A" entry; the third row repeats the same track id.
        val firstA = compose.onAllNodesWithText("Song A")[0]
        firstA.performSemanticsAction(SemanticsActions.RequestFocus)
        firstA.assertIsFocused()

        // Hold OK: the long-press opens the track menu.
        firstA.performKeyInput { keyDown(Key.DirectionCenter) }
        compose.mainClock.advanceTimeBy(600)
        firstA.performKeyInput { keyUp(Key.DirectionCenter) }
        openPickerThenPressBack()

        compose.onAllNodesWithText("Song A")[0].assertIsFocused()
        compose.onAllNodesWithText("Song A")[1].assertIsNotFocused()
    }

    @Test
    fun menuKeyOpensTrackActionsAndReturnsFocusToTheExactRepeatedEntry() {
        setUpPlaylistAba()
        val secondA = compose.onAllNodesWithText("Song A")[1]
        secondA.performSemanticsAction(SemanticsActions.RequestFocus)
        secondA.assertIsFocused()

        secondA.performKeyInput { pressKey(Key.Menu) }
        openPickerThenPressBack()

        compose.onAllNodesWithText("Song A")[1].assertIsFocused()
        compose.onAllNodesWithText("Song A")[0].assertIsNotFocused()
    }

    @Test
    fun menuKeyReturnsFocusToTheExactRepeatedQueueRow() {
        assertQueueFocusReturns(Key.Menu)
    }

    @Test
    fun longPressReturnsFocusToTheExactRepeatedQueueRow() {
        assertQueueFocusReturns(Key.DirectionCenter)
    }

    private fun assertQueueFocusReturns(key: Key) {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { null }
        val a = Fixtures.domainTrack("Song A")
        val tracks = listOf(a, Fixtures.domainTrack("Song B"), a)
        ReflectionHelpers.getField<MutableStateFlow<List<Track>>>(player, "_queue").value = tracks
        ReflectionHelpers.getField<MutableStateFlow<List<QueueEntry>>>(player, "_playOrder").value =
            tracks.mapIndexed { index, track -> QueueEntry(index + 1L, index, track) }
        compose.setContent {
            AuraTheme {
                Box {
                    NavigationRailLayout(
                        showRail = true,
                        selected = RailDestination.Home,
                        playback = null,
                        onSelect = {}
                    ) {
                        QueueScreen(player, onBack = {})
                    }
                    ContextMenuHosts(app)
                }
            }
        }
        val secondA = compose.onAllNodesWithText("Song A")[1]
        secondA.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        if (key == Key.DirectionCenter) {
            secondA.performKeyInput { keyDown(key) }
            compose.mainClock.advanceTimeBy(600)
            secondA.performKeyInput { keyUp(key) }
        } else {
            secondA.performKeyInput { pressKey(key) }
        }
        compose.onNodeWithText("Move up").assertIsFocused()
        compose.runOnIdle { assertNull(app.container.contextMenu.lastInvoker) }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Move up").assertDoesNotExist()
        compose.onAllNodesWithText("Song A")[1].assertIsFocused()
        compose.onAllNodesWithText("Song A")[0].assertIsNotFocused()
    }

    @Test
    fun overflowPillPickerReturnsFocusToThatPill() {
        setUpPlaylistAba()
        compose.runOnIdle { secondEntryRequester.requestFocus() }
        val secondA = compose.onAllNodesWithText("Song A")[1]
        secondA.performKeyInput { pressKey(Key.DirectionRight) }
        compose.onAllNodesWithContentDescription("Add to favorites")[2]
            .performKeyInput { pressKey(Key.DirectionRight) }
        val pill = compose.onAllNodesWithText("\u2022\u2022\u2022")[2]
        pill.assertIsFocused()

        pill.performKeyInput { pressKey(Key.DirectionCenter) }
        openPickerThenPressBack()

        compose.onAllNodesWithText("\u2022\u2022\u2022")[2].assertIsFocused()
        compose.onAllNodesWithText("\u2022\u2022\u2022")[0].assertIsNotFocused()
    }

    @Test
    fun playlistScreenRestoresTheExactRepeatedEntry() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        installPlaylist(listOf("A", "B", "A"))
        val player = PlayerConnection(app) { app.container.auth.session }
        var pushed by mutableStateOf(false)
        val runtime = FocusRuntime()
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    Box {
                        CoordinatedFocusScope("playlist", ScopeKind.Destination, active = !pushed) {
                            CompositionLocalProvider(LocalDestinationActive provides !pushed) {
                                CollectionScreen(
                                    app = app,
                                    collection = Playlist(id = "p", name = "Mix"),
                                    player = player,
                                    onBack = {}
                                )
                            }
                        }
                        if (pushed) {
                            androidx.activity.compose.BackHandler { pushed = false }
                            CoordinatedFocusScope("pushed", ScopeKind.Destination) {
                                androidx.tv.material3.Button(onClick = {}) {
                                    androidx.tv.material3.Text("Pushed")
                                }
                            }
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Song A").fetchSemanticsNodes().size == 2 }

        // First "Song A" entry; the third row repeats its track id.
        val firstA = compose.onAllNodesWithText("Song A")[0]
        firstA.performSemanticsAction(SemanticsActions.RequestFocus)
        firstA.assertIsFocused()

        // The picker hands focus back to that entry...
        firstA.performKeyInput { keyDown(Key.DirectionCenter) }
        compose.mainClock.advanceTimeBy(600)
        firstA.performKeyInput { keyUp(Key.DirectionCenter) }
        openPickerThenPressBack()
        compose.onAllNodesWithText("Song A")[0].assertIsFocused()
        compose.onAllNodesWithText("Song A")[1].assertIsNotFocused()

        // ...and so does BACK-restore after focus has left the list.
        compose.runOnIdle { pushed = true }
        compose.onNodeWithText("Pushed").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onAllNodesWithText("Song A")[0].assertIsNotFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        compose.onAllNodesWithText("Song A")[0].assertIsFocused()
        compose.onAllNodesWithText("Song A")[1].assertIsNotFocused()
        compose.runOnIdle { runtime.close() }
    }

    @Test
    fun playlistScreenRemovesTheClickedRepeatedEntry() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val removals = installPlaylist(listOf("A", "B", "A", "C", "A"))
        val player = PlayerConnection(app) { app.container.auth.session }
        compose.setContent {
            AuraTheme {
                Box {
                    CollectionScreen(
                        app = app,
                        collection = Playlist(id = "p", name = "Mix"),
                        player = player,
                        onBack = {}
                    )
                    ContextMenuHosts(app)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Song A").fetchSemanticsNodes().size == 3 }

        // Middle copy of A: row 3, second occurrence.
        val middleA = compose.onAllNodesWithText("Song A")[1]
        middleA.performSemanticsAction(SemanticsActions.RequestFocus)
        middleA.performKeyInput { keyDown(Key.DirectionCenter) }
        compose.mainClock.advanceTimeBy(600)
        middleA.performKeyInput { keyUp(Key.DirectionCenter) }
        compose.onNodeWithText("Remove from playlist").performSemanticsAction(SemanticsActions.OnClick)

        compose.waitUntil(5_000) { removals.isNotEmpty() }
        assertEquals(listOf(Triple("p", "A", 1)), removals.toList())
    }

    @Test
    fun entryOccurrencesCountEarlierCopiesOfTheSameTrack() {
        val tracks = listOf("A", "B", "A", "C", "A", "B").map { Fixtures.domainTrack(it) }
        assertEquals(listOf(0, 0, 1, 0, 2, 1), entryOccurrences(tracks).toList())
    }

    @Test
    fun playlistRefreshKeepsMovedOpenerAndRemovalFocusesItsNeighbor() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val ids = CopyOnWriteArrayList(listOf("A", "B", "C", "D"))
        installPlaylist(ids) { id, _ -> ids.remove(id) }
        val player = PlayerConnection(app) { app.container.auth.session }
        val runtime = FocusRuntime()
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            Box {
                                CollectionScreen(app, Playlist(id = "p", name = "Mix"), player, onBack = {})
                                ContextMenuHosts(app)
                            }
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            val song = compose.onNodeWithText("Song C")
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Song C").fetchSemanticsNodes().isNotEmpty()
            }
            song.performSemanticsAction(SemanticsActions.RequestFocus)
            compose.runOnIdle {
                val mutations = app.container.mutations
                val token = mutations.beginPlaylistEdit("p")
                ids.remove("C")
                ids.add(1, "C")
                mutations.finishPlaylistEdit("p", token, PlaylistEditOutcome.SUCCESS)
            }
            compose.waitUntil(5_000) {
                val b = compose.onNodeWithText("Song B").fetchSemanticsNode().boundsInRoot
                song.fetchSemanticsNode().boundsInRoot.top < b.top
            }
            song.assertIsFocused()

            song.performKeyInput { pressKey(Key.Menu) }
            compose.onNodeWithText("Remove from playlist").performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Song C").fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText("Song B").assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    /** Installs a source serving [ids] as playlist "p"; returns recorded (playlist, track, occurrence) removals. */
    private fun installPlaylist(
        ids: List<String>,
        onRemove: (String, Int) -> Unit = { _, _ -> }
    ): MutableList<Triple<String, String, Int>> {
        val removals = CopyOnWriteArrayList<Triple<String, String, Int>>()
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override val id = "repeated-entry-focus-test"
            override val supportsLocalIndex = false
            override val usesRepositoryBrowse = false
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) = ItemsResponse()
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) {}
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun albumBio(itemId: String): String? = null
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
            override suspend fun playlistItems(playlistId: String) = ids.map {
                JellyfinItem(id = it, name = "Song $it", type = "Audio", playlistItemId = it)
            }
            override suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) {
                removals.add(Triple(playlistId, itemId, occurrence))
                onRemove(itemId, occurrence)
            }
        })
        return removals
    }

    private val secondEntryRequester = FocusRequester()

    @Test
    fun pickerRetryKeepsFocusDuringLoadingAndAfterRecovery() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        val base = requireNotNull(MusicSources.current)
        val retryResult = CompletableDeferred<ItemsResponse>()
        var requests = 0
        MusicSources.install(object : MusicSource by base {
            override val id = "picker-retry-focus-test"
            override val supportsLocalIndex = false
            override val usesRepositoryBrowse = false

            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                if (requests++ == 0) error("Offline")
                return retryResult.await()
            }
        })
        compose.setContent {
            AuraTheme { ContextMenuHosts(app) }
        }
        compose.runOnIdle { app.container.contextMenu.openPicker(listOf(Fixtures.domainTrack("Song"))) }
        val newPlaylist = compose.onNodeWithText("New playlist…")
        newPlaylist.assertIsFocused()
        newPlaylist.performKeyInput { pressKey(Key.DirectionDown) }
        val retry = compose.onNodeWithText("Retry")
        retry.assertIsFocused()
        retry.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Loading playlists…").assertExists()
        newPlaylist.assertIsFocused()
        retryResult.complete(ItemsResponse())
        compose.onNodeWithText("No playlists yet — create one above").assertExists()
        newPlaylist.assertIsFocused()
    }

    @Test
    fun pickerFormAndRetryHandleVerticalKeysAndBackToInvoker() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse =
                error("Offline")
        })
        compose.setContent {
            AuraTheme {
                val invoker = remember { FocusRequester() }
                Box {
                    Button(
                        onClick = { app.container.contextMenu.openPicker(listOf(Fixtures.domainTrack("Song")), invoker) },
                        modifier = Modifier.focusRequester(invoker)
                    ) { Text("Overflow") }
                    ContextMenuHosts(app)
                }
            }
        }
        val invoker = compose.onNodeWithText("Overflow")
        val newPlaylist = compose.onNodeWithText("New playlist…")
        val retry = compose.onNodeWithText("Retry")
        val close = compose.onNodeWithText("Close")
        val name = compose.onNode(hasSetTextAction())
        val create = compose.onNodeWithText("Create")
        val cancel = compose.onNodeWithText("Cancel")
        fun key(key: Key) = compose.onNode(isFocused()).performKeyInput { pressKey(key) }
        fun open() {
            invoker.requestFocus()
            key(Key.DirectionCenter)
            newPlaylist.assertIsFocused()
        }
        fun enterForm() {
            key(Key.DirectionCenter)
            name.assertIsFocused().performTextInput("Road trip")
            key(Key.DirectionDown)
            create.assertIsFocused()
        }
        fun back() {
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            invoker.assertIsFocused()
            newPlaylist.assertDoesNotExist()
        }
        open()
        key(Key.DirectionUp); newPlaylist.assertIsFocused()
        back()
        open()
        key(Key.DirectionDown); retry.assertIsFocused()
        key(Key.DirectionUp); newPlaylist.assertIsFocused()
        key(Key.DirectionDown); retry.assertIsFocused()
        key(Key.DirectionDown); close.assertIsFocused()
        key(Key.DirectionUp); retry.assertIsFocused()
        back()
        open()
        enterForm()
        key(Key.DirectionUp); name.assertIsFocused()
        key(Key.DirectionDown); create.assertIsFocused()
        key(Key.DirectionDown); retry.assertIsFocused()
        create.requestFocus()
        back()
        open()
        enterForm()
        key(Key.DirectionRight); cancel.assertIsFocused()
        key(Key.DirectionUp); name.assertIsFocused()
        key(Key.DirectionDown); create.assertIsFocused()
        key(Key.DirectionRight); cancel.assertIsFocused()
        key(Key.DirectionDown); retry.assertIsFocused()
        cancel.requestFocus()
        back()
    }

    /** Playlist order A, B, A rendered under the real AppRoot overlay host. */
    private fun setUpPlaylistAba() {
        // The picker renders only while signed in.
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { app.container.auth.session }
        val a = Fixtures.domainTrack("Song A")
        val tracks = listOf(a, Fixtures.domainTrack("Song B"), a)
        compose.setContent {
            AuraTheme {
                val scope = rememberCoroutineScope()
                Box {
                    Column {
                        tracks.forEachIndexed { i, track ->
                            val occurrence = tracks.take(i).count { it.id == track.id }
                            TrackRow(
                                index = i + 1,
                                track = track,
                                isCurrent = false,
                                onClick = {},
                                contentModifier = if (i == 2) Modifier.focusRequester(secondEntryRequester) else Modifier,
                                menuInvoker = secondEntryRequester.takeIf { i == 2 },
                                favorite = false,
                                onToggleFavorite = {},
                                focusId = trackRowFocusId(track.id, occurrence),
                                onLongPress = {
                                    app.container.contextMenu.open(
                                        ContextMenus.forTrack(app, player, scope, track, null, null)
                                    )
                                }
                            )
                        }
                    }
                    ContextMenuHosts(app)
                }
            }
        }
    }

    private fun openPickerThenPressBack() {
        compose.onNodeWithText("Add to playlist").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        // The picker traps focus while open.
        compose.onNodeWithText("New playlist\u2026").assertIsFocused()
        compose.onNodeWithText("New playlist\u2026").performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("New playlist\u2026").assertIsFocused()

        // BACK goes through the picker's own BackHandler.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("New playlist\u2026").assertDoesNotExist()
    }
}
