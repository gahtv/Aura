package com.hans.aura.ui.common

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Session
import com.hans.aura.remote.MirrorPairingOverlay
import com.hans.aura.ui.login.LoginScreen
import com.hans.aura.ui.playlist.PlaylistPickerDialog
import com.hans.aura.ui.player.PlaybackError
import com.hans.aura.ui.theme.AuraTheme
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
                    ContextAction("First") { selected = "first" },
                    ContextAction("Second") { selected = "second" },
                    ContextAction("Third") { selected = "third" }
                ))
            ) { open.value = false }
        }
        node("Opener").performSemanticsAction(SemanticsActions.RequestFocus)
        pressOk("Opener")
        assertArrows("First", up = "First", down = "Second", left = "First", right = "First")
        assertArrows("Second", up = "First", down = "Third", left = "Second", right = "Second")
        assertArrows("Third", up = "Second", down = "Third", left = "Third", right = "Third")
        pressOk("Third")
        node("Opener").assertIsFocused()
        assertEquals("third", selected)
        pressOk("Opener")
        back()
        node("Opener").assertIsFocused()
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
                PlaybackError("Can't play", "Fixture"), true, { error.value = false }, { error.value = false }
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
        app.jellyfin.auth.installSession(Session("http://127.0.0.1:1", "user", "test", "token", "device"))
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
            app.jellyfin.auth.clear()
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
