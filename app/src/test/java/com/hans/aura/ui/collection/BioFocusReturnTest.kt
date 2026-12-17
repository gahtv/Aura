package com.hans.aura.ui.collection

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.DestinationFocusGate
import com.hans.aura.ui.common.FocusHandoffHost
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import org.junit.After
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
class BioFocusReturnTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val bio = "A biography long enough to read in the dialog."

    @Before
    fun setUp() {
        app.jellyfin.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val base = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by base {
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) {}
            override suspend fun item(itemId: String): JellyfinItem? = null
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
        app.jellyfin.auth.clear()
    }

    @Test
    fun albumBioBackRestoresMore() {
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        setContent {
            CollectionScreen(app, Album("album", "Test album"), player, onBack = {})
        }
        assertBioReturnsFocus()
    }

    @Test
    fun artistBioBackRestoresMore() {
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        setContent {
            ArtistScreen(app, Artist("artist", "Test artist"), player, onBack = {}, onOpenCollection = {})
        }
        assertBioReturnsFocus()
    }

    @Test
    fun coordinatedAlbumBioBackRestoresMore() = assertCoordinatedBioReturnsFocus { player ->
        CollectionScreen(app, Album("album", "Test album"), player, onBack = {})
    }

    @Test
    fun coordinatedArtistBioBackRestoresMore() = assertCoordinatedBioReturnsFocus { player ->
        ArtistScreen(app, Artist("artist", "Test artist"), player, onBack = {}, onOpenCollection = {})
    }

    private fun assertCoordinatedBioReturnsFocus(screen: @Composable (PlayerConnection) -> Unit) {
        val runtime = FocusRuntime()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        try {
            setContent(runtime) { screen(player) }
            compose.runOnIdle { runtime.windowActive(true) }
            assertBioReturnsFocus()
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    private fun setContent(runtime: FocusRuntime? = null, screen: @Composable () -> Unit) {
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    FocusHandoffHost(Modifier.fillMaxSize()) {
                        NavigationRailLayout(showRail = true, selected = RailDestination.Home, playback = null, onSelect = {}) {
                            CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                                DestinationFocusGate(active = true, content = screen)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun assertBioReturnsFocus() {
        val more = compose.onNodeWithText("More", substring = true)
        more.performSemanticsAction(SemanticsActions.RequestFocus)
        more.assertIsFocused()
        more.performKeyInput { pressKey(Key.DirectionCenter) }
        val dialogFocus = compose.onNode(isFocused() and hasAnyDescendant(hasText(bio)))
        dialogFocus.assertExists()

        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

        dialogFocus.assertDoesNotExist()
        more.assertIsFocused()
        compose.onNodeWithContentDescription("Home").assertIsNotFocused()
    }
}
