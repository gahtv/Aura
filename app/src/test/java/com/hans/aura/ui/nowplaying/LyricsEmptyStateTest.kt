package com.hans.aura.ui.nowplaying

import android.content.ComponentName
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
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
import com.hans.aura.data.Fixtures
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.ProviderLyricMatch
import com.hans.aura.data.ProviderLyricsResult
import com.hans.aura.data.Session
import com.hans.aura.data.TimedLyricLine
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.player.controller.PlaybackAnchor
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class LyricsEmptyStateTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        Prefs.init(app)
        Prefs.lyricsWebFallback = false
        app.jellyfin.auth.installSession(Session("http://example.test", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    @Test
    fun lyricsWithNoTrackShowsEmptyStateAndKeepsControlsVisibleAfterTimeout() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }

        try {
            compose.mainClock.autoAdvance = false
            compose.setContent {
                AuraTheme {
                    NowPlayingScreen(app = app, player = player, onBack = {}, onOpenQueue = {})
                }
            }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()

            compose.onNodeWithText("Lyrics").performSemanticsAction(SemanticsActions.RequestFocus)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Lyrics").performKeyInput { pressKey(Key.DirectionCenter) }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()

            // No loading spinner; clear empty state instead.
            compose.onNodeWithContentDescription("Loading lyrics").assertDoesNotExist()
            compose.onNodeWithText("Nothing playing").assertIsDisplayed()

            // Past the 6s lyrics auto-hide timeout, top controls must stay visible and exitable.
            compose.mainClock.advanceTimeBy(7_000, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithContentDescription("Loading lyrics").assertDoesNotExist()
            compose.onNodeWithText("Nothing playing").assertIsDisplayed()
            compose.onNodeWithText("Back").assertIsDisplayed()
            compose.onNodeWithText("Track").assertIsDisplayed().assertIsFocused()

            // Pressing Center on Track exits back to the track view.
            compose.onNodeWithText("Track").performKeyInput { pressKey(Key.DirectionCenter) }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Lyrics").assertIsDisplayed()
        } finally {
            player.teardown()
        }
    }

    @Test
    fun dpadBrowsesLyricsWithoutNudgingTiming() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val item = Fixtures.domainTrack("Starlight Drift")
        ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem").value = item
        val originalSource = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean) =
                listOf(TimedLyricLine(1000, "First lyric"), TimedLyricLine(2000, "Second lyric"))
        })
        val runtime = FocusRuntime()
        val offset = Prefs.lyricsOffsetMs(item.id)
        Prefs.setLyricsOffsetMs(item.id, 0L)

        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            LyricsPane(app, player)
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            val timing = compose.onNodeWithText("Timing −0.5 s")
            timing.performSemanticsAction(SemanticsActions.RequestFocus)
            timing.assertIsFocused()

            fun move(key: Int) {
                compose.runOnIdle {
                    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                        assertTrue(runtime.dispatch(KeyEvent(action, key)) { false })
                    }
                }
            }

            val first = compose.onNodeWithText("First lyric")
            val second = compose.onNodeWithText("Second lyric")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            first.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            second.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            second.assertIsFocused()
            assertEquals(0L, Prefs.lyricsOffsetMs(item.id))
            move(KeyEvent.KEYCODE_DPAD_UP)
            first.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            timing.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            assertEquals(-500L, Prefs.lyricsOffsetMs(item.id))
        } finally {
            compose.runOnIdle { runtime.close() }
            Prefs.setLyricsOffsetMs(item.id, offset)
            MusicSources.install(originalSource)
            player.teardown()
        }
    }

    @Test
    fun openingLyricsFocusesTheCurrentOffscreenLine() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val item = Fixtures.domainTrack("Starlight Drift")
        ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem").value = item
        @Suppress("UNCHECKED_CAST")
        (player.clock as MutableStateFlow<PlaybackAnchor>).value = PlaybackAnchor(positionMs = 35_500L)
        val originalSource = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean) =
                List(50) { TimedLyricLine(it * 1000L, "Lyric $it") }
        })

        try {
            compose.setContent {
                AuraTheme {
                    NowPlayingScreen(app = app, player = player, onBack = {}, onOpenQueue = {})
                }
            }
            val lyrics = compose.onNodeWithText("Lyrics")
            lyrics.performSemanticsAction(SemanticsActions.RequestFocus)
            lyrics.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("Lyric 35").assertIsFocused()
        } finally {
            MusicSources.install(originalSource)
            player.teardown()
        }
    }

    @Test
    fun backAfterSavingProviderLyricsRestoresFindLyricsFocus() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val currentFlow = ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem")
        currentFlow.value = Fixtures.domainTrack("Starlight Drift")
        val originalSource = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by originalSource {
            override val supportsProviderLyrics = true
            override suspend fun searchProviderLyrics(itemId: String, searchWeb: Boolean) =
                ProviderLyricsResult.Success(listOf(ProviderLyricMatch("1", "Match", true, listOf("Lyric"))))
            override suspend fun saveProviderLyrics(itemId: String, matchId: String) =
                ProviderLyricsResult.Success(Unit)
        })

        try {
            compose.setContent {
                AuraTheme {
                    NowPlayingScreen(app = app, player = player, onBack = {}, onOpenQueue = {})
                }
            }
            val findLyrics = compose.onNodeWithText("Find lyrics")
            findLyrics.performSemanticsAction(SemanticsActions.RequestFocus)
            findLyrics.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("Match · Synced").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Save to server").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText("Track").assertIsDisplayed()

            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

            findLyrics.assertIsFocused()
            val lyrics = compose.onNodeWithText("Lyrics")
            lyrics.performSemanticsAction(SemanticsActions.RequestFocus)
            lyrics.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            compose.onNodeWithText("Track").assertIsDisplayed()

            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

            lyrics.assertIsFocused()
        } finally {
            MusicSources.install(originalSource)
            player.teardown()
        }
    }

    @Test
    fun loadingAndClearingTrackInLyricsKeepExitControlsAvailable() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val currentFlow = ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem")
        currentFlow.value = Fixtures.domainTrack("Starlight Drift")

        try {
            compose.mainClock.autoAdvance = false
            compose.setContent {
                AuraTheme {
                    NowPlayingScreen(app = app, player = player, onBack = {}, onOpenQueue = {})
                }
            }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()

            compose.onNodeWithText("Lyrics").performSemanticsAction(SemanticsActions.RequestFocus)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Lyrics").performKeyInput { pressKey(Key.DirectionCenter) }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()

            // The lyrics header is a navigation target even after an idle cycle.
            compose.mainClock.advanceTimeBy(7_000, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Track").assertIsDisplayed()

            // When playback clears, controls remain and no spinner should remain.
            compose.runOnIdle { currentFlow.value = null }
            compose.mainClock.advanceTimeBy(500, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithContentDescription("Loading lyrics").assertDoesNotExist()
            compose.onNodeWithText("Nothing playing").assertIsDisplayed()
            compose.onNodeWithText("Track").assertIsDisplayed()

            // Controls stay visible past another 6s cycle.
            compose.mainClock.advanceTimeBy(7_000, ignoreFrameDuration = true)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText("Track").assertIsDisplayed()
            compose.onNodeWithText("Back").assertIsDisplayed()
        } finally {
            player.teardown()
        }
    }
}
