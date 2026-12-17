package com.hans.aura.ui.nowplaying

import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.JellyfinSource
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.ProviderLyricMatch
import com.hans.aura.data.Prefs
import com.hans.aura.data.ProviderLyricsResult
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class ProviderLyricsFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun backFromPreviewRestoresTheFocusedResultAndItsScrollPosition() {
        shadowOf(compose.activity.packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val client = JellyfinClient(compose.activity.applicationContext)
        val jellyfin = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
        val source = object : MusicSource by jellyfin {
            override suspend fun searchProviderLyrics(itemId: String, searchWeb: Boolean) =
                ProviderLyricsResult.Success(List(12) { index ->
                    ProviderLyricMatch("$index", "Match $index", true, listOf("Lyric $index"))
                })
        }
        compose.setContent {
            AuraTheme {
                ProviderLyricsDialog(source, com.hans.aura.model.Track("track", "Test track"), {}, {})
            }
        }
        activateDialogWindow()
        fun result(index: Int) = compose.onNodeWithText("Match $index · Synced")

        compose.onNode(hasScrollAction()).performScrollToIndex(4)
        result(5).performSemanticsAction(SemanticsActions.RequestFocus)
        val selected = result(5).assertIsFocused()
        val initialTop = selected.getUnclippedBoundsInRoot().top
        selected.performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Preview lyrics").assertExists()
        compose.onNodeWithText("Back").performSemanticsAction(SemanticsActions.OnClick)

        val restored = result(5).assertIsFocused()
        assertEquals(initialTop, restored.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun asksBeforeSearchingLrclibWhenOnlineLookupIsOff() {
        val searches = showDialogWithEmptyServer(onlineLookup = false)

        compose.onNodeWithText("Search LRCLIB").assertIsFocused()
        assertEquals(listOf(false), searches)
        compose.onNodeWithText("Search LRCLIB").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("LRCLIB · Synced").assertIsFocused()
        assertEquals(listOf(false, true), searches)
    }

    @Test
    fun searchesLrclibWithoutAskingWhenOnlineLookupIsOn() {
        val searches = showDialogWithEmptyServer(onlineLookup = true)

        compose.onNodeWithText("LRCLIB · Synced").assertIsFocused()
        compose.onNodeWithText("Search LRCLIB").assertDoesNotExist()
        assertEquals(listOf(true), searches)
    }

    private fun showDialogWithEmptyServer(onlineLookup: Boolean): List<Boolean> {
        Prefs.init(compose.activity.applicationContext)
        Prefs.lyricsWebFallback = onlineLookup
        val searches = mutableListOf<Boolean>()
        val client = JellyfinClient(compose.activity.applicationContext)
        val jellyfin = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
        val source = object : MusicSource by jellyfin {
            override suspend fun searchProviderLyrics(itemId: String, searchWeb: Boolean) =
                ProviderLyricsResult.Success(
                    if (searchWeb) listOf(ProviderLyricMatch("lrclib:1", "LRCLIB", true, listOf("Web lyric")))
                    else emptyList()
                ).also { searches += searchWeb }
        }
        compose.setContent {
            AuraTheme {
                ProviderLyricsDialog(source, com.hans.aura.model.Track("track", "Test track"), {}, {})
            }
        }
        activateDialogWindow()
        compose.waitForIdle()
        return searches
    }

    private fun activateDialogWindow() {
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        }
    }
}
