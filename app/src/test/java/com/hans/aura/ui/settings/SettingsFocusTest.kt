package com.hans.aura.ui.settings

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Session
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class SettingsFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun backAndCancelRestoreTheirOwnSettingsOpeners() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        app.container.auth.installSession(Session("http://127.0.0.1:1", "user", "test", "token", "device"))
        val runtime = FocusRuntime()
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            SettingsScreen(
                                app,
                                onRefreshLibrary = {},
                                onSignInAgain = { error("Unexpected confirmation") },
                                onChangeServer = { error("Unexpected confirmation") },
                                onSignOut = { error("Unexpected confirmation") }
                            )
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            val changeServer = compose.onNodeWithText("Change server")
            changeServer.performSemanticsAction(SemanticsActions.RequestFocus)
            changeServer.performKeyInput { pressKey(Key.DirectionCenter) }
            val cancel = compose.onNodeWithText("Cancel").assertIsFocused()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            changeServer.assertIsFocused()

            val signInAgain = compose.onNodeWithText("Sign in again")
            signInAgain.performSemanticsAction(SemanticsActions.RequestFocus)
            signInAgain.performKeyInput { pressKey(Key.DirectionCenter) }
            cancel.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            signInAgain.assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
            app.container.auth.clear()
        }
    }

    @Test
    fun directionalContractCrossesSectionsAndReturnsFromRailToSameRow() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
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
                        NavigationRailLayout(true, RailDestination.Settings, null, onSelect = {}) {
                            CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                                SettingsScreen(app, {}, {}, {}, {})
                            }
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            val signIn = compose.onNodeWithText("Sign in again")
            val changeServer = compose.onNodeWithText("Change server")
            val refresh = compose.onNodeWithText("Refresh library now")
            signIn.assertIsFocused()
            compose.onNodeWithContentDescription("Settings").assertIsNotFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            changeServer.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            changeServer.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            refresh.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            val rail = compose.onNodeWithContentDescription("Settings").assertIsFocused()
            rail.performKeyInput { pressKey(Key.DirectionRight) }
            refresh.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            signIn.assertIsFocused()
        } finally {
            compose.runOnIdle { runtime.close() }
            app.container.auth.clear()
        }
    }

    @Test
    fun haQuickTestFocusIdsMatchEntityCapabilities() {
        assertEquals(
            emptyList<String>(),
            haQuickTestFocusIds(HaVolumeState(enabled = true, configured = true))
        )
        assertEquals(
            listOf("ha_test_mute"),
            haQuickTestFocusIds(HaVolumeState(enabled = true, configured = true, supportsMute = true))
        )
        assertEquals(
            listOf("ha_test_down", "ha_test_up"),
            haQuickTestFocusIds(HaVolumeState(enabled = true, configured = true, supportsStep = true))
        )
        assertEquals(
            listOf("ha_test_down", "ha_test_mute", "ha_test_up"),
            haQuickTestFocusIds(
                HaVolumeState(
                    enabled = true,
                    configured = true,
                    supportsSet = true,
                    supportsMute = true
                )
            )
        )
    }
}
