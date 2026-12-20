package com.hans.aura.ui.shell

import android.content.ComponentName
import androidx.compose.ui.focus.FocusRequester
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Session
import com.hans.aura.model.Track
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.ContextMenuSpec
import com.hans.aura.ui.player.PlayerConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The three exit modes differ in what credentials they keep. */
@RunWith(RobolectricTestRunner::class)
class SessionActionsTest {
    private lateinit var app: AuraApp
    private lateinit var player: PlayerConnection
    private val alex = Session("http://localhost:8096", "alex", "Alex", "token-a", "device")
    private val sam = alex.copy(userId = "sam", userName = "Sam", accessToken = "token-b")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        app.container.auth.clear()
        app.container.contextMenu.close()
        player = PlayerConnection(app) { app.container.auth.session }
    }

    @After
    fun tearDown() {
        app.container.contextMenu.close()
        app.container.auth.clear()
    }

    private fun openMenuAndPicker() {
        app.container.contextMenu.open(ContextMenuSpec(title = "Open menu", actions = emptyList()))
        app.container.contextMenu.lastInvoker = FocusRequester()
        app.container.contextMenu.openPicker(
            listOf(Track(id = "t1", name = "Track 1", durationMs = 180_000L)),
            FocusRequester()
        )
    }

    private fun assertMenuClosed() {
        assertNull(app.container.contextMenu.current)
        assertNull(app.container.contextMenu.pickerTracks)
        assertNull(app.container.contextMenu.lastInvoker)
        assertNull(app.container.contextMenu.pickerInvoker)
    }

    @Test
    fun `signing out removes only the current profile and keeps the server address`() {
        app.container.auth.save(alex)
        app.container.auth.save(sam)
        var signedOut = false

        endSession(app, player, SessionExit.SIGN_OUT) { signedOut = true }

        assertTrue(signedOut)
        assertNull(app.container.auth.session)
        assertEquals(alex.serverUrl, app.container.auth.lastServerUrl)
        assertEquals(
            listOf("alex"),
            app.container.auth.profilesForServer(alex.serverUrl).map { it.userId }
        )
    }

    @Test
    fun `signing in again keeps every profile and the server address`() {
        app.container.auth.save(alex)
        app.container.auth.save(sam)

        endSession(app, player, SessionExit.SIGN_IN_AGAIN) {}

        assertNull(app.container.auth.session)
        assertEquals(alex.serverUrl, app.container.auth.lastServerUrl)
        assertEquals(2, app.container.auth.profilesForServer(alex.serverUrl).size)
    }

    @Test
    fun `changing server forgets the address and all saved profiles`() {
        app.container.auth.save(alex)
        app.container.auth.save(sam)

        endSession(app, player, SessionExit.CHANGE_SERVER) {}

        assertNull(app.container.auth.session)
        assertNull(app.container.auth.lastServerUrl)
        assertTrue(app.container.auth.profilesForServer(alex.serverUrl).isEmpty())
    }

    @Test
    fun `ending a session closes an open context menu and playlist picker`() {
        app.container.auth.save(alex)
        openMenuAndPicker()

        endSession(app, player, SessionExit.SIGN_OUT) {}

        assertMenuClosed()
    }

    @Test
    fun `switching profiles closes an open context menu and playlist picker`() {
        app.container.auth.save(alex)
        openMenuAndPicker()

        switchSession(app, player, sam) {}

        assertMenuClosed()
    }
}
