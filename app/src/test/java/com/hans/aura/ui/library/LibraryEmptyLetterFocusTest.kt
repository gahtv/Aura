package com.hans.aura.ui.library

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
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
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import org.junit.After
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

    @After
    fun clearLibrary() {
        if (::player.isInitialized) player.disconnect()
        app.jellyfin.auth.clear()
        app.container.session.pagedLibrary.clear()
    }

    @Test
    fun emptyLetterKeepsFocusOnPillAndAnotherLetterCanReachGrid() {
        val session = Session("http://localhost:1", "az-test", "Test", "token", "device")
        app.jellyfin.auth.installSession(session)
        val album = JellyfinItem(id = "album", name = "Atlas", type = "MusicAlbum")
        val titleKey = "lib_albums:${session.userId}:SortName:false"
        app.container.session.pagedLibrary.put(titleKey, listOf(album), total = 1)
        app.container.session.pagedLibrary.put("${titleKey}:az_#", emptyList(), total = 0)
        app.container.session.pagedLibrary.put("${titleKey}:az_A", listOf(album), total = 1)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        player = PlayerConnection(app) { session }
        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    LibraryScreen(app, "Albums", player, onOpenCollection = {}, onOpenArtist = {})
                }
            }
        }

        compose.onNodeWithText("A–Z").performSemanticsAction(SemanticsActions.RequestFocus)
        press("A–Z", Key.DirectionCenter)
        press("All", Key.DirectionRight)
        press("#", Key.DirectionCenter)

        press("A–Z · #", Key.DirectionCenter)
        press("All", Key.DirectionRight)
        press("#", Key.DirectionRight)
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
        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    LibraryScreen(app, "Artists", player, onOpenCollection = {}, onOpenArtist = {})
                }
            }
        }

        compose.onNodeWithText("Artist 01").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Artist 01").assertIsFocused()
        compose.onNodeWithText("Title").performSemanticsAction(SemanticsActions.RequestFocus)
        press("Title", Key.DirectionCenter)

        compose.onNodeWithText("Artist 30").assertIsDisplayed().assertIsFocused()
    }

    private fun press(label: String, key: Key) {
        compose.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
    }
}
