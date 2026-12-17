package com.hans.aura.ui

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.media3.common.Player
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
    fun backButtonsAreUsableWhileMetadataLoadsAndAfterAnEmptyQueueResolves() {
        val player = showNowPlaying(emptyList())
        val ready = ReflectionHelpers.getField<MutableStateFlow<Boolean>>(player, "_queueReady")
        compose.runOnIdle { ready.value = false }
        val back = compose.onNodeWithText("Back")
        openQueue()
        compose.onNodeWithText("Loading queue…").assertIsDisplayed()
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Queue").assertIsDisplayed()

        compose.runOnIdle { ready.value = true }
        openQueue()
        compose.onNodeWithText("Queue is empty").assertIsDisplayed()
        for (key in listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionRight)) {
            back.assertIsFocused().performKeyInput { pressKey(key) }
        }
        back.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithText("Sleep off").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        back.assertIsFocused()
        pressBack()
        compose.onNodeWithText("Queue").assertIsDisplayed()
    }

    @Test
    fun rowsSelectTheirOwnTrackAndBackExitsFromRowsAndOverflows() {
        val tracks = List(26) { Fixtures.domainTrack("Track ${it + 1}") }
        val player = showNowPlaying(tracks)
        PlayerFocusSession(app, player, tracks).use { session ->
            fun reach(index: Int) {
                openQueue()
                focusRow(index, tracks[index].name)
            }
            for ((index, track) in tracks.withIndex()) {
                reach(index)
                val row = awaitFocused(track.name)
                row.performKeyInput { pressKey(Key.DirectionCenter) }
                compose.runOnIdle { assertEquals(index, session.engine.currentMediaItemIndex) }
                row.assertIsFocused()
                pressBack()
                compose.onNodeWithText("Queue").assertIsDisplayed()

                reach(index)
                row.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
                val overflow = compose.onNode(hasText("•••") and isFocused()).assertIsFocused()
                if (index == 0) {
                    overflow.performKeyInput { pressKey(Key.DirectionUp) }
                    awaitFocused("Repeat off").performKeyInput { pressKey(Key.DirectionDown) }
                    awaitFocused(track.name)
                    row.performKeyInput { pressKey(Key.DirectionRight) }
                    overflow.performKeyInput { pressKey(Key.DirectionDown) }
                    compose.onAllNodesWithText("•••")[1].assertIsFocused()
                } else if (index == tracks.lastIndex) {
                    val id = overflow.fetchSemanticsNode().id
                    overflow.performKeyInput { pressKey(Key.DirectionDown) }
                    assertEquals(id, overflow.fetchSemanticsNode().id)
                }
                pressBack()
                compose.onNodeWithText("Queue").assertIsDisplayed()
            }
        }
    }

    @Test
    fun queueRepeatCyclesPlaybackModeOnCenter() {
        val tracks = listOf(Fixtures.domainTrack("Queued track"))
        val player = showNowPlaying(tracks)
        PlayerFocusSession(app, player, tracks).use { session ->
            openQueue()
            compose.onNodeWithText("Repeat off").performSemanticsAction(SemanticsActions.RequestFocus)
                .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(timeoutMillis = 3_000) {
                compose.runOnIdle { session.engine.repeatMode == Player.REPEAT_MODE_ALL }
            }
        }
    }

    @Test
    fun queueMenusTrapFocusRestoreTheirOpenerAndApplyEachAvailableAction() {
        val tracks = List(5) { Fixtures.domainTrack("Track ${it + 1}") }
        val player = showNowPlaying(tracks)
        PlayerFocusSession(app, player, tracks).use { session ->
            val actions = mapOf(
                0 to listOf("Move down", "Remove from queue"),
                2 to listOf("Move up", "Move to top", "Move down", "Remove from queue"),
                4 to listOf("Move up", "Move to top", "Remove from queue")
            )
            val overflow = compose.onNode(hasText("•••") and isFocused())
            for ((row, menu) in actions) {
                for ((index, action) in menu.withIndex()) {
                    compose.runOnIdle {
                        session.setQueue(tracks, index = 1)
                    }
                    compose.waitUntil(timeoutMillis = 3_000) {
                        player.queue.value == tracks && player.queueIndex.value == 1 &&
                            player.playOrder.value.map { it.track } == tracks
                    }
                    openQueue()
                    focusRow(row, tracks[row].name)
                    awaitFocused(tracks[row].name)
                        .performKeyInput { pressKey(Key.DirectionRight) }
                    val opener = overflow.fetchSemanticsNode().id
                    fun openAction() {
                        overflow.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
                        repeat(index) { i ->
                            compose.onNodeWithText(menu[i]).assertIsFocused()
                                .performKeyInput { pressKey(Key.DirectionDown) }
                        }
                    }
                    openAction()
                    val target = compose.onNodeWithText(action).assertIsFocused()
                    for (key in listOf(Key.DirectionLeft, Key.DirectionRight)) {
                        target.performKeyInput { pressKey(key) }.assertIsFocused()
                    }
                    target.performKeyInput { pressKey(Key.DirectionUp) }
                    compose.onNodeWithText(menu[(index - 1).coerceAtLeast(0)]).assertIsFocused()
                    if (index > 0) {
                        compose.onNodeWithText(menu[index - 1]).performKeyInput { pressKey(Key.DirectionDown) }
                    }
                    target.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
                    compose.onNodeWithText(menu[(index + 1).coerceAtMost(menu.lastIndex)]).assertIsFocused()
                    if (index < menu.lastIndex) {
                        compose.onNodeWithText(menu[index + 1]).performKeyInput { pressKey(Key.DirectionUp) }
                    }
                    target.assertIsFocused()
                    pressBack()
                    assertEquals(opener, overflow.fetchSemanticsNode().id)
                    openAction()
                    target.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
                    val expected = tracks.map { it.id }.toMutableList()
                    val moved = expected.removeAt(row)
                    when (action) {
                        "Move up" -> expected.add(row - 1, moved)
                        "Move to top" -> expected.add(0, moved)
                        "Move down" -> expected.add(row + 1, moved)
                    }
                    compose.runOnIdle {
                        assertEquals(expected, List(session.engine.mediaItemCount) {
                            session.engine.getMediaItemAt(it).mediaId
                        })
                    }
                    if (action == "Remove from queue") {
                        compose.onNodeWithText(tracks.first { it.id == expected[row.coerceAtMost(expected.lastIndex)] }.name)
                            .assertIsFocused()
                    } else overflow.assertIsFocused()
                    pressBack()
                    compose.onNodeWithText("Queue").assertIsDisplayed()
                }
            }
        }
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
                                Screen.Queue -> {
                                    BackHandler(onBack = nav.actions::onBack)
                                    QueueScreen(player, nav.actions::onBack)
                                }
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

    private fun pressBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun awaitFocused(label: String): SemanticsNodeInteraction {
        val target = hasText(label) and isFocused()
        compose.waitUntilAtLeastOneExists(target, timeoutMillis = 3_000)
        return compose.onNode(target)
    }

    private fun focusRow(index: Int, label: String) {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex))
            .performScrollToIndex(index)
        compose.onNodeWithText(label).performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
    }
}
