package com.hans.aura.ui.nowplaying

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.PlayerFocusSession
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class TransportBarFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun downFromPauseFocusesShuffleBeforeOpeningQueue() {
        var opens = 0
        showTransport { ++opens }

        press("Pause", Key.DirectionDown)
        compose.runOnIdle { assertEquals(0, opens) }
        press("Shuffle", Key.DirectionDown)

        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun downFromRepeatOpensQueue() {
        var opens = 0
        showTransport { ++opens }

        press("Pause", Key.DirectionDown)
        press("Shuffle", Key.DirectionRight)
        compose.runOnIdle { assertEquals(0, opens) }
        press("Repeat off", Key.DirectionDown)

        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun backFromQueueRestoresShuffleFocus() {
        showNowPlaying()
        press("Play", Key.DirectionDown)
        press("Shuffle", Key.DirectionDown)

        dismissQueueAndAssertFocus("Shuffle")
    }

    @Test
    fun backFromQueueRestoresRepeatFocus() {
        showNowPlaying()
        press("Play", Key.DirectionDown)
        press("Shuffle", Key.DirectionRight)
        press("Repeat off", Key.DirectionDown)

        dismissQueueAndAssertFocus("Repeat off")
    }

    @Test
    fun pausedPlayerDoesNotFallThroughHeaderOrTransportEdges() {
        showNowPlaying(withTrack = true)
        val queue = compose.onNodeWithText("Queue")
        queue.performSemanticsAction(SemanticsActions.RequestFocus)
        queue.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithText("Add to playlist").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionLeft) }
        queue.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        press("Playback position", Key.DirectionDown)
        press("Play", Key.DirectionLeft)
        press("Back 10 seconds", Key.DirectionLeft)
        press("Previous", Key.DirectionLeft)
        compose.onNodeWithContentDescription("Previous").assertIsFocused()
    }

    private fun showNowPlaying(withTrack: Boolean = false) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        app.container.auth.installSession(Session("http://example.test", "user", "test", "token", "device"))
        val player = newPlayer(app)
        if (withTrack) {
            ReflectionHelpers.getField<MutableStateFlow<com.hans.aura.model.Track?>>(player, "_currentItem").value =
                Fixtures.domainTrack("Current track")
        }
        ReflectionHelpers.getField<MutableStateFlow<List<com.hans.aura.model.Track>>>(player, "_queue").value =
            listOf(Fixtures.domainTrack("Current track"), Fixtures.domainTrack("Queued track"))
        ReflectionHelpers.getField<MutableStateFlow<List<IndexedValue<com.hans.aura.model.Track>>>>(player, "_upcoming").value =
            listOf(IndexedValue(1, Fixtures.domainTrack("Queued track")))
        compose.setContent {
            AuraTheme {
                NowPlayingScreen(app = app, player = player, onBack = {}, onOpenQueue = {})
            }
        }
        compose.mainClock.advanceTimeBy(500)
    }

    @Test
    fun centerKeyOnTransportAndTogglesDrivesPlaybackAndCallbacks() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = newPlayer(app)
        val tracks = List(3) { Fixtures.domainTrack("Transport track $it") }
        val actions = mutableListOf<String>()
        PlayerFocusSession(app, player, tracks).use { session ->
            compose.runOnIdle { session.engine.seekTo(1, 0) }
            compose.setContent {
                AuraTheme {
                    PlayerFocusWindow(ScopeKind.Destination) { dispatch ->
                        val focus = playerFocus("player")
                        val graph = NowPlayingFocus(focus, true, false, false, false, false, false, null, null)
                        Box(dispatch) {
                            LiveTransportBar(
                                player = player,
                                isPlaying = false,
                                focusModifier = { key -> focus.leaf(key) { graph.edge(key, it) } },
                                onToggleFavorite = { actions += "favorite" },
                                onRadio = { actions += "radio" },
                                onToggleDimMode = { actions += "dim" }
                            )
                        }
                    }
                }
            }
            fun activate(label: String) {
                val target = if (label == "Radio") compose.onNodeWithText(label)
                    else compose.onNodeWithContentDescription(label)
                target.performSemanticsAction(SemanticsActions.RequestFocus)
                    .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            }
            activate("Previous")
            compose.runOnIdle { assertEquals(0, session.engine.currentMediaItemIndex) }
            activate("Next")
            compose.runOnIdle {
                assertEquals(1, session.engine.currentMediaItemIndex)
                session.setPosition(20_000)
                assertEquals(20_000, player.currentPositionMs())
                assertEquals(90_000, player.durationMs.value)
            }
            activate("Back 10 seconds")
            compose.runOnIdle { assertEquals(10_000L, session.engine.currentPosition) }
            compose.runOnIdle { session.setPosition(10_000) }
            activate("Forward 10 seconds")
            compose.runOnIdle { assertEquals(20_000L, session.engine.currentPosition) }
            activate("Play")
            compose.runOnIdle { assertEquals(true, session.engine.playWhenReady) }
            activate("Shuffle")
            compose.runOnIdle { assertEquals(true, session.engine.shuffleModeEnabled) }
            activate("Repeat off")
            compose.runOnIdle { assertEquals(Player.REPEAT_MODE_ALL, session.engine.repeatMode) }
            for (label in listOf("Add to favorites", "Radio", "Dim mode")) activate(label)
            assertEquals(listOf("favorite", "radio", "dim"), actions)
        }
    }

    private fun dismissQueueAndAssertFocus(label: String) {
        compose.onNodeWithText("Up next").assertExists()
        val queuedTrack = compose.onNodeWithText("Queued track")
        queuedTrack.performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("Up next").assertDoesNotExist()
        val origin = compose.onNodeWithContentDescription(label)
        compose.waitUntil(5_000) {
            origin.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths for the Radio label.
    fun volumeButtonKeepsItsFullWidth() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = newPlayer(app)
        compose.setContent {
            AuraTheme {
                // The column beside the artwork on a 960dp wide TV.
                Box(Modifier.width(960.dp - AuraSpacing.npHorizontal * 2 - AuraSizes.artworkLarge - AuraSpacing.xxl)) {
                    LiveTransportBar(
                        player = player,
                        isPlaying = false,
                        focusModifier = { Modifier },
                        onToggleFavorite = {},
                        onRadio = {},
                        onToggleDimMode = {},
                        showVolumeButton = true,
                        onOpenVolume = {}
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Shuffle").assertWidthIsEqualTo(AuraSizes.transportButtonPlate)
        compose.onNodeWithContentDescription("Volume").assertWidthIsEqualTo(AuraSizes.transportButtonPlate)
    }

    private fun showTransport(onOpen: () -> Unit) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = newPlayer(app)
        // The playing seek bar continuously requests frames.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AuraTheme {
                PlayerFocusWindow(ScopeKind.Destination) { dispatch ->
                    val focus = playerFocus("player")
                    val graph = NowPlayingFocus(focus, true, false, false, false, false, true, null, null)
                    Box(dispatch) {
                        LiveTransportBar(
                            player = player,
                            isPlaying = true,
                            focusModifier = { key -> focus.leaf(key, action = { onOpen() }) { graph.edge(key, it) } },
                            onToggleFavorite = {},
                            onRadio = {},
                            onToggleDimMode = {}
                        )
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Pause").performSemanticsAction(SemanticsActions.RequestFocus)
    }

    private fun newPlayer(app: AuraApp): PlayerConnection {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        return PlayerConnection(app) { app.container.auth.session }
    }

    private fun press(focusedLabel: String, key: Key) {
        compose.onNodeWithContentDescription(focusedLabel)
            .assertIsFocused()
            .performKeyInput { pressKey(key) }
    }
}
