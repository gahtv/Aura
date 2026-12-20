package com.hans.aura.ui

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.MainActivity
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HardwareKeyboardTest {
    @get:Rule
    val compose = createEmptyComposeRule(ComposeUiTestConfig(inputMode = InputMode.Keyboard))

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val bio = "The full fixture biography can be scrolled."

    @Before
    fun setUp() {
        app.container.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override val hasPlayHistory = false
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override suspend fun item(itemId: String) = JellyfinItem(id = "bio-item", name = "Fixture", type = itemId)
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) = ItemsResponse()
            override suspend fun albumBio(itemId: String) = bio
            override suspend fun artistBio(artistId: String) = bio
            override suspend fun artistAlbums(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun artistTopTracks(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun similarArtists(artistId: String, limit: Int) = emptyList<JellyfinItem>()
            override suspend fun atmosAlbumIds() = emptySet<String>()
        })
    }

    @After
    fun tearDown() {
        MusicSources.reset()
        app.container.auth.clear()
    }

    @Test
    fun escapeClosesArtistBiographyAndRestoresMore() = assertBiographyEscape("MusicArtist")

    @Test
    fun escapeClosesAlbumBiographyAndRestoresMore() = assertBiographyEscape("MusicAlbum")

    @Test
    fun keyboardArrowsEditSearchAndNavigateWhileRemoteArrowsStillNavigate() {
        val intent = Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, "fixture")
        withActivity(intent) { activity ->
            val field = compose.onNode(hasSetTextAction())
            field.assertIsFocused()
            field.performTextInput("ab")
            press(activity, KeyEvent.KEYCODE_DPAD_LEFT)
            field.assertIsFocused()
            field.performTextInput("X")
            field.assertTextContains("aXb")

            press(activity, KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithText("Back").assertIsFocused()
            press(activity, KeyEvent.KEYCODE_DPAD_DOWN)
            field.assertIsFocused()
            press(activity, KeyEvent.KEYCODE_DPAD_RIGHT, InputDevice.SOURCE_DPAD)
            compose.onNodeWithText("Voice").assertIsFocused()
        }
    }

    private fun assertBiographyEscape(type: String) {
        withActivity(Intent(Intent.ACTION_VIEW, Uri.parse("aura://item/$type/$type"))) { activity ->
            val more = compose.onNodeWithText("More")
            val entryAction = if (type == "MusicArtist") "Radio" else "Play"
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodes(hasText("More")).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodes(hasText(entryAction) and isFocused()).fetchSemanticsNodes().isNotEmpty()
            }
            press(activity, KeyEvent.KEYCODE_DPAD_UP)
            more.assertIsFocused()
            press(activity, KeyEvent.KEYCODE_DPAD_CENTER)
            val dialog = compose.onNode(isFocused() and hasAnyDescendant(hasText(bio)))
            dialog.assertExists()

            press(activity, KeyEvent.KEYCODE_ESCAPE)

            dialog.assertDoesNotExist()
            more.assertIsFocused()
        }
    }

    private fun withActivity(intent: Intent, check: (MainActivity) -> Unit) {
        Robolectric.buildActivity(MainActivity::class.java, intent.setClass(app, MainActivity::class.java))
            .setup().use { controller ->
                controller.get().onWindowFocusChanged(true)
                check(controller.get())
            }
    }

    private fun press(activity: MainActivity, code: Int, source: Int = InputDevice.SOURCE_KEYBOARD) {
        compose.runOnIdle {
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                activity.dispatchKeyEvent(
                    KeyEvent(downTime, downTime, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source)
                )
            }
        }
    }
}
