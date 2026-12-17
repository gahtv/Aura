package com.hans.aura.ui.nowplaying

import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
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
import org.junit.Assert.assertTrue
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
@OptIn(ExperimentalTestApi::class)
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
    fun hardwareEscapeReturnsFromPreviewAndDismissesTheDialog() {
        val client = JellyfinClient(compose.activity.applicationContext)
        val jellyfin = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
        val source = object : MusicSource by jellyfin {
            override suspend fun searchProviderLyrics(itemId: String, searchWeb: Boolean) =
                ProviderLyricsResult.Success(listOf(ProviderLyricMatch("1", "Match", true, listOf("Lyric"))))
        }
        val visible = mutableStateOf(true)
        compose.setContent {
            AuraTheme {
                if (visible.value) ProviderLyricsDialog(
                    source, com.hans.aura.model.Track("track", "Test track"),
                    { visible.value = false }, {}
                )
            }
        }
        activateDialogWindow()
        val result = compose.onNodeWithText("Match · Synced")
        result.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithText("Back").assertIsFocused()

        dispatchDialogEscape(KeyEvent.ACTION_DOWN)
        result.assertIsFocused()
        compose.onNodeWithText("Preview lyrics").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue("Returning to results must keep the dialog window open", ShadowDialog.getLatestDialog().isShowing)
        }
        dispatchDialogEscape(KeyEvent.ACTION_DOWN, repeat = 1)
        dispatchDialogEscape(KeyEvent.ACTION_UP)
        result.assertIsFocused()

        dispatchDialogEscape(KeyEvent.ACTION_DOWN)
        compose.onNodeWithText("Find lyrics").assertDoesNotExist()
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

    @Test
    fun consentResultsPreviewSaveAndErrorCanBeOperatedWithTheRemote() {
        Prefs.init(compose.activity.applicationContext)
        Prefs.lyricsWebFallback = false
        val client = JellyfinClient(compose.activity.applicationContext)
        val jellyfin = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
        val source = object : MusicSource by jellyfin {
            var fail = false
            var saved: String? = null
            override suspend fun searchProviderLyrics(
                itemId: String, searchWeb: Boolean
            ): ProviderLyricsResult<List<ProviderLyricMatch>> =
                if (fail) ProviderLyricsResult.Failed else ProviderLyricsResult.Success(
                    if (searchWeb) List(12) { i ->
                        ProviderLyricMatch("$i", "Match $i", true, listOf("Line $i"))
                    } else emptyList()
                )

            override suspend fun saveProviderLyrics(itemId: String, matchId: String): ProviderLyricsResult<Unit> {
                saved = matchId
                return ProviderLyricsResult.Success(Unit)
            }
        }
        val visible = mutableStateOf(true)
        compose.setContent {
            AuraTheme {
                if (visible.value) ProviderLyricsDialog(
                    source, com.hans.aura.model.Track("track", "Test track"),
                    { visible.value = false }, { visible.value = false }
                )
            }
        }
        fun reopen() {
            compose.runOnIdle { visible.value = true }
            activateDialogWindow()
        }
        fun press(label: String, key: Key) {
            compose.waitUntilAtLeastOneExists(hasText(label) and isFocused(), 3_000)
            compose.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
        }
        fun back() = compose.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        fun dismiss() = compose.onNodeWithText("Find lyrics").assertDoesNotExist()
        fun results() = press("Search LRCLIB", Key.DirectionCenter)
        fun result(index: Int) = "Match $index · Synced"
        fun focusResult(index: Int) {
            compose.onNode(hasScrollAction()).performScrollToIndex(index)
            compose.onNodeWithText(result(index)).performSemanticsAction(SemanticsActions.RequestFocus)
        }

        activateDialogWindow()
        press("Search LRCLIB", Key.DirectionUp)
        press("Search LRCLIB", Key.DirectionLeft)
        for (key in listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft)) press("Close", key)
        press("Close", Key.DirectionRight)
        press("Search LRCLIB", Key.DirectionLeft)
        press("Close", Key.DirectionCenter)
        dismiss()
        reopen()
        press("Search LRCLIB", Key.DirectionLeft)
        compose.onNodeWithText("Close").assertIsFocused()
        back()
        dismiss()

        for (index in 0..11) {
            reopen()
            results()
            focusResult(index)
            press(result(index), Key.DirectionCenter)
            compose.onNodeWithText("Preview lyrics").assertExists()
            compose.onNodeWithText("Line $index").assertExists()
            press("Back", Key.DirectionRight)
            compose.onNodeWithText("Save to server").assertIsFocused()
            back()
            press(result(index), Key.DirectionCenter)
            press("Back", Key.DirectionCenter)
            compose.onNodeWithText(result(index)).assertIsFocused()
            back()
            dismiss()
        }
        for (ok in listOf(true, false)) {
            reopen()
            results()
            press(result(0), Key.DirectionUp)
            press(result(0), Key.DirectionDown)
            compose.onNodeWithText(result(1)).assertIsFocused()
            focusResult(11)
            press(result(11), Key.DirectionLeft)
            press(result(11), Key.DirectionRight)
            press(result(11), Key.DirectionDown)
            if (ok) press("Close", Key.DirectionCenter) else {
                compose.onNodeWithText("Close").assertIsFocused()
                back()
            }
            dismiss()
        }
        reopen()
        results()
        press(result(0), Key.DirectionCenter)
        press("Back", Key.DirectionRight)
        press("Save to server", Key.DirectionCenter)
        dismiss()
        assertEquals("0", source.saved)

        source.fail = true
        reopen()
        compose.onNodeWithText("Couldn't search for lyrics. Close and try again.").assertExists()
        press("Close", Key.DirectionCenter)
        dismiss()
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

    private fun dispatchDialogEscape(action: Int, repeat: Int = 0) {
        compose.runOnIdle {
            val callback = checkNotNull(ShadowDialog.getLatestDialog().window).callback
            val downTime = SystemClock.uptimeMillis()
            callback.dispatchKeyEvent(
                KeyEvent(
                    downTime, downTime, action, KeyEvent.KEYCODE_ESCAPE, repeat, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
                )
            )
        }
    }

    private fun activateDialogWindow() {
        compose.runOnIdle {
            val decor = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
            val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        }
    }
}
