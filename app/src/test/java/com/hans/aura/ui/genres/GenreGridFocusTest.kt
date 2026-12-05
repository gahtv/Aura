package com.hans.aura.ui.genres

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.hans.aura.model.Genre
import com.hans.aura.ui.common.FocusKeeper
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class GenreGridFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private val genres = List(30) { Genre(id = "g$it", name = "Genre $it") }

    private fun tileTop(name: String) =
        compose.onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun horizontalFocusKeepsGridStationaryWhileTileScales() {
        shadowOf(compose.activity.packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        compose.mainClock.autoAdvance = false
        val focusKeeper = FocusKeeper()
        compose.setContent {
            AuraTheme {
                GenreGrid(
                    genres = genres,
                    serverUrl = "",
                    focusKeeper = focusKeeper,
                    onFocused = {},
                    onOpenGenre = {}
                )
            }
        }

        compose.runOnIdle { focusKeeper.requesterFor("g12").requestFocus() }
        compose.mainClock.advanceTimeBy(600)
        // Genre 9 sits beside the focused row's neighbour and is never focused.
        val initialTop = tileTop("Genre 9")
        assertTrue("Expected the grid to have scrolled", initialTop < tileTop("Genre 12"))

        compose.onNodeWithText("Genre 12").assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionRight) }
        val tops = List(24) {
            compose.mainClock.advanceTimeByFrame()
            tileTop("Genre 9")
        }
        compose.onNodeWithText("Genre 13").assertIsFocused()
        assertEquals(listOf(initialTop), tops.distinct())

        compose.onNodeWithText("Genre 13").performKeyInput { pressKey(Key.DirectionDown) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Genre 17").assertIsFocused()
        assertNotEquals(initialTop, tileTop("Genre 9"))
    }
}
