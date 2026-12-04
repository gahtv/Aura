package com.hans.aura.ui

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.FocusHandoffHost
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.nowplaying.NowPlayingTopRow
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.queue.QueueScreen
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class QueueFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun openingEmptyQueueWithDpadFocusesItsBackButton() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app, app.jellyfin) { null }
        ReflectionHelpers.getField<MutableStateFlow<Boolean>>(player, "_queueReady").value = true
        val nav = NavState().apply { openNowPlaying() }

        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    NavigationRailLayout(
                        showRail = nav.top != Screen.NowPlaying,
                        selected = RailDestination.forStack(nav.stack),
                        playback = null,
                        onSelect = {}
                    ) {
                        when (nav.top) {
                            Screen.NowPlaying -> NowPlayingTopRow(
                                visible = true,
                                lyricsMode = false,
                                item = null,
                                queue = emptyList(),
                                onBack = nav.actions::onBack,
                                onOpenQueue = nav.actions::onOpenQueue,
                                onFindLyrics = null,
                                onToggleLyrics = {}
                            )
                            Screen.Queue -> QueueScreen(player, nav.actions::onBack, nav.pendingFocus)
                            else -> error("Unexpected destination: ${nav.top}")
                        }
                    }
                }
            }
        }

        compose.onNodeWithText("Queue")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }

        compose.onNodeWithText("Queue is empty").assertIsDisplayed()
        compose.onNodeWithText("Back").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithContentDescription("Home").assertDoesNotExist()
        compose.onNodeWithText("Queue").assertIsDisplayed()
    }
}
