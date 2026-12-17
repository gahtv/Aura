package com.hans.aura.ui.collection

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Playlist
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class DetailFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private lateinit var frameClock: MonotonicFrameClock
    private val runtime = FocusRuntime(
        uptimeMillis = { compose.mainClock.currentTime },
        awaitHandoffFrame = { frameClock.withFrameNanos {} }
    )
    private val tracks = (1..26).map { i ->
        JellyfinItem(id = "track-$i", name = "Song $i", type = "Audio", trackNumber = i, discNumber = if (i <= 13) 1 else 2)
    }
    private val albums = (1..5).map { i -> JellyfinItem(id = "album-$i", name = "Album $i", type = "MusicAlbum") }
    private val pushed = mutableStateOf(false)
    private var albumTracks: suspend () -> List<JellyfinItem> = { tracks }
    private var playlistTracks: suspend () -> List<JellyfinItem> = { tracks.take(3) }
    private var biography: String? = null
    private var systemBacks = 0
    private var artistAlbums: suspend () -> List<JellyfinItem> = { albums }
    private var similarArtists: suspend () -> List<JellyfinItem> = {
        listOf(JellyfinItem(id = "similar", name = "Similar Band", type = "MusicArtist"))
    }
    private var removePlaylistTrack: suspend (String, Int) -> Unit = { _, _ -> }

    @Before
    fun setUp() {
        app.jellyfin.auth.installSession(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) {}
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun albumBio(itemId: String): String? = biography
            override suspend fun artistBio(artistId: String): String? = biography
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) =
                ItemsResponse(items = if (query.parentId == "album") albumTracks() else emptyList())
            override suspend fun playlistItems(playlistId: String) = playlistTracks()
            override suspend fun removeFromPlaylist(playlistId: String, itemId: String, occurrence: Int) =
                removePlaylistTrack(itemId, occurrence)
            override suspend fun artistAlbums(artistId: String, limit: Int) = artistAlbums()
            override suspend fun artistTopTracks(artistId: String, limit: Int) = tracks
            override suspend fun similarArtists(artistId: String, limit: Int) =
                similarArtists()
            override suspend fun atmosAlbumIds() = emptySet<String>()
        })
    }

    @After
    fun tearDown() {
        compose.runOnIdle { runtime.close() }
        ContextMenuHost.close()
        MusicSources.reset()
        app.jellyfin.auth.clear()
    }

    @Test
    fun albumReentersAtFirstPlayableRowAfterScrollingAndSkipsDiscHeaders() {
        show { CollectionScreen(app, Album("album", "Record"), it, {}) }
        focus("Play")
        compose.waitUntil(5_000) { node("Song 1").isDisplayed() }
        right(); focus("Shuffle")
        right(); focus("Radio")
        right(); focus("Song 1")
        up(); focus("Song 1")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        node("Song 13").requestFocus()
        focus("Song 13")
        down(); focus("Song 14")
        up(); focus("Song 13")
        left(); focus("Play")
        right(); focus("Shuffle")
        right(); focus("Radio")
        right()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Song 1") and isFocused()).fetchSemanticsNodes().isNotEmpty()
        }
        focus("Song 1")
        noRail()
    }

    @Test
    fun playlistOverflowRestoresFromMenuAndPushedDestination() {
        show { CollectionScreen(app, Playlist("playlist", "Mix"), it, {}) }
        compose.waitUntil(5_000) { node("Song 2").isDisplayed() }
        right(); right(); focus("Song 1")
        down(); focus("Song 2")
        right(); assertKey("track:track-2/overflow")
        val more = compose.onNode(hasText("•••") and isFocused())
        more.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        more.assertIsFocused()
        right(); assertKey("track:track-2/remove")
        down(); assertKey("track:track-3/remove")
        right(); assertKey("track:track-3/remove")
        left(); assertKey("track:track-3/overflow")
        compose.runOnIdle { pushed.value = true }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertKey("track:track-3/overflow")
        left(); focus("Song 3")
        down(); focus("Song 3")
        noRail()
    }

    @Test
    fun removingFocusedPlaylistEntrySelectsNextThenPreviousThenPlay() {
        val entries = java.util.concurrent.atomic.AtomicReference(tracks.take(3))
        playlistTracks = { entries.get() }
        removePlaylistTrack = { id, _ -> entries.updateAndGet { rows -> rows.filterNot { it.id == id } } }
        show { CollectionScreen(app, Playlist("playlist", "Mix"), it, {}) }
        compose.waitUntil(5_000) { node("Song 2").isDisplayed() }
        right(); right(); focus("Song 1")
        down(); focus("Song 2")

        removeFocusedRow()
        awaitFocus("Song 3")
        node("Song 2").assertDoesNotExist()

        removeFocusedRow()
        awaitFocus("Song 1")
        node("Song 3").assertDoesNotExist()

        removeFocusedRow()
        awaitFocus("Play")
        node("Song 1").assertDoesNotExist()
        noRail()
    }

    @Test
    fun artistGridAndTrackTabOwnTheirEdgesAndRestoreCardAfterBack() {
        show {
            ArtistScreen(app, Artist("artist", "Band"), it, {}, onOpenCollection = { pushed.value = true })
        }
        compose.waitUntil(5_000) { node("Album 1").isDisplayed() }
        focus("Album 1")
        right(); focus("Album 2")
        right(); focus("Album 3")
        right(); focus("Album 3")
        down(); focus("Album 5")
        up(); focus("Album 2")
        node("Album 2").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        focus("Album 2")
        up(); focus("Discography")
        right(); focus("Popular")
        node("Popular").performKeyInput { pressKey(Key.DirectionCenter) }
        down(); focus("Song 1")
        right(); assertKey("track:track-1/overflow")
        up(); focus("Popular")
        right(); focus("Similar Artists")
        node("Similar Artists").performKeyInput { pressKey(Key.DirectionCenter) }
        down(); focus("Similar Band")
        noRail()
    }

    @Test
    fun loadingAndEmptyPlaylistStayInHeaderAndErrorOffersRetryOrBack() {
        val loaded = CompletableDeferred<List<JellyfinItem>>()
        playlistTracks = { loaded.await() }
        show { CollectionScreen(app, Playlist("playlist", "Mix"), it, {}) }
        focus("Play")
        right(); right(); focus("Shuffle")
        loaded.complete(emptyList())
        compose.waitUntil(5_000) { compose.onNodeWithText("Empty").isDisplayed() }
        right(); focus("Shuffle")
        down(); focus("Back")
        right(); focus("Back")
        noRail()
    }

    @Test
    fun albumErrorOffersRetryAndBackAndRecoversWhenRetryDisappears() {
        val loaded = CompletableDeferred<List<JellyfinItem>>()
        albumTracks = { loaded.await() }
        show { CollectionScreen(app, Album("album", "Record"), it, {}) }
        focus("Play")
        loaded.completeExceptionally(IllegalStateException("fixture error"))
        compose.waitUntil(5_000) { node("Retry").isDisplayed() }
        focus("Retry")
        left(); focus("Back")
        right(); focus("Retry")
        albumTracks = { tracks.take(1) }
        node("Retry").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5_000) { node("Song 1").isDisplayed() }
        focus("Play")
        noRail()
    }

    @Test
    fun albumHeaderOwnsAllDirectionsAndActivationWhileTracksAreLoading() {
        val pending = CompletableDeferred<List<JellyfinItem>>()
        albumTracks = { pending.await() }
        biography = "Biography"
        var exits = 0
        show(onBack = { systemBacks++ }) { CollectionScreen(app, Album("album", "Record"), it, { exits++ }) }
        focus("Play")
        compose.waitUntil(5_000) { node("More").isDisplayed() }
        loadingEdges("Play", "More", "Back", "rail", "Shuffle")
        loadingEdges("Shuffle", "More", "Back", "Play", "Radio")
        loadingEdges("Radio", "More", "Back", "Shuffle", "Radio")
        loadingEdges("Back", "Radio", "Back", "Radio", "Back")
        loadingEdges("More", "More", "Play", "rail", "More")
        activate("Play"); focus("Play")
        activate("Shuffle"); focus("Shuffle")
        activate("Radio"); focus("Radio")
        activate("Back")
        assertEquals(1, exits)
        activate("More")
        assertKey("body")
        back()
        focus("More")
        node("Song 1").assertDoesNotExist()
        compose.onNodeWithText("Loading…").assertExists()
    }

    @Test
    fun playlistHeaderOwnsAllDirectionsAndActivationWhileTracksAreLoading() {
        val pending = CompletableDeferred<List<JellyfinItem>>()
        playlistTracks = { pending.await() }
        var exits = 0
        show(onBack = { systemBacks++ }) { CollectionScreen(app, Playlist("playlist", "Mix"), it, { exits++ }) }
        focus("Play")
        loadingEdges("Play", "Play", "Back", "rail", "Shuffle")
        loadingEdges("Shuffle", "Shuffle", "Back", "Play", "Shuffle")
        loadingEdges("Back", "Shuffle", "Back", "Shuffle", "Back")
        activate("Play"); focus("Play")
        activate("Shuffle"); focus("Shuffle")
        activate("Back")
        assertEquals(1, exits)
        node("Song 1").assertDoesNotExist()
        compose.onNodeWithText("Loading…").assertExists()
    }

    @Test
    fun artistHeaderOwnsAllDirectionsAndActivationWhileSectionsAreLoading() {
        val pending = CompletableDeferred<List<JellyfinItem>>()
        similarArtists = { pending.await() }
        biography = "Biography"
        var exits = 0
        show(onBack = { systemBacks++ }) {
            ArtistScreen(app, Artist("artist", "Band"), it, { exits++ }, {})
        }
        focus("Radio")
        compose.waitUntil(5_000) { node("More").isDisplayed() }
        loadingEdges("Radio", "More", "Back", "rail", "Only Atmos")
        loadingEdges("Only Atmos", "More", "Back", "Radio", "Discography")
        loadingEdges("Back", "Only Atmos", "Back", "Only Atmos", "Discography")
        loadingEdges("More", "More", "Radio", "rail", "Discography")
        loadingEdges("Discography", "Discography", "Discography", "Radio", "Discography")
        activate("Radio"); focus("Radio")
        activate("Only Atmos"); header("Only Atmos").assertIsSelected()
        activate("Back")
        assertEquals(1, exits)
        activate("Discography"); node("Discography").assertIsSelected()
        activate("More")
        assertKey("body")
        back()
        focus("More")
        node("Album 1").assertDoesNotExist()
        node("Popular").assertDoesNotExist()
    }

    @Test
    fun artistRetryStaysOnDownAndBackReturnsToCaller() {
        artistAlbums = { error("Offline") }
        similarArtists = { emptyList() }
        val inDetail = mutableStateOf(true)
        show {
            if (inDetail.value) {
                BackHandler { inDetail.value = false }
                ArtistScreen(app, Artist("artist", "Band"), it, {}, {})
            } else Text("Caller")
        }
        awaitFocus("Retry")
        down(); focus("Retry")
        back()
        compose.onNodeWithText("Caller").assertExists()
        node("Retry").assertDoesNotExist()
    }

    @Test
    fun discographyOkSelectsTabAndBackRestoresExactFirstAndSimilarCards() {
        var opened = ""
        show {
            ArtistScreen(app, Artist("artist", "Band"), it, {},
                onOpenCollection = { opened = it.id; pushed.value = true },
                onOpenArtist = { opened = it.id; pushed.value = true })
        }
        awaitFocus("Album 1")
        up(); right(); activate("Popular")
        node("Popular").assertIsSelected()
        left(); activate("Discography")
        node("Discography").assertIsSelected()
        down(); focus("Album 1")
        activate("Album 1")
        assertEquals("album-1", opened)
        back(); focus("Album 1")
        up(); right(); right(); activate("Similar Artists")
        down(); focus("Similar Band")
        activate("Similar Band")
        assertEquals("similar", opened)
        back(); focus("Similar Band")
    }

    private fun show(onBack: (() -> Unit)? = null, content: @Composable (PlayerConnection) -> Unit) {
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        compose.setContent {
            frameClock = checkNotNull(rememberCoroutineScope().coroutineContext[MonotonicFrameClock])
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    NavigationRailLayout(true, RailDestination.Home, null, onSelect = {}) {
                        if (onBack != null) BackHandler(onBack = onBack)
                        CoordinatedFocusScope("detail", ScopeKind.Destination, active = !pushed.value) {
                            CompositionLocalProvider(LocalDestinationActive provides !pushed.value) {
                                content(player)
                            }
                        }
                        if (pushed.value) {
                            BackHandler { pushed.value = false }
                            CoordinatedFocusScope("next", ScopeKind.Destination) {
                                Button(onClick = {}) { Text("Next") }
                            }
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }

    private fun node(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun header(label: String) =
        if (label == "Only Atmos") compose.onNodeWithContentDescription(label) else node(label)

    private fun activate(label: String) {
        header(label).requestFocus()
        header(label).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
    }

    private fun back() = compose.runOnIdle {
        runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)) { false }
        runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)) {
            compose.activity.onBackPressedDispatcher.onBackPressed()
            true
        }
    }

    private fun loadingEdges(from: String, upTo: String, downTo: String, leftTo: String, rightTo: String) {
        listOf(upTo to ::up, downTo to ::down, leftTo to ::left, rightTo to ::right).forEach { (to, key) ->
            header(from).requestFocus()
            header(from).assertIsFocused()
            key()
            if (to == "rail") {
                compose.onNodeWithContentDescription("Home").assertIsFocused()
                compose.onNodeWithContentDescription("Home").performKeyInput { pressKey(Key.DirectionRight) }
                header(from).assertIsFocused()
            } else header(to).assertIsFocused()
        }
        header(from).requestFocus()
        header(from).assertIsFocused()
        val before = compose.runOnIdle { systemBacks }
        back()
        compose.runOnIdle { assertEquals("BACK from $from", before + 1, systemBacks) }
        header(from).assertIsFocused()
    }
    private fun focus(text: String) { node(text).assertIsFocused() }
    private fun awaitFocus(text: String) = compose.waitUntil(5_000) {
        compose.onAllNodes(hasText(text) and hasClickAction() and isFocused()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun removeFocusedRow() {
        right(); right()
        compose.onNode(isFocused() and hasClickAction()).performKeyInput { pressKey(Key.DirectionCenter) }
    }
    private fun noRail() { compose.onNodeWithContentDescription("Home").assertIsNotFocused() }
    private fun assertKey(suffix: String) = compose.runOnIdle {
        assertEquals(suffix, runtime.actualTarget()?.key?.value?.substringAfter('/'))
    }

    private fun up() = move(KeyEvent.KEYCODE_DPAD_UP)
    private fun down() = move(KeyEvent.KEYCODE_DPAD_DOWN)
    private fun left() = move(KeyEvent.KEYCODE_DPAD_LEFT)
    private fun right() = move(KeyEvent.KEYCODE_DPAD_RIGHT)
    private fun move(code: Int) = compose.runOnIdle {
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
    }
}
