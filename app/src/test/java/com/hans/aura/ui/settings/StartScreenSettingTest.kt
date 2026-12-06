package com.hans.aura.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hans.aura.data.Prefs
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.theme.AuraTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StartScreenSettingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Prefs.init(compose.activity)
        Prefs.startScreen = null
    }

    @Test
    fun homeIsTheDefaultAndPickingPlaylistsIsStored() {
        compose.setContent { AuraTheme { Column { StartScreenSection() } } }
        compose.onNodeWithText("Home").assertIsSelected()

        compose.onNodeWithText("Playlists").performClick()

        compose.onNodeWithText("Playlists").assertIsSelected()
        compose.onNodeWithText("Home").assertIsNotSelected()
        assertEquals(Screen.Playlists, NavSpec.startScreen(Prefs.startScreen))
    }
}
