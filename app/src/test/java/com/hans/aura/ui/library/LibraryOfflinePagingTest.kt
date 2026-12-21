package com.hans.aura.ui.library

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.AtmosFilter
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import com.hans.aura.ui.common.UiText

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class LibraryOfflinePagingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun cachedAlbumsStopShowingLoadingAfterPageRequestFails() = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(503)
        }
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val serverUrl = server.url("/").toString()
        app.container.auth.installSession(Session(serverUrl, "offline-user", "Test", "token", "device"))
        val album = JellyfinItem(id = "cached", name = "Cached album", type = "MusicAlbum")
        app.container.atmosFilter.setEnabled(false)
        app.container.session.libraryCache.clear()
        app.container.session.pagedLibrary.clear()
        app.container.session.libraryCache.put("lib_albums:offline-user:SortName:false", listOf(album))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { app.container.auth.session }
        try {
            val model = LibraryViewModel(app, "Albums")
            compose.setContent {
                AuraTheme {
                    LibraryScreen(
                        app, "Albums", player, onOpenCollection = {}, onOpenArtist = {}, viewModel = model
                    )
                }
            }
            compose.waitUntil(timeoutMillis = 10_000) { model.state.value.error != null }

            assertTrue((model.state.value.error as UiText.Raw).value.contains("503"))
            assertFalse(model.state.value.loading)
            compose.onNodeWithText(album.name).assertExists()
            compose.onNodeWithContentDescription("Loading more library items").assertDoesNotExist()
        } finally {
            player.disconnect()
            app.container.auth.clear()
            app.container.session.libraryCache.clear()
            app.container.session.pagedLibrary.clear()
        }
    }
}
