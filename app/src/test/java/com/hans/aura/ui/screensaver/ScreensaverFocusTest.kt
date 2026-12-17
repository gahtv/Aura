package com.hans.aura.ui.screensaver

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.Prefs
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.theme.AuraTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The press that ends the in-app screensaver never reaches the app's focus runtime. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class ScreensaverFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<AuraApp>()
    private val state = IdleScreensaver()
    private val runtime = FocusRuntime()

    @After
    fun tearDown() {
        compose.runOnIdle { runtime.close() }
        app.container.player.value?.teardown()
        app.container.player.value = null
    }

    @Test
    fun theArrowThatEndsItLeavesCoordinatedFocusWhereItWas() {
        val player = app.connectPlayer(Fixtures.domainTrack("Song"), playing = true)
        Prefs.screensaverInApp = true
        val entry = FocusRequester()
        val region = RegionId("content")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    BehindScreensaver(state) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            val scope = checkNotNull(LocalFocusScope.current)
                            val first = FocusId(scope, region, TargetKey("first"))
                            val last = FocusId(scope, region, TargetKey("last"))
                            Row {
                                Box(
                                    Modifier.size(64.dp).testTag("first").focusRequester(entry)
                                        .coordinatedFocusTarget(runtime, first, ownsMovement = true) {
                                            if (it == Dpad.Right) Edge.Move(last) else Edge.Unmapped
                                        }.focusable()
                                )
                                Box(
                                    Modifier.size(64.dp).testTag("last")
                                        .coordinatedFocusTarget(runtime, last, ownsMovement = true) {
                                            if (it == Dpad.Right) Edge.Stay else Edge.Unmapped
                                        }.focusable()
                                )
                            }
                        }
                    }
                    IdleScreensaverHost(app, player, state) { "home" }
                }
            }
        }
        advance(100)
        compose.runOnIdle {
            runtime.windowActive(true)
            entry.requestFocus()
        }
        advance(100)
        compose.onNodeWithTag("first").assertIsFocused()

        advance(IdleScreensaver.IDLE_MS + 100)
        advance(2_000)
        assertTrue(state.showing)

        assertTrue(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue("release", key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        advance(1_000)
        assertFalse(state.showing)
        compose.onNodeWithTag("first").assertIsFocused()

        assertTrue("the next press moves", key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT)
        advance(100)
        compose.onNodeWithTag("last").assertIsFocused()
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)
        compose.waitForIdle()
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        compose.waitForIdle()
    }

    /** MainActivity's order: the screensaver first, then the focus runtime. */
    private fun key(action: Int, code: Int): Boolean = compose.runOnUiThread<Boolean> {
        val event = KeyEvent(0, 0, action, code, 0)
        state.onKey(event, app.container.player.value) ?: runtime.dispatch(event) { false }
    }
}
