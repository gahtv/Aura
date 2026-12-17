package com.hans.aura.ui.common

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FocusRuntimeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun dispatchRoutesAnAuthoredMoveAndBoundaryButDelegatesUnmappedInput() {
        val runtime = FocusRuntime()
        val entry = FocusRequester()
        val region = RegionId("content")
        compose.setContent {
            CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                    val scope = checkNotNull(LocalFocusScope.current)
                    val first = FocusId(scope, region, TargetKey("first"))
                    val last = FocusId(scope, region, TargetKey("last"))
                    Row {
                        androidx.compose.foundation.layout.Box(
                            Modifier.size(64.dp).testTag("first").focusRequester(entry)
                                .coordinatedFocusTarget(runtime, first, ownsMovement = true) {
                                    if (it == Dpad.Right) Edge.Move(last) else Edge.Unmapped
                                }.focusable()
                        )
                        androidx.compose.foundation.layout.Box(
                            Modifier.size(64.dp).testTag("last")
                                .coordinatedFocusTarget(runtime, last, ownsMovement = true) {
                                    if (it == Dpad.Right) Edge.Stay else Edge.Unmapped
                                }.focusable()
                        )
                    }
                }
            }
        }

        fun dispatch(key: Int, action: Int = KeyEvent.ACTION_DOWN, expected: Boolean) {
            compose.runOnIdle {
                var called = false
                val handled = runtime.dispatch(KeyEvent(action, key)) { called = true; false }
                if (expected) {
                    assertTrue(handled)
                    assertFalse(called)
                } else {
                    assertFalse(handled)
                    assertTrue(called)
                }
            }
        }

        try {
            compose.runOnIdle { runtime.windowActive(true); entry.requestFocus() }
            compose.onNodeWithTag("first").assertIsFocused()
            dispatch(KeyEvent.KEYCODE_DPAD_RIGHT, expected = true)
            compose.onNodeWithTag("last").assertIsFocused()
            dispatch(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP, expected = true)
            dispatch(KeyEvent.KEYCODE_DPAD_RIGHT, expected = true)
            compose.onNodeWithTag("last").assertIsFocused()
            dispatch(KeyEvent.KEYCODE_DPAD_LEFT, expected = false)
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    @Test fun nearestHorizontalTargetPicksVisuallyAlignedAndIgnoresEmptyBounds() {
        val scope = ScopeId(1)
        val region = RegionId("r")
        fun id(k: String) = FocusId(scope, region, TargetKey(k))
        val origin = Rect(left = 400f, top = 0f, right = 500f, bottom = 100f) // center = 450
        val left = id("left") to Rect(0f, 120f, 150f, 220f)
        val direct = id("direct") to Rect(380f, 120f, 520f, 220f)
        val right = id("right") to Rect(600f, 120f, 750f, 220f)
        val empty = id("empty") to Rect(450f, 120f, 450f, 220f)

        assertEquals(id("direct"), nearestHorizontalTarget(origin, listOf(left, empty, right, direct)))
        assertEquals(id("left"), nearestHorizontalTarget(Rect(10f, 0f, 50f, 50f), listOf(left, right)))
        assertEquals(id("right"), nearestHorizontalTarget(Rect(900f, 0f, 960f, 50f), listOf(left, right)))
        assertNull(nearestHorizontalTarget(origin, listOf(empty)))
        assertNull(nearestHorizontalTarget(Rect.Zero, listOf(left, right)))
    }
}
