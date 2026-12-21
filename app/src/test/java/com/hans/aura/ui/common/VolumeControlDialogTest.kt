package com.hans.aura.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.hans.aura.data.ha.HaVolumeConfig
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.theme.AuraTheme
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression test for the OK/ENTER double-toggle mute: the dialog consumed the
 * KeyDown in its preview handler while the KeyUp fell through to the focused
 * tv-material Button, whose onClick fired a SECOND toggleMute — a net no-op
 * plus two `volume_mute` POSTs. One OK press must post `volume_mute` exactly
 * once.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class VolumeControlDialogTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    /** Paths of every request the fake HA server saw (dispatcher threads). */
    private val requests = CopyOnWriteArrayList<String>()

    private fun mutePostCount(): Int =
        requests.count { it == MUTE_SERVICE_PATH }

    @Test
    fun okDpadCenterTogglesMuteExactlyOnce() {
        pressConfirmKey(Key.DirectionCenter)
    }

    @Test
    fun enterKeyTogglesMuteExactlyOnce() {
        pressConfirmKey(Key.Enter)
    }

    private fun pressConfirmKey(key: Key) {
        requests.clear()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request.requestUrl?.encodedPath.orEmpty())
                return when (request.requestUrl?.encodedPath) {
                    // Mute-only entity: FEATURE_VOLUME_MUTE, no set/step.
                    ENTITY_STATE_PATH -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody(ENTITY_STATE_BODY)
                    // Everything else (the websocket state stream) fails fast.
                    else -> MockResponse().setResponseCode(401).setBody("401: Unauthorized")
                }
            }
        }
        server.start()
        val controller = HomeAssistantVolumeController(
            client = HomeAssistantClient(),
            configProvider = {
                HaVolumeConfig(
                    enabled = true,
                    serverUrl = server.url("/").toString().trimEnd('/'),
                    accessToken = "test-token",
                    entityId = ENTITY_ID,
                    entityName = "Living Room"
                )
            }
        )
        val runtime = FocusRuntime()
        var dismissed = false

        try {
            controller.refreshConfig()
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        VolumeControlDialog(
                            controller = controller,
                            onDismiss = { dismissed = true }
                        )
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }

            // Wait until the entity snapshot landed so the dialog shows the
            // Mute button (canMute) and focuses it.
            compose.waitUntil(10_000) { controller.state.value.supportsMute }
            compose.waitForIdle()
            val muteButton = compose.onNodeWithText("Mute")
            muteButton.assertIsFocused()

            // One full OK press: KeyDown + KeyUp.
            muteButton.performKeyInput { pressKey(key) }
            compose.waitForIdle()

            assertSingleMutePost()
            assertFalse("OK must not dismiss the dialog", dismissed)
        } finally {
            compose.runOnIdle { runtime.close() }
            controller.close()
            server.shutdown()
        }
    }

    /** Assert exactly one `volume_mute` POST, giving any stray second one time to arrive. */
    private fun assertSingleMutePost() {
        compose.waitUntil(5_000) { mutePostCount() >= 1 }
        // The pre-fix bug toggled again on the KeyUp: a second POST lands right
        // behind the first. Give it a settle window before asserting.
        val deadlineNanos = System.nanoTime() + 1_200_000_000L
        compose.waitUntil(5_000) {
            mutePostCount() > 1 || System.nanoTime() > deadlineNanos
        }
        assertEquals(1, mutePostCount())
    }

    private companion object {
        const val ENTITY_ID = "media_player.mute_only"
        const val ENTITY_STATE_PATH = "/api/states/$ENTITY_ID"
        const val MUTE_SERVICE_PATH = "/api/services/media_player/volume_mute"
        const val ENTITY_STATE_BODY =
            "{\"entity_id\":\"$ENTITY_ID\",\"state\":\"on\",\"attributes\":" +
                "{\"friendly_name\":\"Living Room\",\"volume_level\":0.4," +
                "\"is_volume_muted\":false,\"supported_features\":8}}"
    }
}
