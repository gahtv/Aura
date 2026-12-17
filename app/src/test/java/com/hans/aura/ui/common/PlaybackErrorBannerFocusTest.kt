package com.hans.aura.ui.common

import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.hans.aura.ui.player.PlaybackError
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class PlaybackErrorBannerFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private enum class Dismissal { Back, Dismiss, Retry }

    @Test
    fun backReturnsFocusToTheExactPreviouslyFocusedControl() =
        assertDismissalRestoresFocus(Dismissal.Back)

    @Test
    fun dismissReturnsFocusToTheExactPreviouslyFocusedControl() =
        assertDismissalRestoresFocus(Dismissal.Dismiss)

    @Test
    fun retryReturnsFocusToTheExactPreviouslyFocusedControl() =
        assertDismissalRestoresFocus(Dismissal.Retry)

    @Test
    fun backRestoresFocusInsideNestedRailAndDestinationGroups() {
        val rootFocus = FocusRequester()
        val contentFocus = FocusRequester()
        val railFocus = FocusRequester()
        val destFocus = FocusRequester()
        val railSecond = FocusRequester()
        val destFirst = FocusRequester()
        val destSecond = FocusRequester()
        var error by mutableStateOf<PlaybackError?>(null)
        compose.setContent {
            AuraTheme {
                Box(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .focusRequester(rootFocus)
                            .focusGroup()
                    ) {
                        Column(
                            Modifier
                                .focusRequester(railFocus)
                                .focusRestorer()
                                .focusGroup()
                        ) {
                            Box(Modifier.size(48.dp).testTag("railFirst").focusable())
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("railSecond")
                                    .focusRequester(railSecond)
                                    .focusable()
                            )
                        }
                        Box(
                            Modifier
                                .focusRequester(contentFocus)
                                .focusRestorer()
                                .focusGroup()
                        ) {
                            DestinationFocusGate(
                                active = true,
                                restoreFocus = true,
                                focusRequester = destFocus
                            ) {
                                Column {
                                    Box(
                                        Modifier
                                            .size(48.dp)
                                            .testTag("destFirst")
                                            .focusRequester(destFirst)
                                            .focusable()
                                    )
                                    Box(
                                        Modifier
                                            .size(48.dp)
                                            .testTag("destSecond")
                                            .focusRequester(destSecond)
                                            .focusable()
                                    )
                                }
                            }
                        }
                    }
                    error?.let {
                        PlaybackErrorBanner(
                            error = it,
                            canRetry = true,
                            onRetry = { error = null },
                            onDismiss = { error = null },
                            claimFocus = true,
                            returnTargets = listOf(destFocus, railFocus, contentFocus, rootFocus),
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }
        }

        // 1. Nested navigation rail focus group -> banner -> Back -> restores railSecond
        compose.runOnIdle { railSecond.requestFocus() }
        compose.onNodeWithTag("railSecond").assertIsFocused()
        compose.runOnIdle {
            error = PlaybackError(UiText.Raw("Playback error."), "ERROR_CODE_IO_UNSPECIFIED")
        }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithTag("railSecond").assertIsFocused()

        // 2. Nested DestinationFocusGate (e.g. Now Playing) -> banner -> Back -> restores destSecond
        compose.runOnIdle { destSecond.requestFocus() }
        compose.onNodeWithTag("destSecond").assertIsFocused()
        compose.runOnIdle {
            error = PlaybackError(UiText.Raw("Playback error."), "ERROR_CODE_IO_UNSPECIFIED")
        }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithTag("destSecond").assertIsFocused()

        // 3. After dismissal, moving to destFirst and pressing D-pad Left into the rail
        //    then returning via contentFocus.requestFocus() must restore destFirst (not stale destSecond).
        compose.runOnIdle { destFirst.requestFocus() }
        compose.onNodeWithTag("destFirst").assertIsFocused()
        compose.onNodeWithTag("destFirst").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        compose.runOnIdle { contentFocus.requestFocus() }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithTag("destFirst").assertIsFocused()
    }

    private fun assertDismissalRestoresFocus(dismissal: Dismissal) {
        val contentFocus = FocusRequester()
        val firstFocus = FocusRequester()
        val secondFocus = FocusRequester()
        var error by mutableStateOf<PlaybackError?>(null)
        var retries = 0
        compose.setContent {
            AuraTheme {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .focusRequester(contentFocus)
                            .focusRestorer()
                            .focusGroup()
                    ) {
                        Column {
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("first")
                                    .focusRequester(firstFocus)
                                    .focusable()
                            )
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .testTag("second")
                                    .focusRequester(secondFocus)
                                    .focusable()
                            )
                        }
                    }
                    error?.let {
                        PlaybackErrorBanner(
                            error = it,
                            canRetry = true,
                            onRetry = {
                                retries++
                                error = null
                            },
                            onDismiss = { error = null },
                            claimFocus = true,
                            returnFocus = contentFocus,
                            modifier = Modifier.align(Alignment.BottomCenter)
                        )
                    }
                }
            }
        }
        compose.runOnIdle { secondFocus.requestFocus() }
        compose.onNodeWithTag("second").assertIsFocused()

        compose.runOnIdle {
            error = PlaybackError(
                UiText.Raw("Can't reach the music server. Check the connection and try again."),
                "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"
            )
        }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertIsFocused()

        when (dismissal) {
            Dismissal.Back -> compose.runOnUiThread {
                compose.activity.onBackPressedDispatcher.onBackPressed()
            }
            Dismissal.Dismiss -> compose.onNodeWithText("Dismiss")
                .performSemanticsAction(SemanticsActions.OnClick)
            Dismissal.Retry -> compose.onNodeWithText("Retry")
                .performSemanticsAction(SemanticsActions.OnClick)
        }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()

        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        compose.onNodeWithTag("second").assertIsFocused()
        compose.onNodeWithTag("first").assertIsNotFocused()
        if (dismissal == Dismissal.Retry) assertEquals(1, retries)
    }
}
