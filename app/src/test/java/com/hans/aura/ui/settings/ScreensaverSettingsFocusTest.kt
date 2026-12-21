package com.hans.aura.ui.settings

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class ScreensaverSettingsFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun theScreensaverRowsAreInTheSettingsGraph() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        Prefs.init(app)
        app.container.auth.installSession(Session("http://127.0.0.1:1", "user", "test", "token", "device"))
        val runtime = FocusRuntime()
        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            SettingsScreen(app, {}, {}, {}, {})
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Also inside Aura"))
            val cover = compose.onNodeWithText("Cover")
            val inApp = compose.onNodeWithText("Also inside Aura")
            cover.performSemanticsAction(SemanticsActions.RequestFocus)
            cover.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            inApp.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            cover.assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
            app.container.auth.clear()
        }
    }
}
