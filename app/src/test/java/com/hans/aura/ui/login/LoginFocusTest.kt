package com.hans.aura.ui.login

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Session
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.theme.AuraTheme
import java.time.Duration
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
class LoginFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val server = "http://127.0.0.1:1"

    @Test
    fun navigatesProfilesFieldsAndOnlyEnabledActions() = withLogin {
        focus("Username")
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus(server)
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus("First profile")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Second profile")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Second profile")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus(server)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Username")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Password")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Sign in with a code")
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus("Password")
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus("Username").performTextInput("Test user")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Password")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Sign in")
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Sign in with a code")
    }

    @Test
    fun quickConnectTrapsArrowsAndReturnsToLauncherOnBack() = withLogin {
        openDemo()
        for (key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            move(key)
            focus("Cancel")
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        frames()
        focus("Sign in with a code")
    }

    @Test
    fun quickConnectCancelOkReturnsToLauncher() = withLogin {
        openDemo()
        focus("Cancel").performKeyInput { pressKey(Key.DirectionCenter) }
        frames()
        focus("Sign in with a code")
    }

    @Test
    fun backendSelectorNavigatesAndAdaptsFormFields() = withLogin {
        focus("Username")
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus(server)
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus("First profile")
        move(KeyEvent.KEYCODE_DPAD_UP)
        focus("Jellyfin")
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Navidrome").performKeyInput { pressKey(Key.DirectionCenter) }
        frames()
        compose.onNodeWithText("Navidrome support is coming soon").assertDoesNotExist()
        compose.onNodeWithText("Username").assertExists()
        compose.onNodeWithText("Sign in with a code").assertDoesNotExist()
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        focus("Plex").performKeyInput { pressKey(Key.DirectionCenter) }
        frames()
        compose.onNodeWithText("Plex support is coming soon").assertDoesNotExist()
        compose.onNodeWithText("Plex token").assertExists()
        compose.onNodeWithText("Username").assertDoesNotExist()
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus(server)
        move(KeyEvent.KEYCODE_DPAD_DOWN)
        focus("Plex token")
    }

    @Test
    fun quickConnectConnectionErrorReturnsToLauncher() = withLogin {
        repeat(3) { move(KeyEvent.KEYCODE_DPAD_DOWN) }
        focus("Sign in with a code").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Could not reach the server", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        frames()
        focus("Sign in with a code")
    }

    private lateinit var runtime: FocusRuntime
    private val demo = mutableStateOf<String?>(null)

    private fun openDemo() {
        compose.runOnIdle { demo.value = "123456" }
        frames()
        focus("Cancel")
    }

    private fun focus(label: String) = compose.onNodeWithText(label).assertIsFocused()

    private fun move(code: Int) {
        compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        frames()
    }

    private fun frames() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.waitForIdle()
        }
    }

    private fun withLogin(body: () -> Unit) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        for ((id, label) in listOf("p1" to "First profile", "p2" to "Second profile")) {
            app.container.auth.save(Session(server, id, label, "fixture-token", "fixture-device"))
        }
        app.container.auth.clearSession()
        runtime = FocusRuntime()
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        LoginScreen(app, onSignedIn = {}, initialServerUrl = server, debugDemoCode = demo.value)
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            frames()
            body()
        } finally {
            compose.runOnIdle { runtime.close() }
            app.container.auth.clear()
        }
    }
}
