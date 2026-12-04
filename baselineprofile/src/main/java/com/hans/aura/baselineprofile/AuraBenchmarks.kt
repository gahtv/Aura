package com.hans.aura.baselineprofile

import android.os.SystemClock
import android.util.Log
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Rule
import org.junit.Test

/**
 * Runtime Macrobenchmarks over the same journeys the baseline profile
 * collects. Section names match `com.hans.aura.util.PerfTrace`.
 */
@OptIn(ExperimentalMetricApi::class)
class AuraBenchmarks {

    @get:Rule
    val rule = MacrobenchmarkRule()

    // ---- Startup -----------------------------------------------------------

    @Test
    fun startupNoCompilation() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.None(),
        startupMode = StartupMode.COLD,
        iterations = 10,
        measureBlock = {
            pressHome()
            startActivityAndWait()
            device.await(By.pkg(PACKAGE).desc("Home"), "Home")
        }
    )

    @Test
    fun startupBaselineProfile() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        startupMode = StartupMode.COLD,
        iterations = 10,
        measureBlock = {
            pressHome()
            startActivityAndWait()
            device.await(By.pkg(PACKAGE).desc("Home"), "Home")
        }
    )

    // ---- Scroll jank --------------------------------------------------------

    @Test
    fun homeScrollJank() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = {
            launchHome()
            focusContent()
        },
        measureBlock = { dpadScroll() }
    )

    @Test
    fun albumsScrollJank() = rule.measureRepeated(
        packageName = PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(),
        iterations = 5,
        setupBlock = {
            launchHome()
            // The rail item exposes its label ("Library" = Screen.Albums) as
            // contentDescription even while collapsed.
            device.await(By.desc("Library"), "Library rail item").click()
            device.await(By.pkg(PACKAGE).text("Albums"), "Library screen Albums tab")
            device.waitForIdle()
            SystemClock.sleep(1_000)
            focusContent()
        },
        measureBlock = { dpadScroll() }
    )

    // ---- Screen load --------------------------------------------------------

    @Test
    fun openAlbum() = openScreen("Aura.screenLoad:album", "benchAlbum", null)

    @Test
    fun openArtist() = openScreen("Aura.screenLoad:artist", "benchArtist", "Artist")

    @Test
    fun openPlaylist() = openScreen("Aura.screenLoad:playlist", "benchPlaylist", "Playlist")

    // ---- Playback -----------------------------------------------------------

    @Test
    fun playbackStart() {
        val album = arg(
            "benchAlbum",
            "Pass benchAlbum with the title of a playable album visible on Home"
        )
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = listOf(
                TraceSectionMetric("Aura.playStart", TraceSectionMetric.Mode.First)
            ),
            compilationMode = CompilationMode.Partial(),
            iterations = 5,
            setupBlock = {
                // Each iteration must be a real start: kill the app so no
                // playback (or "already playing" shortcut) survives.
                device.executeShellCommand("am force-stop $PACKAGE")
                launchHome()
                revealCard(album, "benchAlbum", null)
                openCard(album, "benchAlbum", null)
                // The semantics tree does not propagate D-pad focus as the
                // a11y `focused` flag, so a focused-node match never works —
                // wait for the Play pill itself instead.
                device.await(By.pkg(PACKAGE).text("Play"), "album Play button")
            },
            measureBlock = {
                device.await(By.pkg(PACKAGE).text("Play"), "album Play button").click()
                device.await(By.desc("Pause"), "Now Playing with active playback")
            }
        )
    }

    // ---- Helpers ------------------------------------------------------------

    private fun arg(key: String, message: String): String =
        checkNotNull(InstrumentationRegistry.getArguments().getString(key)) { message }

    private fun openScreen(section: String, argKey: String, kindText: String?) {
        val name = arg(argKey, "Pass $argKey with the title of an item visible on Home")
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = listOf(
                TraceSectionMetric(section, TraceSectionMetric.Mode.First),
                FrameTimingMetric()
            ),
            compilationMode = CompilationMode.Partial(),
            iterations = 5,
            setupBlock = {
                // Kill any leftover queue first: a playing queue auto-pushes
                // Now Playing when a track advances (AppRoot auto-show
                // effect), racing the card click below.
                device.executeShellCommand("am force-stop $PACKAGE")
                launchHome()
                revealCard(name, argKey, kindText)
            },
            measureBlock = {
                openCard(name, argKey, kindText)
                // Detail screens show a Back button in the header — but so
                // does Now Playing, and a TRACK card whose artist/album
                // subtitle matches `name` lands there instead (playback
                // auto-opens it). Fail loudly in that case.
                device.await(By.pkg(PACKAGE).text("Back"), "detail screen for '$name'")
                check(device.findObject(By.pkg(PACKAGE).desc("Playback position")) == null) {
                    "Click for '$name' opened Now Playing, not the detail screen"
                }
                // Back appears with the header, long before content loads; the
                // screenLoad section only closes once content (or an error)
                // lands, so wait for it — a popped screen never emits it.
                device.await(contentReady(argKey), "loaded content on '$name'")
                device.waitForIdle()
                device.pressBack()
                // The rail (desc "Home") exists on detail screens too, so a
                // missed BACK would go undetected: require the detail Back
                // button to disappear, retrying twice if it doesn't.
                var extraBacks = 0
                var left = device.wait(Until.gone(By.pkg(PACKAGE).text("Back")), TIMEOUT_MS)
                while (!left && extraBacks < 2) {
                    device.pressBack()
                    extraBacks++
                    left = device.wait(Until.gone(By.pkg(PACKAGE).text("Back")), TIMEOUT_MS)
                }
                Log.i("AuraBench", "extra back presses=$extraBacks")
                check(left) { "BACK did not leave the detail screen for '$name'" }
                device.await(By.pkg(PACKAGE).desc("Home"), "Home after back")
            }
        )
    }

    /**
     * A card's name sits on a non-clickable descendant (artwork
     * content-description, or the name Text when there is no artwork), and
     * lazy rows keep items composed beyond the screen edge — so match the
     * CLICKABLE ancestor and require it to intersect the display, otherwise
     * click() either taps a decorative node (e.g. the hero title Text) or
     * taps off-screen and nothing navigates.
     */
    private fun MacrobenchmarkScope.findCard(name: String, kindText: String?): UiObject2? {
        // BySelector mutates in place — each branch needs a fresh selector.
        // The text fallback must also require the card kind label ("Artist"/
        // "Playlist" subtitle from subtitleOf) because TRACK cards show the
        // artist name as a subtitle too — and clicking one starts playback,
        // which auto-pushes Now Playing instead of the detail screen.
        val textSel = By.pkg(PACKAGE).clickable(true).hasDescendant(By.text(name))
        return sequenceOf(
            By.pkg(PACKAGE).clickable(true).hasDescendant(By.desc(name)),
            By.pkg(PACKAGE).clickable(true).desc(name),
            if (kindText != null) textSel.hasDescendant(By.text(kindText)) else textSel,
            By.pkg(PACKAGE).clickable(true).text(name),
        ).flatMap { device.findObjects(it).asSequence() }.firstOrNull { onScreen(it) }
    }

    private fun MacrobenchmarkScope.onScreen(obj: UiObject2): Boolean =
        obj.visibleBounds.intersect(0, 0, device.displayWidth, device.displayHeight)

    /** Focus starts on the side rail; move it into the screen content. */
    private fun MacrobenchmarkScope.focusContent() {
        device.pressDPadRight()
        settle()
    }

    /**
     * Lower Home shelves and cards past a shelf's right edge are lazily
     * composed: sweep each row right, then descend. Runs in setup, outside
     * the measurement. A card LEFT of a row's remembered focus position is
     * still missed — shelves here are short enough that it doesn't arise.
     */
    private fun MacrobenchmarkScope.revealCard(name: String, arg: String, kindText: String?) {
        // Home can restore scrolled deep, where top shelf titles aren't
        // composed — the rail is the only stable "signed-in UI is up" marker.
        device.await(By.pkg(PACKAGE).desc("Home"), "Home shelves")
        settle()
        focusContent()
        repeat(MAX_SHELF_STEPS) {
            repeat(MAX_ROW_STEPS + 1) {
                if (findCard(name, kindText) != null) return
                device.pressDPadRight()
                settle()
            }
            device.pressDPadDown()
            settle()
        }
        checkNotNull(findCard(name, kindText)) { "Could not find $arg card '$name' on Home" }
    }

    private fun MacrobenchmarkScope.openCard(name: String, arg: String, kindText: String?) {
        checkNotNull(findCard(name, kindText)) { "Could not find $arg card '$name' on Home" }.click()
    }

    /**
     * What proves a detail screen actually loaded. Albums/playlists render
     * track rows with "m:ss" durations; the artist screen's "Popular" tab
     * pill only exists once top tracks arrive.
     */
    private fun contentReady(argKey: String) = when (argKey) {
        "benchArtist" -> By.pkg(PACKAGE).text("Popular")
        else -> By.pkg(PACKAGE).text(Pattern.compile("\\d{1,2}:\\d{2}"))
    }

    private fun MacrobenchmarkScope.dpadScroll() {
        repeat(10) { device.pressDPadDown(); settle() }
        repeat(10) { device.pressDPadRight(); settle() }
        repeat(10) { device.pressDPadUp(); settle() }
    }

    private fun MacrobenchmarkScope.settle() {
        device.waitForIdle()
        SystemClock.sleep(100)
    }

    private companion object {
        const val MAX_SHELF_STEPS = 10
        const val MAX_ROW_STEPS = 12
    }
}
