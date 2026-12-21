package com.hans.aura.ui

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.model.MediaItem
import com.hans.aura.model.MediaPage
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.genres.GenreScreen
import com.hans.aura.ui.genres.GenresScreen
import com.hans.aura.ui.library.LibraryScreen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import com.hans.aura.playback.PlaybackService
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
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
class BrowseStateFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app: AuraApp get() = ApplicationProvider.getApplicationContext()
    private val runtime = FocusRuntime()
    private lateinit var player: PlayerConnection
    private val initial = CompletableDeferred<Unit>()
    private val attempts = AtomicInteger()

    @After
    fun close() {
        compose.runOnIdle { runtime.close() }
        if (::player.isInitialized) player.disconnect()
        MusicSources.reset()
        app.container.auth.clear()
    }

    @Test
    fun libraryLoadingAndEmptyKeepToolbarReachableAndRetryWorksWithCenter() {
        installSource()
        render { LibraryScreen(app, "Albums", player, onOpenCollection = {}, onOpenArtist = {}) }
        compose.onNodeWithContentDescription("Loading library").assertIsDisplayed()
        move("Albums", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithContentDescription("Only Atmos").assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        move("Title", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Title").assertIsFocused()

        failInitialLoad()
        move("Title", KeyEvent.KEYCODE_DPAD_DOWN)
        center("Retry")
        waitFor("Nothing here")
        assertEquals(2, attempts.get())
        compose.onNodeWithText("Title").performSemanticsAction(SemanticsActions.RequestFocus)
        move("Title", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Title").assertIsFocused()
    }

    @Test
    fun genresIndexCanReachRetryAndReturnsToBackWhenResultIsEmpty() {
        installSource()
        render { GenresScreen(app, onBack = {}, onOpenGenre = {}) }
        compose.onNodeWithText("Loading…").assertIsDisplayed()
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Back").assertIsFocused()
        failInitialLoad()
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        move("Retry", KeyEvent.KEYCODE_DPAD_RIGHT)
        center("Retry")
        waitFor("No genres")
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Back").assertIsFocused()
        assertEquals(2, attempts.get())
    }

    @Test
    fun genreDetailCanMoveBetweenHeadersAndRetryIntoFallbackTracks() {
        installSource(tracks = listOf(JellyfinItem("fallback", "Fallback song", type = "Audio")))
        render { GenreScreen(app, player, "Jazz", onBack = {}, onOpenCollection = {}) }
        compose.onNodeWithText("Loading…").assertIsDisplayed()
        move("Play genre radio", KeyEvent.KEYCODE_DPAD_DOWN)
        move("Play genre radio", KeyEvent.KEYCODE_DPAD_RIGHT)
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Back").assertIsFocused()
        failInitialLoad()
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        move("Retry", KeyEvent.KEYCODE_DPAD_UP)
        move("Play genre radio", KeyEvent.KEYCODE_DPAD_DOWN)
        center("Retry")
        waitFor("Fallback song")
        move("Play genre radio", KeyEvent.KEYCODE_DPAD_DOWN)
        move("Fallback song", KeyEvent.KEYCODE_DPAD_RIGHT)
        move("Fallback song", KeyEvent.KEYCODE_DPAD_DOWN)
        move("Fallback song", KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Play genre radio").assertIsFocused()
        assertEquals(2, attempts.get())
    }

    @Test
    fun emptyGenreDetailKeepsRadioAndBackReachable() {
        installSource()
        initial.complete(Unit)
        var backs = 0
        render { GenreScreen(app, player, "Jazz", onBack = { backs++ }, onOpenCollection = {}) }
        waitFor("No albums or tracks")
        move("Play genre radio", KeyEvent.KEYCODE_DPAD_RIGHT)
        move("Back", KeyEvent.KEYCODE_DPAD_DOWN)
        center("Back")
        assertEquals(1, backs)
        move("Back", KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithText("Play genre radio").assertIsFocused()
    }

    private fun installSource(tracks: List<JellyfinItem> = emptyList()) {
        val session = Session("http://localhost:1", "browse-states", "Test", "token", "device")
        app.container.auth.installSession(session)
        app.container.atmosFilter.setEnabled(false)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) = Unit
            override suspend fun cachedLibraryPage(key: String, sortBy: String): MediaPage<MediaItem>? = null
            override suspend fun atmosAlbumIds() = emptySet<String>()

            override suspend fun libraryPage(
                key: String, kind: String, sortBy: String, desc: Boolean, likedOnly: Boolean,
                atmos: Boolean, letter: String?, startIndex: Int, limit: Int, replace: Boolean,
                valid: () -> Boolean
            ): MediaPage<MediaItem> {
                firstLoad()
                return MediaPage(emptyList(), 0)
            }

            override suspend fun genres(): List<JellyfinItem> {
                firstLoad()
                return emptyList()
            }

            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                if (query.includeItemTypes == "MusicAlbum") firstLoad()
                return if (query.includeItemTypes == "Audio") ItemsResponse(items = tracks) else ItemsResponse()
            }
        })
    }

    private suspend fun firstLoad() {
        if (attempts.incrementAndGet() == 1) initial.await()
    }

    private fun failInitialLoad() {
        initial.completeExceptionally(IOException("Fixture unavailable"))
        waitFor("Retry")
    }

    private fun render(content: @Composable () -> Unit) {
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    CoordinatedFocusScope(Unit, ScopeKind.Destination, content = content)
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }

    private fun waitFor(text: String) = compose.waitUntil(timeoutMillis = 5_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun center(text: String) =
        compose.onNodeWithText(text).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }

    private fun move(text: String, code: Int) {
        compose.onNodeWithText(text).assertIsFocused()
        move(code)
    }

    private fun move(code: Int) = compose.runOnIdle {
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
    }
}
