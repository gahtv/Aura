package com.hans.aura.ui.nowplaying

import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.LyricCredits
import com.hans.aura.data.LyricsResult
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
import com.hans.aura.ui.PlayerFocusSession
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        app.container.auth.installSession(Session("http://example.test", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    @Test
    fun lyricsWithNoTrackShowsEmptyStateAndKeepsControlsVisibleAfterTimeout() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }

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
        val player = PlayerConnection(app) { app.container.auth.session }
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

    private fun withCoordinatedLyrics(
        lines: List<TimedLyricLine>,
        playing: Boolean = false,
        height: Dp = 300.dp,
        check: (FocusRuntime, (Long) -> Unit) -> Unit
    ) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }
        val item = Fixtures.domainTrack("Starlight Drift")
        ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem").value = item
        ReflectionHelpers.getField<MutableStateFlow<Boolean>>(player, "_isPlaying").value = playing
        val originalSource = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean) = lines
        })
        lateinit var frameClock: MonotonicFrameClock
        val runtime = FocusRuntime(
            uptimeMillis = { compose.mainClock.currentTime },
            awaitHandoffFrame = { frameClock.withFrameNanos {} }
        )
        try {
            compose.setContent {
                frameClock = checkNotNull(rememberCoroutineScope().coroutineContext[MonotonicFrameClock])
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                            Box(Modifier.height(height)) { LyricsPane(app, player) }
                        }
                    }
                }
            }
            compose.runOnIdle { runtime.windowActive(true) }
            compose.waitUntil(10_000) {
                compose.onAllNodes(hasText(lines.first().text)).fetchSemanticsNodes().isNotEmpty()
            }
            @Suppress("UNCHECKED_CAST")
            val clock = player.clock as MutableStateFlow<PlaybackAnchor>
            check(runtime) { position -> compose.runOnIdle { clock.value = PlaybackAnchor(positionMs = position) } }
        } finally {
            compose.runOnIdle { runtime.close() }
            MusicSources.install(originalSource)
            player.teardown()
        }
    }

    private fun moveLyricFocus(runtime: FocusRuntime, direction: Int) {
        compose.runOnIdle {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(runtime.dispatch(KeyEvent(action, direction)) { false })
            }
        }
    }

    @Test
    fun lyricFocusFollowsUntilVerticalBrowseAndResumesWithoutLosingLineFocus() =
        withCoordinatedLyrics(List(60) { TimedLyricLine(it * 1000L, "Line $it") }) { runtime, seek ->
            val first = compose.onNodeWithText("Line 0")
            first.performSemanticsAction(SemanticsActions.RequestFocus)
            first.assertIsFocused()
            seek(25_000)
            val current = compose.onNodeWithText("Line 25")
            current.assertIsDisplayed().assertIsFocused()
            moveLyricFocus(runtime, KeyEvent.KEYCODE_DPAD_UP)
            val next = compose.onNodeWithText("Line 24")
            next.assertIsFocused()
            seek(50_000)
            next.assertIsFocused()
            compose.mainClock.advanceTimeBy(4_500)
            compose.onNodeWithText("Line 50").assertIsDisplayed().assertIsFocused()
        }

    @Test
    fun resumingFollowDuringABreakAnchorsCountdownAndFocusesPrecedingLyric() =
        withCoordinatedLyrics(List(45) {
            val start = it * 1000L + if (it > 20) 20_000L else 0L
            TimedLyricLine(start, "Line $it", endMs = start + 800)
        }) { runtime, seek ->
            seek(8_000)
            val active = compose.onNodeWithText("Line 8").assertIsDisplayed()
            val slot = active.getUnclippedBoundsInRoot().top.value
            active.performSemanticsAction(SemanticsActions.RequestFocus)
            active.assertIsFocused()
            moveLyricFocus(runtime, KeyEvent.KEYCODE_DPAD_UP)
            val browsed = compose.onNodeWithText("Line 7")
            browsed.assertIsFocused()
            seek(30_000)
            browsed.assertIsFocused()
            compose.mainClock.advanceTimeBy(4_500)
            compose.onNodeWithText("Line 20").assertIsDisplayed().assertIsFocused()
            val countdown = compose.onNodeWithTag("lyric_break").assertIsDisplayed()
            assertEquals(slot, countdown.getUnclippedBoundsInRoot().top.value, 1f)
        }

    @Test
    fun resumingFollowNearEndOfPlayingBreakAnchorsNextLyricBeforeHighlight() =
        withCoordinatedLyrics(List(45) {
            val start = it * 1000L + if (it > 20) 20_000L else 0L
            TimedLyricLine(start, "Line $it", endMs = start + 800)
        }, playing = true) { runtime, seek ->
            seek(8_000)
            val active = compose.onNodeWithText("Line 8").assertIsDisplayed()
            val slot = active.getUnclippedBoundsInRoot().top.value
            active.performSemanticsAction(SemanticsActions.RequestFocus)
            moveLyricFocus(runtime, KeyEvent.KEYCODE_DPAD_UP)
            compose.onNodeWithText("Line 7").assertIsFocused()

            seek(40_550)
            compose.mainClock.advanceTimeBy(4_500)
            val next = compose.onNodeWithText("Line 21").assertIsDisplayed()
            assertEquals(slot, next.getUnclippedBoundsInRoot().top.value, 1f)
            compose.onNodeWithText("Line 20").assertIsFocused()

            seek(41_000)
            next.assertIsFocused()
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text heights.
    fun noLineMovesWhenTheFollowedOneLightsUp() =
        withCoordinatedLyrics(List(20) { TimedLyricLine(it * 5000L, "Line $it") }, playing = true) { _, seek ->
            seek(40_000)
            compose.mainClock.advanceTimeBy(2_000)
            // Line 9 is due at 45 s: the list has already scrolled to it, line 8 is still lit.
            seek(44_500)
            compose.mainClock.advanceTimeBy(2_000)
            fun tops() = (7..9).map { rowTop("Line $it") }
            val resting = tops()

            compose.mainClock.autoAdvance = false
            seek(45_000)
            repeat(60) { frame ->
                compose.mainClock.advanceTimeByFrame()
                tops().zip(resting).forEach { (now, before) -> assertEquals("frame $frame", before, now, 0.6f) }
            }
            compose.mainClock.autoAdvance = true
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun breakDotsClosingAboveDoNotMoveTheFollowedLine() =
        withCoordinatedLyrics(List(6) { TimedLyricLine(it * 5000L, "Line $it", endMs = (it + 1) * 5000L) } +
            List(6) { TimedLyricLine(60_000L + it * 5000L, "Late $it") }, playing = true) { _, seek ->
            seek(50_000)
            compose.mainClock.advanceTimeBy(2_000)
            compose.onNodeWithTag("lyric_break").assertIsDisplayed()
            seek(59_500)
            compose.mainClock.advanceTimeBy(2_000)
            val slot = rowTop("Late 0")

            compose.mainClock.autoAdvance = false
            seek(60_000)
            repeat(60) { frame ->
                compose.mainClock.advanceTimeByFrame()
                assertEquals("frame $frame", slot, rowTop("Late 0"), 0.6f)
            }
            compose.mainClock.autoAdvance = true
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun seekingOutOfABreakDoesNotOvershootTheAnchor() =
        withCoordinatedLyrics(List(6) { TimedLyricLine(it * 5000L, "Line $it", endMs = (it + 1) * 5000L) } +
            List(6) { TimedLyricLine(60_000L + it * 5000L, "Late $it") }, playing = true, height = 500.dp) { _, seek ->
            seek(62_000)
            compose.mainClock.advanceTimeBy(2_000)
            val slot = rowTop("Late 0")
            seek(50_000)
            compose.mainClock.advanceTimeBy(2_000)
            compose.onNodeWithTag("lyric_break").assertIsDisplayed()
            assertTrue(rowTop("Late 0") > slot + 10f)

            compose.mainClock.autoAdvance = false
            seek(62_000)
            val tops = List(90) {
                compose.mainClock.advanceTimeByFrame()
                rowTop("Late 0")
            }
            compose.mainClock.autoAdvance = true
            assertTrue("anchor $slot, path $tops", tops.all { it >= slot - 1f })
            assertEquals(slot, tops.last(), 0.6f)
        }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun focusFollowingTheLyricsKeepsTheLineAtTheAnchor() {
        // TVs pull whatever takes focus towards their own pivot.
        shadowOf(ApplicationProvider.getApplicationContext<AuraApp>().packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        withCoordinatedLyrics(List(20) { TimedLyricLine(it * 5000L, "Line $it") }, playing = true, height = 450.dp) { runtime, seek ->
            seek(40_000)
            compose.mainClock.advanceTimeBy(2_000)
            val slot = rowTop("Line 8")
            compose.onNodeWithText("Line 8").performSemanticsAction(SemanticsActions.RequestFocus)
            compose.mainClock.advanceTimeBy(2_000)
            assertEquals(slot, rowTop("Line 8"), 1f)
            seek(44_500)
            compose.mainClock.advanceTimeBy(2_000)
            assertEquals(slot, rowTop("Line 9"), 1f)

            compose.mainClock.autoAdvance = false
            seek(45_000)
            repeat(60) { frame ->
                compose.mainClock.advanceTimeByFrame()
                assertEquals("frame $frame", slot, rowTop("Line 9"), 1f)
            }
            compose.mainClock.autoAdvance = true
            compose.onNodeWithText("Line 9").assertIsFocused()

            moveLyricFocus(runtime, KeyEvent.KEYCODE_DPAD_DOWN)
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithText("Line 10").assertIsFocused()
            assertEquals(slot, rowTop("Line 10"), 1f)
        }
    }

    @Test
    fun lyricsGrowFromTheirAlignedEdge() {
        assertEquals(0f, lyricScaleOrigin(TextAlign.Start, LayoutDirection.Ltr).pivotFractionX, 0f)
        assertEquals(1f, lyricScaleOrigin(TextAlign.Start, LayoutDirection.Rtl).pivotFractionX, 0f)
        assertEquals(1f, lyricScaleOrigin(TextAlign.End, LayoutDirection.Ltr).pivotFractionX, 0f)
        assertEquals(0.5f, lyricScaleOrigin(TextAlign.Center, LayoutDirection.Ltr).pivotFractionX, 0f)
        for (alignment in listOf(TextAlign.Start, TextAlign.Center, TextAlign.End)) {
            assertEquals(0.5f, lyricScaleOrigin(alignment, LayoutDirection.Ltr).pivotFractionY, 0f)
        }
    }

    /** Top of the whole row, which the drawn size of its text does not change. */
    private fun rowTop(text: String): Float =
        compose.onNode(hasText(text)).getUnclippedBoundsInRoot().top.value

    @Test
    fun downOnLastLyricRevealsCreditsAndKeepsFocus() =
        withCoordinatedLyrics(
            List(25) { TimedLyricLine(it * 1000L, "Line $it", credits = LyricCredits(writers = listOf("Test writer"))) }
        ) { runtime, seek ->
            seek(24_000)
            val last = compose.onNodeWithText("Line 24")
            last.assertIsDisplayed()
            last.performSemanticsAction(SemanticsActions.RequestFocus)
            val credits = compose.onNodeWithText("Written by: Test writer")
            credits.assertIsNotDisplayed()
            moveLyricFocus(runtime, KeyEvent.KEYCODE_DPAD_DOWN)
            credits.assertIsDisplayed()
            last.assertIsFocused()
            val list = compose.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
            val fadeEnd = list.top + (list.bottom - list.top) * AuraMotion.lyricEdgeFade
            val top = last.getUnclippedBoundsInRoot().top
            assertTrue("line at $top, fade ends at $fadeEnd", top >= fadeEnd)
        }

    @Test
    fun openingLyricsFocusesTheCurrentOffscreenLine() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }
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
    fun everySyncedLineSeeksToItsTimestampAndBackRestoresLyrics() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }
        val item = Fixtures.domainTrack("Synced track")
        val lines = List(22) { TimedLyricLine(2_000L + it * 4_000L, "Lyric ${it + 1}") }
        val source = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by source {
            override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean) = lines
        })
        try {
            PlayerFocusSession(app, player, listOf(item)).use { session ->
                compose.setContent {
                    AuraTheme { NowPlayingScreen(app, player, onBack = {}, onOpenQueue = {}) }
                }
                val lyrics = compose.onNodeWithText("Lyrics")
                lyrics.performSemanticsAction(SemanticsActions.RequestFocus)
                for ((index, line) in lines.withIndex()) {
                    lyrics.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
                    if (index > 0) {
                        compose.onNodeWithText("Lyric $index").assertIsFocused()
                            .performKeyInput { pressKey(Key.DirectionDown) }
                    }
                    compose.onNodeWithText("Lyric ${index + 1}").assertIsFocused()
                        .performKeyInput { pressKey(Key.DirectionCenter) }
                    compose.runOnIdle { assertEquals(line.startMs, session.engine.currentPosition) }
                    compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
                    lyrics.assertIsFocused()
                }
            }
        } finally {
            MusicSources.install(source)
            player.teardown()
        }
    }

    @Test
    fun loadingLyricsKeepsTrackAndBackNavigable() = checkLyricsExit(loading = true)

    @Test
    fun instrumentalLyricsKeepsTrackAndBackNavigable() = checkLyricsExit(instrumental = true)

    @Test
    fun missingLyricsKeepsTrackAndBackNavigable() = checkLyricsExit()

    private fun checkLyricsExit(loading: Boolean = false, instrumental: Boolean = false) {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }
        val item = Fixtures.domainTrack("Without lyrics")
        val source = requireNotNull(MusicSources.current)
        MusicSources.install(object : MusicSource by source {
            override val supportsProviderLyrics = true
            override suspend fun lyricsTimed(itemId: String, isSpatial: Boolean): List<TimedLyricLine>? {
                if (loading) awaitCancellation()
                return null
            }
        })
        ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem").value = item
        Prefs.lyricsWebFallback = instrumental
        if (instrumental) runBlocking {
            app.container.session.lrclib.cachedLookup(item) { LyricsResult.Instrumental }
        }
        try {
            compose.setContent {
                AuraTheme { NowPlayingScreen(app, player, onBack = {}, onOpenQueue = {}) }
            }
            val lyrics = compose.onNodeWithText("Lyrics")
            lyrics.performSemanticsAction(SemanticsActions.RequestFocus)
            val track = compose.onNodeWithText("Track")
            val back = compose.onNodeWithText("Back")
            fun open() {
                lyrics.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
                when {
                    loading -> compose.onNodeWithContentDescription("Loading lyrics").assertIsDisplayed()
                    instrumental -> {
                        compose.waitUntilAtLeastOneExists(hasText("Instrumental"), 5_000)
                        compose.onNodeWithText("Instrumental").assertIsDisplayed()
                    }
                    else -> {
                        compose.waitUntilAtLeastOneExists(hasText("No synced lyrics for this track"), 5_000)
                        compose.onNodeWithText("No synced lyrics for this track").assertIsDisplayed()
                    }
                }
            }
            fun exitFromHeader() {
                for (label in listOf("Track", "Find lyrics", "Add to playlist", "Queue")) {
                    compose.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
                }
            }
            open()
            track.assertIsFocused()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            open()
            track.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            open()
            exitFromHeader()
            back.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText("Queue").assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            back.assertIsFocused()
            compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
            open()
            exitFromHeader()
            back.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            lyrics.assertIsFocused()
        } finally {
            Prefs.lyricsWebFallback = false
            app.container.session.lrclib.clear()
            MusicSources.install(source)
            player.teardown()
        }
    }

    @Test
    fun backAfterSavingProviderLyricsRestoresFindLyricsFocus() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val player = PlayerConnection(app) { app.container.auth.session }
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
        val player = PlayerConnection(app) { app.container.auth.session }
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
