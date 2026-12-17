package com.hans.aura.ui.genres

import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.hans.aura.model.Genre
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.library.BrowseGraph
import com.hans.aura.ui.library.browseItem
import com.hans.aura.ui.library.rememberBrowseFocus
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
        val runtime = FocusRuntime()
        compose.setContent {
            AuraTheme {
                CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                    CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                        val graph = remember {
                            BrowseGraph(
                                listOf(listOf("back")),
                                genres.map { browseItem(it.id) }.chunked(4),
                                browseItem("g12"),
                                rail = true
                            )
                        }
                        GenreGrid(
                            genres = genres,
                            serverUrl = "",
                            focus = rememberBrowseFocus("genres", graph),
                            onOpenGenre = {}
                        )
                    }
                }
            }
        }

        compose.runOnIdle { runtime.windowActive(true) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Genre 12").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.mainClock.advanceTimeBy(600)
        // Genre 9 sits beside the focused row's neighbour and is never focused.
        val initialTop = tileTop("Genre 9")
        assertTrue("Expected the grid to have scrolled", initialTop < tileTop("Genre 12"))

        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        compose.onNodeWithText("Genre 12").assertIsFocused()
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        val tops = List(24) {
            compose.mainClock.advanceTimeByFrame()
            tileTop("Genre 9")
        }
        compose.onNodeWithText("Genre 13").assertIsFocused()
        assertEquals(listOf(initialTop), tops.distinct())

        move(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("Genre 17").assertIsFocused()
        assertNotEquals(initialTop, tileTop("Genre 9"))
        compose.runOnIdle { runtime.close() }
    }
}
