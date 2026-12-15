package com.hans.aura.ui.search

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.awaitCancellation
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class RecentSearchFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Prefs.clearRecentSearches()
    }

    @Test
    fun clearingHistoryChipWipesRecentsAndReturnsFocusToSearchField() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        app.jellyfin.auth.installSession(Session("http://127.0.0.1:9/", "user", "Test", "token", "device"))
        Prefs.clearRecentSearches()
        Prefs.addRecentSearch("Daft Punk")
        Prefs.addRecentSearch("Aurora")
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app, app.jellyfin) { app.jellyfin.auth.session }
        try {
            compose.setContent {
                InterceptPlatformTextInput(interceptor = { _, _ -> awaitCancellation() }) {
                    AuraTheme {
                        SearchScreen(app, player, focusTick = 0, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                    }
                }
            }
            compose.onNodeWithText("Artists, albums, tracks, playlists")
                .assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNodeWithText("Aurora").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Daft Punk").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Clear history").assertIsFocused()
                .performKeyInput { pressKey(Key.DirectionCenter) }

            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Clear history")).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(emptyList<String>(), Prefs.recentSearches())
            compose.onNodeWithText("Artists, albums, tracks, playlists").assertIsFocused()
        } finally {
            compose.runOnIdle { player.disconnect() }
            Prefs.clearRecentSearches()
            app.jellyfin.auth.clear()
        }
    }

    @Test
    fun selectingRecentSearchFocusesFirstResultWithoutRestartingTextInput() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = if (request.requestUrl?.queryParameter("SearchTerm") == "Aurora") {
                        """{"Items":[{"Id":"artist-1","Name":"Aurora Ensemble","Type":"MusicArtist"}],"TotalRecordCount":1}"""
                    } else """{"Items":[],"TotalRecordCount":0}"""
                    return MockResponse().setBody(body)
                }
            }
            val app = ApplicationProvider.getApplicationContext<AuraApp>()
            app.jellyfin.auth.installSession(Session(server.url("/").toString(), "user", "Test", "token", "device"))
            Prefs.addRecentSearch("Aurora")
            shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
            val player = PlayerConnection(app, app.jellyfin) { app.jellyfin.auth.session }
            var textInputStarts = 0
            try {
                compose.setContent {
                    InterceptPlatformTextInput(interceptor = { _, _ ->
                        textInputStarts++
                        awaitCancellation()
                    }) {
                        AuraTheme {
                            SearchScreen(app, player, focusTick = 0, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                        }
                    }
                }

                compose.onNodeWithText("Artists, albums, tracks, playlists")
                    .assertIsFocused()
                    .performKeyInput { pressKey(Key.DirectionDown) }
                val recent = compose.onNodeWithText("Aurora")
                recent.assertIsFocused()
                val previousStarts = compose.runOnIdle { textInputStarts }
                recent.performKeyInput { pressKey(Key.DirectionCenter) }

                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasText("Aurora Ensemble")).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Aurora Ensemble").assertIsFocused()
                assertEquals(previousStarts, compose.runOnIdle { textInputStarts })
            } finally {
                compose.runOnIdle { player.disconnect() }
                Prefs.removeRecentSearch("Aurora")
                app.jellyfin.auth.clear()
            }
        }
    }
}
