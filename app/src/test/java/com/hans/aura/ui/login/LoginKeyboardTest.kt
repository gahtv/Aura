package com.hans.aura.ui.login

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class LoginKeyboardTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var inputSessions = 0

    @Test
    fun focusAndPhysicalTypingDoNotStartTheOnScreenKeyboard() {
        showLogin()
        for (placeholder in listOf("http://server:8096", "Password", "Username")) {
            compose.onNodeWithText(placeholder)
                .performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused()
        }
        compose.runOnIdle { assertEquals("Focus must not start the IME", 0, inputSessions) }

        compose.onNodeWithText("Username").performKeyInput { pressKey(Key.A) }
        compose.onNodeWithText("a").assertIsFocused()
        compose.runOnIdle { assertEquals("Physical typing must not start the IME", 0, inputSessions) }
    }

    @Test
    fun physicalEnterAdvancesLoginWithoutStartingTheOnScreenKeyboard() {
        showLogin()
        val server = compose.onNodeWithText("http://server:8096")
        server.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        server.performKeyInput { pressKey(Key.Enter) }
        compose.runOnIdle { assertEquals("Enter must not start the IME", 0, inputSessions) }

        compose.onNodeWithText("Username").assertIsFocused()
            .performKeyInput { pressKey(Key.NumPadEnter) }
        compose.onNodeWithText("Password").assertIsFocused()
        compose.runOnIdle { assertEquals("Numpad Enter must not start the IME", 0, inputSessions) }
    }

    @Test
    fun enterFromADpadStartsTheOnScreenKeyboard() {
        showLogin()
        compose.onNodeWithText("Username")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()

        compose.runOnIdle {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                compose.activity.dispatchKeyEvent(
                    KeyEvent(now, now, action, KeyEvent.KEYCODE_ENTER, 0, 0,
                        KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD)
                )
            }
        }

        compose.onNodeWithText("Username").assertIsFocused()
        compose.runOnIdle { assertEquals("D-pad Enter must start the IME", 1, inputSessions) }
    }

    @Test
    fun remoteClickStartsTheOnScreenKeyboard() {
        showLogin()
        val username = compose.onNodeWithText("Username")
        username.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { assertEquals("Focus must not start the IME", 0, inputSessions) }

        username.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals("Remote click must start the IME", 1, inputSessions) }

        compose.onNodeWithText("Password")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
        compose.runOnIdle { assertEquals("Focus on another field must not start the IME", 1, inputSessions) }
    }

    @Test
    fun tappingThePasswordStartsTheOnScreenKeyboard() {
        showLogin()
        val password = compose.onNodeWithText("Password")
        password.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { assertEquals("Focus must not start the IME", 0, inputSessions) }

        password.performTouchInput { click() }
        compose.runOnIdle { assertEquals("Tap must start the IME", 1, inputSessions) }
    }

    @Test
    @Config(shadows = [ImeInsetsView::class])
    fun imeNextKeepsTheKeyboardOpenUntilItIsDismissed() {
        showLogin()
        val username = compose.onNodeWithText("Username")
        username.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        username.performKeyInput { pressKey(Key.DirectionCenter) }
        setImeVisibility(visible = true)
        val sessionsBeforeNext = compose.runOnIdle { inputSessions }

        username.performImeAction()
        compose.onNodeWithText("Password").assertIsFocused()
        compose.runOnIdle { assertEquals("IME Next must start input on Password", sessionsBeforeNext + 1, inputSessions) }

        setImeVisibility(visible = false)
        username.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { assertEquals("Focus must not reopen a dismissed IME", sessionsBeforeNext + 1, inputSessions) }
    }

    private fun setImeVisibility(visible: Boolean) {
        compose.runOnIdle {
            ImeInsetsView.imeVisible = visible
            compose.activity.window.decorView.viewTreeObserver.dispatchOnGlobalLayout()
        }
    }

    @Implements(className = "android.view.ViewRootImpl", isInAndroidSdk = false)
    class ImeInsetsView : ShadowViewRootImpl() {
        @Implementation
        override fun getWindowInsets(forceConstruct: Boolean): WindowInsets =
            WindowInsets.Builder(super.getWindowInsets(forceConstruct))
                .setVisible(WindowInsets.Type.ime(), imeVisible)
                .build()

        companion object {
            var imeVisible = false
        }
    }

    private fun showLogin() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        compose.setContent {
            InterceptPlatformTextInput(interceptor = { _, _ ->
                inputSessions++
                awaitCancellation()
            }) {
                AuraTheme { LoginScreen(app, onSignedIn = {}) }
            }
        }
    }
}
