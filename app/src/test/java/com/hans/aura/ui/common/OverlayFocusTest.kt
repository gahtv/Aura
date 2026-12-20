package com.hans.aura.ui.common

import android.content.ComponentName
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.HomePins
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.model.Album
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.player.controller.PlaybackController
import com.hans.aura.remote.MirrorPairingOverlay
import com.hans.aura.ui.login.LoginScreen
import com.hans.aura.ui.playlist.PlaylistPickerDialog
import com.hans.aura.ui.player.PlaybackError
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.robolectric.util.ReflectionHelpers
import com.hans.aura.R

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class OverlayFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(inputMode = InputMode.Keyboard))
    private val runtime = FocusRuntime()

    @After
    fun closeRuntime() = compose.runOnIdle { runtime.close() }

    @Test
    fun contextMenuOwnsEachEdgeAndRestoresExactOpener() {
        val open = mutableStateOf(false)
        var selected = ""
        install {
            Origin(onClick = { open.value = true })
            if (open.value) ContextMenuOverlay(
                ContextMenuSpec("Menu", actions = listOf(
                    ContextAction("Play next", R.string.menu_play_next) { selected = "first" },
                    ContextAction("Add to queue", R.string.menu_add_to_queue) { selected = "second" },
                    ContextAction("Start radio", R.string.menu_start_radio) { selected = "third" }
                ))
            ) { open.value = false }
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        assertArrows("Play next", up = "Play next", down = "Add to queue", left = "Play next", right = "Play next")
        assertArrows("Add to queue", up = "Play next", down = "Start radio", left = "Add to queue", right = "Add to queue")
        assertArrows("Start radio", up = "Add to queue", down = "Start radio", left = "Start radio", right = "Start radio")
        pressOk("Start radio")
        node("Opener").assertIsFocused()
        assertEquals("third", selected)
        pressOk("Opener")
        back()
        node("Opener").assertIsFocused()
    }

    @Test
    fun queueRowMenuMovesAndRemovesWithContentFallback() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { null }
        val engine = ExoPlayer.Builder(app).build()
        val tracks = listOf("a", "b", "c", "d")
        val row = Track(id = "c", name = "Track C")
        val menu = mutableStateOf<ContextMenuSpec?>(null)
        val visible = mutableStateOf(true)
        val session = MediaSession.Builder(app, engine).build()
        val future = MediaController.Builder(app, session.token).buildAsync()
        fun order() = (0 until engine.mediaItemCount).map { engine.getMediaItemAt(it).mediaId }
        try {
            val looper = shadowOf(Looper.getMainLooper())
            looper.idle()
            val controller = future.get(5, TimeUnit.SECONDS)
            val playback = ReflectionHelpers.getField<PlaybackController>(player, "playback")
            ReflectionHelpers.getField<MutableStateFlow<MediaController?>>(playback, "_controller").value = controller
            install {
                Origin(visible.value) {
                    val spec = ContextMenus.forQueueRow(player, 2, 4, 0, row, reorderable = true)
                    val remove = spec.actions.last()
                    menu.value = spec.copy(actions = spec.actions.dropLast(1) + remove.copy(onSelect = {
                        remove.onSelect()
                        visible.value = false
                    }))
                }
                menu.value?.let { spec ->
                    TestedMenu(spec) { menu.value = null }
                }
            }
            node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
            for ((label, expected) in listOf(
                "Move up" to listOf("a", "c", "b", "d"),
                "Move to top" to listOf("c", "a", "b", "d"),
                "Move down" to listOf("a", "b", "d", "c"),
                "Remove from queue" to listOf("a", "b", "d")
            )) {
                compose.runOnIdle {
                    engine.setMediaItems(tracks.map { MediaItem.Builder().setMediaId(it).setUri("file:///$it").build() })
                }
                looper.idle()
                assertEquals("Controller fixture before $label", 4, compose.runOnUiThread { controller.mediaItemCount })
                pressOk("Opener")
                assertMenuActionAndBack(label, "Opener")
                pressOk("Opener")
                focusMenuAction(label)
                pressOk(label)
                looper.idle()
                assertEquals("Queue order after $label", expected, compose.runOnUiThread { order() })
                node(if (label == "Remove from queue") "Fallback" else "Opener").assertIsFocused()
            }
        } finally {
            compose.runOnIdle {
                player.teardown()
                session.release()
                engine.release()
            }
        }
    }

    @Test
    fun playlistRowMenuMovesAndRemovesWithContentFallback() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { null }
        val requests = CopyOnWriteArrayList<String>()
        val original = listOf("a", "b", "c", "d")
        val order = CopyOnWriteArrayList(original)
        val menu = mutableStateOf<ContextMenuSpec?>(null)
        val visible = mutableStateOf(true)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl?.encodedPath.orEmpty()
                    return when {
                        path == "/Playlists/p/Items" -> json(
                            order.joinToString(",", """{"Items":[""", "]}") {
                                """{"Id":"$it","Name":"Track $it","Type":"Audio"}"""
                            }
                        )
                        path.startsWith("/Playlists/p/Items/c/Move/") -> {
                            requests += path
                            order.remove("c")
                            order.add(path.substringAfterLast('/').toInt(), "c")
                            MockResponse().setResponseCode(204)
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            app.container.auth.installSession(Session(server.url("/").toString(), "overlay-menu", "test", "token", "device"))
            try {
                var refreshes = 0
                install {
                    val scope = rememberCoroutineScope()
                    Origin(visible.value) {
                        menu.value = ContextMenus.forTrack(
                            app, player, scope, Track(id = "c", name = "Track C"), null, null,
                            onRemoveFromPlaylist = { order.remove("c"); visible.value = false },
                            playlistMove = ContextMenus.PlaylistMove("p", "c", 2, 4) { refreshes++ }
                        )
                    }
                    menu.value?.let { spec -> TestedMenu(spec) { menu.value = null } }
                }
                node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
                for ((label, destination) in listOf("Move up" to 1, "Move to top" to 0, "Move down" to 3, "Remove from playlist" to null)) {
                    order.clear()
                    order.addAll(original)
                    pressOk("Opener")
                    assertMenuActionAndBack(label, "Opener")
                    pressOk("Opener")
                    focusMenuAction(label)
                    val previous = refreshes
                    pressOk(label)
                    if (destination == null) {
                        assertEquals(listOf("a", "b", "d"), order.toList())
                        node("Fallback").assertIsFocused()
                    } else {
                        compose.waitUntil(5_000) { compose.runOnUiThread { refreshes > previous } }
                        assertEquals("/Playlists/p/Items/c/Move/$destination", requests.last())
                        assertEquals(original.filterNot { it == "c" }.toMutableList().apply { add(destination, "c") }, order.toList())
                        node("Opener").assertIsFocused()
                    }
                }
            } finally {
                player.teardown()
                app.container.auth.clear()
            }
        }
    }

    @Test
    fun reverseMenuActionsOwnSixKeysAndReverseTheirState() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { null }
        val track = Track(id = "liked-track", name = "Track", isFavorite = true)
        val album = Album(id = "liked-album", name = "Album", isFavorite = true)
        val playlist = Playlist(id = "liked-playlist", name = "Playlist", isFavorite = true)
        val item = mutableStateOf<com.hans.aura.model.MediaItem>(track)
        val menu = mutableStateOf<ContextMenuSpec?>(null)
        val removals = CopyOnWriteArrayList<String>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "DELETE" && request.requestUrl?.encodedPath?.startsWith("/UserFavoriteItems/") == true) {
                        removals += requireNotNull(request.requestUrl).pathSegments.last()
                        return MockResponse().setResponseCode(204)
                    }
                    return MockResponse().setResponseCode(404)
                }
            }
            val account = Session(server.url("/").toString(), "overlay-reverse", "test", "token", "device")
            app.container.auth.installSession(account)
            app.container.homePins.toggle(account, playlist.id)
            try {
                install {
                    val scope = rememberCoroutineScope()
                    Origin {
                        menu.value = when (val selected = item.value) {
                            is Track -> ContextMenus.forTrack(app, player, scope, selected, null, null)
                            is com.hans.aura.model.CollectionItem -> ContextMenus.forAlbum(app, player, scope, selected, null)
                            else -> error("Not a menu fixture")
                        }
                    }
                    menu.value?.let { spec -> TestedMenu(spec) { menu.value = null } }
                }
                node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
                for (selection in listOf(track, album, playlist)) {
                    compose.runOnIdle { item.value = selection }
                    pressOk("Opener")
                    assertMenuActionAndBack("Remove from favorites", "Opener")
                    pressOk("Opener")
                    pressOk("Remove from favorites")
                    compose.waitUntil(5_000) { selection.id in removals }
                    node("Opener").assertIsFocused()
                }
                pressOk("Opener")
                assertMenuActionAndBack("Unpin from Home", "Opener")
                pressOk("Opener")
                focusMenuAction("Unpin from Home")
                pressOk("Unpin from Home")
                node("Opener").assertIsFocused()
                assertTrue(playlist.id !in app.container.homePins.ids(account))
            } finally {
                if (playlist.id in app.container.homePins.ids(account)) app.container.homePins.toggle(account, playlist.id)
                player.teardown()
                app.container.auth.clear()
            }
        }
    }

    private fun assertMenuActionAndBack(label: String, opener: String) {
        val labels = compose.runOnIdle { activeMenuLabels }
        val index = labels.indexOf(label)
        focusMenuAction(label)
        assertArrows(label, labels[(index - 1).coerceAtLeast(0)], labels[(index + 1).coerceAtMost(labels.lastIndex)], label, label)
        node(label).performSemanticsAction(SemanticsActions.RequestFocus)
        back()
        node(opener).assertIsFocused()
    }

    private var activeMenuLabels = emptyList<String>()

    @Composable
    private fun TestedMenu(spec: ContextMenuSpec, onDismiss: () -> Unit) {
        androidx.compose.runtime.SideEffect { activeMenuLabels = spec.actions.map { it.name } }
        ContextMenuOverlay(spec, onDismiss = onDismiss)
    }

    private fun focusMenuAction(label: String) {
        val index = compose.runOnIdle { activeMenuLabels.indexOf(label) }
        check(index >= 0) { "Missing $label" }
        repeat(index) { move(KeyEvent.KEYCODE_DPAD_DOWN) }
        node(label).assertIsFocused()
    }

    @Test
    fun mirrorTimeoutRestoresUnderlyingConfirmAndRemovedOpenerFallsBackInsideContent() {
        val confirm = mutableStateOf(false)
        val mirror = mutableStateOf(false)
        val origin = mutableStateOf(true)
        var decisions = emptyList<Boolean>()
        install {
            Origin(visible = origin.value, onClick = { confirm.value = true })
            if (confirm.value) ConfirmDialog("Delete?", "Cannot undo", "Delete", { confirm.value = false }, { confirm.value = false })
            if (mirror.value) MirrorPairingOverlay(
                "Fixture",
                onAllow = { decisions = decisions + true; mirror.value = false },
                onDeny = { decisions = decisions + false; mirror.value = false }
            )
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        assertArrows("Cancel", up = "Cancel", down = "Cancel", left = "Cancel", right = "Delete")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        node("Delete").assertIsFocused()
        compose.runOnIdle { mirror.value = true }
        assertArrows("Allow", up = "Allow", down = "Allow", left = "Deny", right = "Allow")
        assertArrows("Deny", up = "Deny", down = "Deny", left = "Deny", right = "Allow")
        compose.runOnIdle { mirror.value = false } // Request expired, without a click.
        node("Delete").assertIsFocused()
        assertTrue(decisions.isEmpty())

        compose.runOnIdle { mirror.value = true }
        back()
        assertEquals(listOf(false), decisions)
        node("Delete").assertIsFocused()
        compose.runOnIdle { mirror.value = true }
        pressOk("Allow")
        assertEquals(listOf(false, true), decisions)
        node("Delete").assertIsFocused()

        compose.runOnIdle { origin.value = false }
        back()
        node("Fallback").assertIsFocused()
    }

    @Test
    fun signedOutMirrorReturnsToTheFocusedLoginField() {
        val mirror = mutableStateOf(false)
        install {
            LoginScreen(
                ApplicationProvider.getApplicationContext<AuraApp>(),
                onSignedIn = {},
                initialServerUrl = "http://fixture.test"
            )
            if (mirror.value) MirrorPairingOverlay(
                "Fixture",
                onAllow = { mirror.value = false },
                onDeny = { mirror.value = false }
            )
        }
        node("Username").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { mirror.value = true }
        node("Allow").assertIsFocused()
        back()
        node("Username").assertIsFocused()
    }

    @Test
    fun playbackBannerDoesNotInterruptAnOpenConfirmationAndReturnsToContent() {
        val confirm = mutableStateOf(false)
        val error = mutableStateOf(false)
        install {
            Origin(onClick = { confirm.value = true })
            if (confirm.value) ConfirmDialog("Delete?", "Cannot undo", "Delete", {}, { confirm.value = false })
            if (error.value) PlaybackErrorBanner(
                PlaybackError(UiText.Raw("Can't play"), "Fixture"), true, { error.value = false }, { error.value = false }
            )
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        compose.runOnIdle { error.value = true }
        node("Cancel").assertIsFocused()
        back()
        node("Retry").assertIsFocused()
        assertArrows("Retry", up = "Retry", down = "Retry", left = "Retry", right = "Dismiss")
        assertArrows("Dismiss", up = "Dismiss", down = "Dismiss", left = "Retry", right = "Dismiss")
        back()
        node("Opener").assertIsFocused()
    }

    @Test
    fun playbackBannerDismissBackAndBothOkActionsRestoreOpener() {
        val error = mutableStateOf(false)
        val actions = mutableListOf<String>()
        install {
            Origin(onClick = { error.value = true })
            if (error.value) PlaybackErrorBanner(
                PlaybackError(UiText.Raw("Can't play"), "Fixture"), true,
                onRetry = { actions += "retry"; error.value = false },
                onDismiss = { actions += "dismiss"; error.value = false }
            )
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        node("Dismiss").assertIsFocused()
        back()
        node("Opener").assertIsFocused()
        pressOk("Opener")
        pressOk("Retry")
        node("Opener").assertIsFocused()
        pressOk("Opener")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        pressOk("Dismiss")
        node("Opener").assertIsFocused()
        assertEquals(listOf("dismiss", "retry", "dismiss"), actions)
    }

    @Test
    fun biographyScrollsTrapsFocusAndReturnsToOpener() {
        val open = mutableStateOf(false)
        val body = (1..90).joinToString("\n") { "Biography paragraph $it." }
        install {
            Origin(onClick = { open.value = true })
            if (open.value) BioDialog("Biography", null, body) { open.value = false }
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        val dialogTarget = compose.runOnIdle { requireNotNull(runtime.actualTarget()) }
        fun bounds() = node(body).getUnclippedBoundsInRoot()
        val initial = bounds()
        node(body).performKeyInput { pressKey(Key.DirectionDown) }
        assertTrue(bounds().top < initial.top)
        node(body).performKeyInput { pressKey(Key.DirectionUp) }
        assertEquals(initial, bounds())
        move(KeyEvent.KEYCODE_DPAD_LEFT)
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        node(body).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(dialogTarget, runtime.actualTarget()) }
        back()
        node("Opener").assertIsFocused()
    }

    @Test
    fun errorPaneRetryHoldsUnauthoredEdgesAndActivates() {
        var retries = 0
        install { ErrorPane("Couldn't load from server", onRetry = { retries++ }) }
        node("Retry").performSemanticsAction(SemanticsActions.RequestFocus)
        for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN)) {
            move(key)
            node("Retry").assertIsFocused()
        }
        pressOk("Retry")
        assertEquals(1, retries)
    }

    @Test
    fun pickerLoadingErrorEmptyAndEditorKeepAReachableLeaf() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val base = requireNotNull(MusicSources.current)
        val finishLoading = CompletableDeferred<Unit>()
        var attempts = 0
        app.container.auth.installSession(Session("http://127.0.0.1:1", "user", "test", "token", "device"))
        MusicSources.install(object : MusicSource by base {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                if (++attempts == 1) {
                    finishLoading.await()
                    throw IOException("Fixture outage")
                }
                return ItemsResponse()
            }
        })
        try {
            val open = mutableStateOf(false)
            install {
                Origin(onClick = { open.value = true })
                if (open.value) PlaylistPickerDialog(app, emptyList()) { open.value = false }
            }
            node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
            pressOk("Opener")
            val new = "New playlist…"
            node(new).assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            node("Close").assertIsFocused()
            compose.runOnIdle { finishLoading.complete(Unit) }
            node("Close").assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            pressOk("Retry")
            node(new).assertIsFocused()
            pressOk(new)
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            node("Cancel").assertIsFocused()
            pressOk("Cancel")
            node(new).assertIsFocused()
            back()
            node("Opener").assertIsFocused()
        } finally {
            MusicSources.install(base)
            app.container.auth.clear()
        }
    }

    @Test
    fun pickerNewAndCloseStayReachableInLoadingAndEmpty() {
        val loading = CompletableDeferred<Unit>()
        withPicker(browse = { loading.await(); ItemsResponse() }) {
            val new = "New playlist…"
            repeat(2) { state ->
                pressOk("Opener")
                if (state == 1) node("No playlists yet — create one above").assertExists()
                assertArrows(new, new, "Close", new, new)
                assertArrows("Close", new, "Close", "Close", "Close")
                back()
                node("Opener").assertIsFocused()
                pressOk("Opener")
                back()
                node("Opener").assertIsFocused()
                pressOk("Opener")
                move(KeyEvent.KEYCODE_DPAD_DOWN)
                pressOk("Close")
                node("Opener").assertIsFocused()
                pressOk("Opener")
                pressOk(new)
                editorField().assertIsFocused()
                back()
                node("Opener").assertIsFocused()
                compose.runOnIdle { loading.complete(Unit) }
            }
        }
    }

    @Test
    fun pickerRetryOwnsAllSixKeysAndRecovers() {
        var failing = true
        withPicker(browse = {
            if (failing) throw IOException("Offline")
            ItemsResponse()
        }) {
            pressOk("Opener")
            assertArrows("Retry", "New playlist…", "Close", "Retry", "Retry")
            back()
            node("Opener").assertIsFocused()
            pressOk("Opener")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.runOnIdle { failing = false }
            pressOk("Retry")
            node("No playlists yet — create one above").assertExists()
            node("New playlist…").assertIsFocused()
        }
    }

    @Test
    fun pickerRowsAddOrKeepFocusOnFailure() {
        val requests = CopyOnWriteArrayList<String>()
        withPicker(
            browse = { ItemsResponse(listOf(
                JellyfinItem(id = "a", name = "Mix A", type = "Playlist"),
                JellyfinItem(id = "b", name = "Mix B", type = "Playlist")
            )) },
            respond = { request ->
                requests += request.path.orEmpty()
                MockResponse().setResponseCode(if (request.requestUrl?.encodedPath == "/Playlists/a/Items") 204 else 503)
            }
        ) {
            pressOk("Opener")
            assertArrows("Mix A", "New playlist…", "Mix B", "Mix A", "Mix A")
            node("Mix A").performSemanticsAction(SemanticsActions.RequestFocus)
            back()
            node("Opener").assertIsFocused()
            pressOk("Opener")
            assertArrows("Mix B", "Mix A", "Close", "Mix B", "Mix B")
            node("Mix B").performSemanticsAction(SemanticsActions.RequestFocus)
            back()
            node("Opener").assertIsFocused()
            pressOk("Opener")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            pressOk("Mix B")
            compose.waitUntil(5_000) { exists("Could not add:", substring = true) }
            node("Mix B").assertIsFocused()
            back()
            pressOk("Opener")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            pressOk("Mix A")
            compose.waitUntil(5_000) { !exists("Mix A") }
            node("Opener").assertIsFocused()
            assertEquals(listOf("/Playlists/b/Items", "/Playlists/a/Items"), requests.map { it.substringBefore('?') })
            assertTrue(requests.all { "Ids=pick-track" in it })
        }
    }

    @Test
    fun pickerEditorNavigatesAndSubmitsFromNameAndCreate() {
        val submitted = CopyOnWriteArrayList<String>()
        withPicker(browse = { ItemsResponse() }, respond = { request ->
            val name = request.requestUrl?.queryParameter("Name").orEmpty()
            submitted += name
            if (name == "Rejected") MockResponse().setResponseCode(503)
            else json("""{"Id":"created","Name":"$name","Type":"Playlist"}""")
        }) {
            fun openEditor(name: String) {
                pressOk("Opener")
                pressOk("New playlist…")
                editorField().assertIsFocused().performTextInput(name)
            }
            openEditor("Name")
            editorField().performKeyInput { pressKey(Key.DirectionLeft); pressKey(Key.DirectionRight) }
            editorField().assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            node("New playlist…").assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            node("Create").assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            editorField().assertIsFocused()
            back()
            node("Opener").assertIsFocused()

            openEditor("Rejected")
            editorField().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) { exists("Could not create playlist:", substring = true) }
            assertArrows("Create", "Rejected", "Close", "Create", "Cancel")
            node("Create").performSemanticsAction(SemanticsActions.RequestFocus)
            back()
            node("Opener").assertIsFocused()

            openEditor("Cancel me")
            assertArrows("Cancel", "Cancel me", "Close", "Create", "Cancel")
            node("Cancel").performSemanticsAction(SemanticsActions.RequestFocus)
            back()
            node("Opener").assertIsFocused()
            openEditor("Cancel again")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            pressOk("Cancel")
            node("New playlist…").assertIsFocused()
            back()

            openEditor("Created")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            pressOk("Create")
            compose.waitUntil(5_000) { !exists("New playlist…") }
            node("Opener").assertIsFocused()
            assertEquals(listOf("Rejected", "Created"), submitted)
        }
    }

    private fun editorField() = compose.onNode(hasSetTextAction() and isFocused())

    private fun exists(label: String, substring: Boolean = false) =
        compose.onAllNodes(hasText(label, substring)).fetchSemanticsNodes().isNotEmpty()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun withPicker(
        browse: suspend () -> ItemsResponse,
        respond: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) },
        check: () -> Unit
    ) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val base = requireNotNull(MusicSources.current)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = respond(request)
            }
            app.container.auth.installSession(Session(server.url("/").toString(), "overlay-picker", "test", "token", "device"))
            MusicSources.install(object : MusicSource by base {
                override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) = browse()
            })
            try {
                val open = mutableStateOf(false)
                install {
                    Origin(onClick = { open.value = true })
                    if (open.value) PlaylistPickerDialog(app, listOf(Track(id = "pick-track", name = "Track"))) {
                        open.value = false
                    }
                }
                node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
                check()
            } finally {
                MusicSources.install(base)
                app.container.auth.clear()
            }
        }
    }

    private fun install(content: @Composable () -> Unit) {
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    CoordinatedFocusScope(Unit, ScopeKind.Destination) { Box { content() } }
                }
            }
        }
        compose.runOnIdle { runtime.windowActive(true) }
    }

    @Composable
    private fun Origin(visible: Boolean = true, onClick: () -> Unit) {
        val focus = rememberOverlayFocus("content")
        Row {
            Button({}, modifier = focus.target("fallback")) { Text("Fallback") }
            if (visible) Button(onClick, modifier = focus.target("opener")) { Text("Opener") }
        }
    }

    private fun node(label: String) = compose.onNodeWithText(label)

    private fun pressOk(label: String) = node(label).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }

    private fun back() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun move(code: Int) = compose.runOnIdle {
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
        assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
    }

    private fun assertArrows(source: String, up: String, down: String, left: String, right: String) {
        listOf(
            KeyEvent.KEYCODE_DPAD_UP to up, KeyEvent.KEYCODE_DPAD_LEFT to left,
            KeyEvent.KEYCODE_DPAD_RIGHT to right, KeyEvent.KEYCODE_DPAD_DOWN to down
        ).forEach { (code, target) ->
            node(source).performSemanticsAction(SemanticsActions.RequestFocus)
            move(code)
            node(target).assertIsFocused()
        }
    }
}
