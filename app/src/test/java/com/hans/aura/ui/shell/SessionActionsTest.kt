package com.hans.aura.ui.shell

import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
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
        app.jellyfin.auth.clear()
        player = PlayerConnection(app, app.jellyfin) { app.jellyfin.auth.session }
    }

    @After
    fun tearDown() = app.jellyfin.auth.clear()

    @Test
    fun `signing out removes only the current profile and keeps the server address`() {
        app.jellyfin.auth.save(alex)
        app.jellyfin.auth.save(sam)
        var signedOut = false

        endSession(app, player, SessionExit.SIGN_OUT) { signedOut = true }

        assertTrue(signedOut)
        assertNull(app.jellyfin.auth.session)
        assertEquals(alex.serverUrl, app.jellyfin.auth.lastServerUrl)
        assertEquals(
            listOf("alex"),
            app.jellyfin.auth.profilesForServer(alex.serverUrl).map { it.userId }
        )
    }

    @Test
    fun `signing in again keeps every profile and the server address`() {
        app.jellyfin.auth.save(alex)
        app.jellyfin.auth.save(sam)

        endSession(app, player, SessionExit.SIGN_IN_AGAIN) {}

        assertNull(app.jellyfin.auth.session)
        assertEquals(alex.serverUrl, app.jellyfin.auth.lastServerUrl)
        assertEquals(2, app.jellyfin.auth.profilesForServer(alex.serverUrl).size)
    }

    @Test
    fun `changing server forgets the address and all saved profiles`() {
        app.jellyfin.auth.save(alex)
        app.jellyfin.auth.save(sam)

        endSession(app, player, SessionExit.CHANGE_SERVER) {}

        assertNull(app.jellyfin.auth.session)
        assertNull(app.jellyfin.auth.lastServerUrl)
        assertTrue(app.jellyfin.auth.profilesForServer(alex.serverUrl).isEmpty())
    }
}
