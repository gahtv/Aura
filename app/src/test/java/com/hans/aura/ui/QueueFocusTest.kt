package com.hans.aura.ui

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.Session
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.FocusHandoffHost
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.nowplaying.NowPlayingTopRow
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.QueueEntry
import com.hans.aura.ui.queue.QueueScreen
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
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

    private val app = ApplicationProvider.getApplicationContext<AuraApp>()

    @After
    fun tearDown() {
        ContextMenuHost.close()
        app.jellyfin.auth.clear()
    }

    @Test
    fun openingEmptyQueueWithDpadFocusesItsBackButton() {
        showNowPlaying(emptyList())
        openQueue()

        compose.onNodeWithText("Queue is empty").assertIsDisplayed()
        compose.onNodeWithText("Save queue as playlist").assertDoesNotExist()
        compose.onNodeWithText("Back").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithContentDescription("Home").assertDoesNotExist()
        compose.onNodeWithText("Queue").assertIsDisplayed()
    }

    @Test
    fun saveQueueMovesToQueueHeaderAndReturnsFocusAfterPickerDismissal() {
        app.jellyfin.auth.save(Session("http://127.0.0.1:9/", "user", "test", "token", "device"))
        val tracks = listOf(Fixtures.domainTrack("First track"), Fixtures.domainTrack("Second track"))
        showNowPlaying(tracks)
        val save = compose.onNodeWithText("Save queue as playlist")
        save.assertDoesNotExist()
        openQueue()

        compose.onNodeWithText("Back").performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        save.assertIsDisplayed().assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }

        compose.onNodeWithText("New playlist…").assertIsFocused()
        compose.runOnIdle { assertEquals(tracks, ContextMenuHost.pickerTracks) }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("New playlist…").assertDoesNotExist()
        save.assertIsFocused()
    }

    @Test
    fun toolbarAndEachRowActionHaveExplicitEdges() {
        showNowPlaying(listOf(Fixtures.domainTrack("First track"), Fixtures.domainTrack("Second track")))
        openQueue()

        val first = compose.onNodeWithText("First track")
        val second = compose.onNodeWithText("Second track")
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText("Repeat off").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        first.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        second.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onAllNodesWithText("•••")[1].assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionDown) }
        compose.onAllNodesWithText("•••")[1].assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        second.assertIsFocused()
    }

    @Test
    fun removingFirstVisibleDuplicateDoesNotJumpToLaterCopy() {
        val repeated = Fixtures.domainTrack("Song A")
        val intervening = (1..15).map { Fixtures.domainTrack("Intervening $it") }
        val tracks = listOf(repeated) + intervening + listOf(repeated)
        val entries = tracks.mapIndexed { index, track -> QueueEntry(index + 1L, index, track) }
        val player = showNowPlaying(tracks, entries)
        openQueue()

        compose.onNodeWithText("Song A").assertIsDisplayed()
        compose.onNodeWithText("Intervening 1").assertIsDisplayed()
        compose.onNodeWithText("Intervening 15").assertDoesNotExist()

        // Retire the first copy's entry ID while preserving every remaining
        // row's ID, matching PlayerConnection.removeFromQueue(0).
        val remainingTracks = tracks.drop(1)
        val remainingEntries = entries.drop(1).mapIndexed { index, entry ->
            entry.copy(queueIndex = index)
        }
        compose.runOnIdle {
            ReflectionHelpers.getField<MutableStateFlow<List<Track>>>(player, "_queue").value =
                remainingTracks
            ReflectionHelpers.getField<MutableStateFlow<List<QueueEntry>>>(player, "_playOrder").value =
                remainingEntries
        }
        compose.waitForIdle()

        compose.onNodeWithText("Intervening 1").assertIsDisplayed()
        compose.onNodeWithText("Intervening 15").assertDoesNotExist()
        compose.onNodeWithText("Song A").assertDoesNotExist()
    }

    private fun showNowPlaying(
        tracks: List<Track>,
        entries: List<QueueEntry> = tracks.mapIndexed { index, track ->
            QueueEntry(index + 1L, index, track)
        }
    ): PlayerConnection {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { null }
        ReflectionHelpers.getField<MutableStateFlow<Boolean>>(player, "_queueReady").value = true
        ReflectionHelpers.getField<MutableStateFlow<List<Track>>>(player, "_queue").value = tracks
        ReflectionHelpers.getField<MutableStateFlow<List<QueueEntry>>>(player, "_playOrder").value =
            entries
        val nav = NavState().apply { openNowPlaying() }

        compose.setContent {
            AuraTheme {
                FocusHandoffHost {
                    Box {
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
                                    item = tracks.firstOrNull(),
                                    onBack = nav.actions::onBack,
                                    onOpenQueue = nav.actions::onOpenQueue,
                                    onFindLyrics = null,
                                    onToggleLyrics = {}
                                )
                                Screen.Queue -> QueueScreen(player, nav.actions::onBack)
                                else -> error("Unexpected destination: ${nav.top}")
                            }
                        }
                        ContextMenuHosts(app)
                    }
                }
            }
        }
        return player
    }

    private fun openQueue() {
        compose.onNodeWithText("Queue")
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
    }
}
