package com.hans.aura.ui.settings

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.theme.AuraTheme
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class HomeAssistantCredentialsFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun failedCredentialTestKeepsDpadFocusActiveAndCanNavigateBackToTokenField() {
        val prevUrl = Prefs.haServerUrl
        val prevToken = Prefs.haAccessToken
        Prefs.haServerUrl = ""
        Prefs.haAccessToken = ""

        val runtime = FocusRuntime()
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("401: Unauthorized"))
        server.start()
        val controller = HomeAssistantVolumeController(client = HomeAssistantClient())
        var dismissed = false

        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        HaCredentialsDialog(
                            haVolume = controller,
                            onDismiss = { dismissed = true }
                        )
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }

            val fields = compose.onAllNodes(hasSetTextAction())
            val urlField = fields[0]
            val tokenField = fields[1]

            urlField.assertIsFocused()
            urlField.performTextInput(server.url("/").toString().trimEnd('/'))

            dpad(runtime, KeyEvent.KEYCODE_DPAD_DOWN)
            tokenField.assertIsFocused()
            tokenField.performTextInput("bad-token")

            dpad(runtime, KeyEvent.KEYCODE_DPAD_DOWN)
            val saveButton = compose.onNodeWithText("Save & test")
            saveButton.assertIsFocused()

            // Submit from Save & test and wait for the 401 failure feedback.
            saveButton.performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Could not reach Home Assistant", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            assertFalse("Dialog must stay open on auth error", dismissed)

            // D-pad Up must navigate back to the token field without dismissing.
            dpad(runtime, KeyEvent.KEYCODE_DPAD_UP)
            tokenField.assertIsFocused()
            assertFalse("Dialog must still be open after navigating to token", dismissed)
        } finally {
            compose.runOnIdle { runtime.close() }
            controller.close()
            server.shutdown()
            Prefs.haServerUrl = prevUrl
            Prefs.haAccessToken = prevToken
        }
    }

    @Test
    fun submittingFromTokenFieldWithCenterLeavesDialogOpenWithFeedback() {
        val prevUrl = Prefs.haServerUrl
        val prevToken = Prefs.haAccessToken
        Prefs.haServerUrl = ""
        Prefs.haAccessToken = ""

        val runtime = FocusRuntime()
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("401: Unauthorized"))
        server.start()
        val controller = HomeAssistantVolumeController(client = HomeAssistantClient())
        var dismissed = false

        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        HaCredentialsDialog(
                            haVolume = controller,
                            onDismiss = { dismissed = true }
                        )
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }

            val fields = compose.onAllNodes(hasSetTextAction())
            val urlField = fields[0]
            val tokenField = fields[1]

            urlField.assertIsFocused()
            urlField.performTextInput(server.url("/").toString().trimEnd('/'))

            dpad(runtime, KeyEvent.KEYCODE_DPAD_DOWN)
            tokenField.assertIsFocused()
            tokenField.performTextInput("bad-token")

            // Press and release Center directly from the token field: release must
            // not land on Cancel and dismiss the dialog.
            tokenField.performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Could not reach Home Assistant", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }

            assertFalse("Dialog must stay open when submitting from token field", dismissed)
            tokenField.assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
            controller.close()
            server.shutdown()
            Prefs.haServerUrl = prevUrl
            Prefs.haAccessToken = prevToken
        }
    }

    private fun dpad(runtime: FocusRuntime, keyCode: Int) {
        compose.runOnIdle {
            runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) { false }
            runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, keyCode)) { false }
        }
        compose.waitForIdle()
    }
}
