package com.hans.aura.ui.nowplaying

import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.data.VisualizerStyle
import com.hans.aura.model.ArtistRef
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.playback.TrackWaveform
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
class WavySeekBarWaveformTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val app get() = ApplicationProvider.getApplicationContext<AuraApp>()

    @Before
    fun resetPrefs() {
        Prefs.init(app)
        Prefs.visualizerStyle = VisualizerStyle.OFF
        Prefs.ambientNowPlaying = false
    }

    @Test
    fun waveformGeometryFitsStrictlyInsideReservedHeightAcrossDensities() {
        for (density in listOf(1f, 1.25f, 216f / 160f, 1.5f, 1.75f, 2f, 2.125f, 2.625f, 3f)) {
            val canvasHeight = AuraSizes.waveformSeekBarHeight.value * density
            val geometry = waveformGeometry(
                canvasHeight = canvasHeight,
                desiredBaseline = AuraSizes.waveformBaseline.value * density,
                desiredAbove = AuraSizes.waveformAbove.value * density,
                desiredBelow = AuraSizes.waveformBelow.value * density,
                cursorStroke = AuraSizes.seekStroke.value * density
            )
            assertTrue("minBarTop >= 0 at ${density}x", geometry.minBarTop >= 0f)
            assertTrue("maxBarBottom <= height at ${density}x", geometry.maxBarBottom <= canvasHeight + 1e-4f)
            assertTrue("paintedCursorTop >= 0 at ${density}x", geometry.paintedCursorTop >= -1e-4f)
            assertTrue(
                "paintedCursorBottom <= height at ${density}x",
                geometry.paintedCursorBottom <= canvasHeight + 1e-4f
            )
            assertEquals(AuraSizes.waveformAbove.value * density, geometry.above, 1e-3f)
            assertEquals(AuraSizes.waveformBelow.value * density, geometry.below, 1e-3f)
        }
    }

    @Test
    fun waveformGeometryClampsToPlainSeekBarHeightWithoutOverflow() {
        // Reproduces the bug condition: if a waveform is drawn in a 24dp canvas,
        // bars and the focus cursor must still stay strictly within [0, height].
        val plainHeight = AuraSizes.wavySeekBarHeight.value * 2f
        val geometry = waveformGeometry(
            canvasHeight = plainHeight,
            desiredBaseline = AuraSizes.waveformBaseline.value * 2f,
            desiredAbove = AuraSizes.waveformAbove.value * 2f,
            desiredBelow = AuraSizes.waveformBelow.value * 2f,
            cursorStroke = AuraSizes.seekStroke.value * 2f
        )
        assertTrue(geometry.minBarTop >= 0f)
        assertTrue(geometry.maxBarBottom <= plainHeight + 1e-4f)
        assertTrue(geometry.paintedCursorTop >= -1e-4f)
        assertTrue(geometry.paintedCursorBottom <= plainHeight + 1e-4f)
    }

    @Test
    fun waveformModeReservesHeightUpFrontWhilePlainModeKeepsExistingHeight() {
        var waveformMode by mutableStateOf(false)
        var waveform by mutableStateOf<TrackWaveform?>(null)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            AuraTheme {
                WavySeekBar(
                    progress = { 0.4f },
                    isPlaying = false,
                    waveform = waveform,
                    waveformMode = waveformMode
                )
            }
        }
        val bar = compose.onNodeWithContentDescription("Playback position")
        val plainBounds = bar.fetchSemanticsNode().boundsInRoot
        assertEquals(AuraSizes.wavySeekBarHeight.value * density, plainBounds.height, 1f)

        compose.runOnIdle { waveformMode = true }
        compose.waitForIdle()
        val reservedBounds = bar.fetchSemanticsNode().boundsInRoot
        assertEquals(AuraSizes.waveformSeekBarHeight.value * density, reservedBounds.height, 1f)

        compose.runOnIdle { waveform = TrackWaveform(ByteArray(TrackWaveform.SIZE) { 127 }) }
        compose.waitForIdle()
        val loadedBounds = bar.fetchSemanticsNode().boundsInRoot
        assertEquals(reservedBounds, loadedBounds)
    }

    @Test
    fun transportBarDoesNotOverlapTimestampsOrJumpWhenWaveformArrives() {
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { app.container.auth.session }
        var waveform by mutableStateOf<TrackWaveform?>(null)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            AuraTheme {
                LiveTransportBar(
                    player = player,
                    isPlaying = false,
                    focusModifier = { Modifier },
                    waveform = waveform,
                    waveformMode = true
                )
            }
        }
        val seekBefore = compose.onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot
        val elapsedBefore = compose.onNodeWithText("0:00").fetchSemanticsNode().boundsInRoot
        val remainingBefore = compose.onNodeWithText("-0:00").fetchSemanticsNode().boundsInRoot
        val playBefore = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot

        assertEquals(AuraSizes.waveformSeekBarHeight.value * density, seekBefore.height, 1f)
        assertTrue(
            "seek bar bottom (${seekBefore.bottom}) must stay above elapsed timestamp (${elapsedBefore.top})",
            seekBefore.bottom + AuraSpacing.xs.value * density <= elapsedBefore.top + 1f
        )
        assertTrue(
            "seek bar bottom (${seekBefore.bottom}) must stay above remaining timestamp (${remainingBefore.top})",
            seekBefore.bottom + AuraSpacing.xs.value * density <= remainingBefore.top + 1f
        )
        assertTrue(
            "timestamps (${elapsedBefore.bottom}) must stay above play button (${playBefore.top})",
            elapsedBefore.bottom < playBefore.top
        )

        compose.runOnIdle { waveform = TrackWaveform(ByteArray(TrackWaveform.SIZE) { 127 }) }
        compose.waitForIdle()

        assertEquals(seekBefore, compose.onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot)
        assertEquals(elapsedBefore, compose.onNodeWithText("0:00").fetchSemanticsNode().boundsInRoot)
        assertEquals(remainingBefore, compose.onNodeWithText("-0:00").fetchSemanticsNode().boundsInRoot)
        assertEquals(playBefore, compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun nowPlayingInWaveformModeFitsInside1080pTvViewport() {
        Prefs.visualizerStyle = VisualizerStyle.WAVEFORM
        app.container.auth.installSession(Session("http://example.test", "user", "test", "token", "device"))
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app) { app.container.auth.session }
        val track = Fixtures.domainTrack("Waveform Track").copy(
            album = "Waveform Album",
            albumId = "album-1",
            artistNames = "Waveform Artist",
            albumArtists = listOf(ArtistRef("artist-1", "Waveform Artist"))
        )
        ReflectionHelpers.getField<MutableStateFlow<Track?>>(player, "_currentItem").value = track
        ReflectionHelpers.getField<MutableStateFlow<List<Track>>>(player, "_queue").value = listOf(track)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            AuraTheme {
                NowPlayingScreen(app, player, onBack = {}, onOpenQueue = {})
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        val viewportBottom = 540f * density
        val seekBounds = compose.onNodeWithContentDescription("Playback position").fetchSemanticsNode().boundsInRoot
        val elapsedBounds = compose.onNodeWithText("0:00").fetchSemanticsNode().boundsInRoot
        val playBounds = compose.onNodeWithContentDescription("Play").fetchSemanticsNode().boundsInRoot
        val shuffleBounds = compose.onNodeWithContentDescription("Shuffle").fetchSemanticsNode().boundsInRoot
        val radioBounds = compose.onNodeWithText("Radio").fetchSemanticsNode().boundsInRoot

        assertEquals(AuraSizes.waveformSeekBarHeight.value * density, seekBounds.height, 1f)
        assertTrue(
            "seek=$seekBounds elapsed=$elapsedBounds play=$playBounds shuffle=$shuffleBounds radio=$radioBounds viewport=$viewportBottom",
            seekBounds.bottom < elapsedBounds.top &&
                elapsedBounds.bottom < playBounds.top &&
                playBounds.bottom < shuffleBounds.top
        )
        assertTrue(
            "Shuffle button (${shuffleBounds.height}) must not be clipped",
            shuffleBounds.height >= AuraSizes.transportButtonPlate.value * density - 1f
        )
        assertTrue(
            "Shuffle row bottom (${shuffleBounds.bottom}) must fit inside 1080p viewport ($viewportBottom)",
            shuffleBounds.bottom <= viewportBottom + 1f
        )
        assertTrue(
            "Radio button (${radioBounds.height}) must not be clipped",
            radioBounds.height > 0f
        )
        assertTrue(
            "Radio button bottom (${radioBounds.bottom}) must fit inside 1080p viewport ($viewportBottom)",
            radioBounds.bottom <= viewportBottom + 1f
        )
    }
}
