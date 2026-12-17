package com.hans.aura.ui.common

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
class FocusTraceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun ownerLogsMovesAndClearsWithoutLoggingTheItemKey() {
        val first = FocusRequester()
        val second = FocusRequester()
        lateinit var manager: FocusManager
        compose.setContent {
            InstallFocusTrace("test")
            val focusManager = LocalFocusManager.current
            SideEffect { manager = focusManager }
            Column(Modifier.focusTraceRegion("fixture")) {
                Box(Modifier.size(40.dp).focusTraceItem("first", "private-fixture-key")
                    .focusRequester(first).focusable())
                Box(Modifier.size(40.dp).focusTraceItem("second")
                    .focusRequester(second).focusable())
            }
        }
        compose.runOnIdle {
            FocusTrace.because("restore") { first.requestFocus() }
            FocusTrace.withKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 2)) {
                second.requestFocus()
            }
            manager.clearFocus(force = true)
        }
        val logs = ShadowLog.getLogsForTag("AuraFocus").map { it.msg }
        assertTrue(logs.any { "reason=restore" in it && "after=fixture/first#" in it })
        assertTrue(logs.any {
            "reason=user_key" in it && "before=fixture/first#" in it &&
                "after=fixture/second:" in it && "key=20 action=0 repeat=2" in it
        })
        assertTrue(logs.any { "reason=cleared" in it && "after=none" in it })
        assertFalse(logs.any { "private-fixture-key" in it })
    }
}
