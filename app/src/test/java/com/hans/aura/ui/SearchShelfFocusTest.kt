package com.hans.aura.ui

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Fixtures
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.search.SearchScreen
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class SearchShelfFocusTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    @Test
    fun rightAtEndOfResultsKeepsFocusOnLastCard() {
        shadowOf(compose.activity.packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        val source = requireNotNull(MusicSources.current)
        val tipDismissed = Prefs.searchRemoteTipDismissed
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        val player = PlayerConnection(app, app.jellyfin) { app.jellyfin.auth.session }
        app.jellyfin.auth.save(Session("http://localhost", "u", "Test", "token", "device"))
        Prefs.searchRemoteTipDismissed = true
        MusicSources.install(object : MusicSource by source {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) =
                ItemsResponse(items = listOf(Fixtures.album("Aurora One"), Fixtures.album("Aurora Two")))

            override suspend fun atmosAlbumIds() = emptySet<String>()
        })
        try {
            compose.setContent {
                AuraTheme {
                    SearchScreen(app, player, focusTick = 0, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                }
            }
            compose.onNode(hasSetTextAction()).assertIsFocused().performTextInput("Aurora")
            val first = compose.onNodeWithText("Aurora One")
            val last = compose.onNodeWithText("Aurora Two")
            compose.waitUntil(5_000) { last.isDisplayed() }
            first.performSemanticsAction(SemanticsActions.RequestFocus)
            first.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            last.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
            last.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
            first.assertIsFocused()
        } finally {
            player.disconnect()
            MusicSources.install(source)
            app.jellyfin.auth.clear()
            Prefs.searchRemoteTipDismissed = tipDismissed
        }
    }
}
