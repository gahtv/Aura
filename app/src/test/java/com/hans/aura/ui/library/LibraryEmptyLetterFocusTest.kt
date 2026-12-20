package com.hans.aura.ui.library

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.data.UserData
import com.hans.aura.data.toDomainItems
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
        MusicSources.reset()
        app.container.auth.clear()
        app.container.session.pagedLibrary.clear()
    }

    @Test
    fun emptyLetterKeepsFocusOnStripAndAnotherLetterCanReachGrid() {
        val session = Session("http://localhost:1", "az-test", "Test", "token", "device")
        app.container.auth.installSession(session)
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
        app.container.auth.installSession(session)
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

    @Test fun albumLettersCanAllBeSelectedWhenEmpty() = emptyLetters("Albums")

    @Test fun artistLettersCanAllBeSelectedWhenEmpty() = emptyLetters("Artists")

    private fun emptyLetters(kind: String) {
        val session = startPlayer()
        val key = "lib_${kind.lowercase()}:${session.userId}:SortName:false"
        val letters = listOf("#") + ('A'..'Z').map(Char::toString)
        app.container.session.pagedLibrary.put(key, emptyList(), total = 0)
        letters.forEach {
            app.container.session.pagedLibrary.put("$key:az_$it", emptyList(), total = 0)
        }
        showLibrary(kind)
        compose.onNodeWithText("A–Z").performSemanticsAction(SemanticsActions.RequestFocus)
        press("A–Z", Key.DirectionCenter)
        var previous = "All"
        letters.forEach { letter ->
            moveFrom(previous, KeyEvent.KEYCODE_DPAD_RIGHT)
            press(letter, Key.DirectionCenter)
            compose.onNodeWithText("A–Z · $letter").assertExists()
            compose.onNodeWithText(letter).assertIsFocused()
            moveFrom(letter, KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithText(letter).assertIsFocused()
            previous = letter
        }
        moveFrom("Z", KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Z").assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("A–Z · Z").assertIsFocused()
    }

    @Test fun albumsToolbar() = toolbar("Albums", listOf(
        "Only Atmos", "Title", "Album artist", "Date added", "Length", "Most played", "Random", "A–Z"
    ))

    @Test fun artistsToolbar() = toolbar("Artists", listOf("Title", "Date added", "Most played", "Random", "A–Z"))

    @Test fun tracksToolbar() = toolbar("Tracks", listOf(
        "Only Atmos", "Title", "Album", "Album artist", "Date added", "Length", "Most played", "Random"
    ))

    @Test fun playlistsToolbar() = toolbar("Playlists", listOf("Title", "Date added", "Random", "New smart playlist"))

    @Test fun likedToolbar() = toolbar("Tracks", listOf(
        "Only Atmos", "Title", "Album", "Album artist", "Date added", "Length", "Most played", "Random"
    ), liked = true)

    private fun toolbar(kind: String, labels: List<String>, liked: Boolean = false) {
        val session = startPlayer()
        val key = if (liked) "liked" else kind.lowercase()
        app.container.session.pagedLibrary.put("lib_$key:${session.userId}:SortName:false", emptyList(), total = 0)
        val switched = mutableListOf<Screen>()
        var rail = 0
        showLibrary(kind, liked, switched::add)
        compose.runOnIdle { runtime.openRail = { rail++ } }
        fun pill(label: String) = if (label == "Only Atmos") compose.onNodeWithContentDescription(label)
            else compose.onNodeWithText(label)
        if (!liked) {
            val tabs = listOf("Albums", "Artists", "Tracks", "Playlists")
            compose.onNodeWithText(tabs.first()).performSemanticsAction(SemanticsActions.RequestFocus)
            tabs.forEachIndexed { index, tab ->
                press(tab, Key.DirectionCenter)
                moveFrom(tab, KeyEvent.KEYCODE_DPAD_UP)
                moveFrom(tab, KeyEvent.KEYCODE_DPAD_DOWN)
                pill(labels[index.coerceAtMost(labels.lastIndex)]).assertIsFocused()
                move(KeyEvent.KEYCODE_DPAD_UP)
                compose.onNodeWithText(tabs[index.coerceAtMost(labels.lastIndex)]).assertIsFocused()
                if (index > labels.lastIndex) {
                    compose.onNodeWithText(tab).performSemanticsAction(SemanticsActions.RequestFocus)
                }
                moveFrom(tab, KeyEvent.KEYCODE_DPAD_RIGHT)
            }
            compose.onNodeWithText(tabs.last()).assertIsFocused()
            assertEquals(listOf(Screen.Albums, Screen.Artists, Screen.Tracks, Screen.Playlists), switched)
        }
        pill(labels.first()).performSemanticsAction(SemanticsActions.RequestFocus)
        move(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(1, rail)
        labels.forEachIndexed { index, label ->
            pill(label).assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            pill(label).assertIsFocused()
            if (index > 0) {
                move(KeyEvent.KEYCODE_DPAD_LEFT)
                pill(labels[index - 1]).assertIsFocused()
                move(KeyEvent.KEYCODE_DPAD_RIGHT)
            }
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        pill(labels.last()).assertIsFocused()
        assertEquals(1, rail)
    }

    private fun startPlayer(serverUrl: String = "http://localhost:1"): Session {
        app.container.atmosFilter.setEnabled(false)
        val session = Session(serverUrl, "focus-test", "Test", "token", "device")
        app.container.auth.installSession(session)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        return session
    }

    @Test
    fun albumGridKeepsItsEdgesAcrossPageSixty() {
        val offsets = showPagedLibrary("Albums", "MusicAlbum", "Record")
        var rail = 0
        compose.runOnIdle { runtime.openRail = { rail++ } }
        compose.onNodeWithText("Record 1").assertIsFocused()
        moveFrom("Record 1", KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(1, rail)
        repeat(4) { move(KeyEvent.KEYCODE_DPAD_RIGHT) }
        moveFrom("Record 5", KeyEvent.KEYCODE_DPAD_RIGHT)
        scrollToBoundary("Record 55", 54)
        moveFrom("Record 55", KeyEvent.KEYCODE_DPAD_DOWN)
        moveFrom("Record 60", KeyEvent.KEYCODE_DPAD_RIGHT)
        scrollToBoundary("Record 60", 59)
        moveFrom("Record 60", KeyEvent.KEYCODE_DPAD_DOWN)
        moveFrom("Record 62", KeyEvent.KEYCODE_DPAD_DOWN)
        moveFrom("Record 62", KeyEvent.KEYCODE_DPAD_RIGHT)
        moveFrom("Record 62", KeyEvent.KEYCODE_DPAD_LEFT)
        moveFrom("Record 61", KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(2, rail)
        moveFrom("Record 61", KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Record 56").assertIsFocused()
        assertEquals(listOf(60), offsets)
    }

    @Test
    fun trackOverflowColumnSurvivesThePageBoundaryAndBottomEdge() {
        val offsets = showPagedLibrary("Tracks", "Audio", "Song")
        scrollToBoundary("Song 59", 58)
        moveFrom("Song 59", KeyEvent.KEYCODE_DPAD_RIGHT)
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        fun assertOverflowAt(row: Int) {
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            compose.onAllNodesWithContentDescription("Add to favorites").filter(isFocused())[0].assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            moveFrom("Song $row", KeyEvent.KEYCODE_DPAD_RIGHT)
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
        }
        assertOverflowAt(60)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        assertOverflowAt(61)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        assertOverflowAt(62)
        assertEquals(listOf(60), offsets)
    }

    private fun scrollToBoundary(label: String, index: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.RequestFocus)
    }

    private fun showPagedLibrary(kind: String, type: String, title: String): List<Int> {
        compose.mainClock.autoAdvance = false
        val session = startPlayer()
        val items = List(62) { JellyfinItem(id = "item-$it", name = "$title ${it + 1}", type = type) }
        app.container.session.pagedLibrary.put(
            "lib_${kind.lowercase()}:${session.userId}:SortName:false", items.take(60), total = items.size
        )
        val base = requireNotNull(MusicSources.current)
        val offsets = mutableListOf<Int>()
        MusicSources.install(object : MusicSource by base {
            override suspend fun atmosAlbumIds() = emptySet<String>()
            override suspend fun libraryPage(
                key: String, kind: String, sortBy: String, desc: Boolean, likedOnly: Boolean,
                atmos: Boolean, letter: String?, startIndex: Int, limit: Int, replace: Boolean,
                valid: () -> Boolean
            ): MediaPage<MediaItem> {
                offsets += startIndex
                val end = (startIndex + limit).coerceAtMost(items.size)
                app.container.session.pagedLibrary.put(key, items.take(end), total = items.size)
                return MediaPage(items.take(end).toDomainItems(), items.size)
            }
        })
        showLibrary(kind)
        compose.mainClock.advanceTimeBy(600)
        return offsets
    }

    @Test
    fun likedFavoriteAndOverflowRespondToDpadCenter() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setBody(
                        if (request.method == "DELETE") """{"IsFavorite":false}""" else """{"Items":[]}"""
                    )
            }
            val session = startPlayer(server.url("/").toString())
            val track = JellyfinItem(id = "liked-id", name = "Liked song", type = "Audio",
                userData = UserData(isFavorite = true))
            app.container.session.pagedLibrary.put("lib_liked:${session.userId}:SortName:false", listOf(track), total = 1)
            showLibrary("Tracks", liked = true)
            moveFrom("Liked song", KeyEvent.KEYCODE_DPAD_RIGHT)
            val favorite = compose.onNodeWithContentDescription("Remove from favorites")
            favorite.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            val request = generateSequence { server.takeRequest(1, TimeUnit.SECONDS) }
                .take(10).firstOrNull { it.method == "DELETE" }
            assertEquals("DELETE", request?.method)
            assertTrue(request?.path.orEmpty().contains("FavoriteItems/liked-id"))
            compose.onNodeWithContentDescription("Add to favorites").assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            press("•••", Key.DirectionCenter)
            compose.onNodeWithText("Play next").assertIsDisplayed()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("•••").assertIsFocused()
        }
    }

    @Test
    fun trackRowArrowsKeepTheirActionColumnAndOnlyLeftAtContentEdgeOpensRail() {
        val session = Session("http://localhost:1", "track-focus", "Test", "token", "device")
        app.container.auth.installSession(session)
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
        if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeBy(400)
    }

    private fun showLibrary(kind: String, liked: Boolean = false, onSwitch: (Screen) -> Unit = {}) {
        compose.setContent {
            AuraTheme {
                Box {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(kind, ScopeKind.Destination) {
                            LibraryScreen(
                                app, kind, player, onOpenCollection = {}, onOpenArtist = {},
                                onSwitchCategory = onSwitch, likedOnly = liked
                            )
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }
}
