package com.hans.aura.ui.screensaver

import android.content.ComponentName
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.MainActivity
import com.hans.aura.data.Prefs
import com.hans.aura.handleCapturedVolumeKey
import com.hans.aura.playback.PlaybackService
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class ScreensaverVolumeCaptureTest {
    @Test
    fun screensaverUsesHomeAssistantVolumeKeyCaptureWithoutDismissing() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))

        val prevEnabled = Prefs.haVolumeEnabled
        val prevUrl = Prefs.haServerUrl
        val prevToken = Prefs.haAccessToken
        val prevEntityId = Prefs.haEntityId
        val prevEntityName = Prefs.haEntityName
        val prevStep = Prefs.haVolumeStepPercent
        val prevCapture = Prefs.haCaptureVolumeKeys

        // VOLUME_SET (4) + VOLUME_STEP (1024) = 1028 (no VOLUME_MUTE bit 8).
        val entityJson =
            """{"entity_id":"media_player.avr","state":"on","attributes":{""" +
                """"friendly_name":"AVR","supported_features":1028,""" +
                """"volume_level":0.30,"is_volume_muted":false}}"""

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/websocket" -> MockResponse().withWebSocketUpgrade(
                        object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                webSocket.send("""{"type":"auth_required"}""")
                            }

                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(1000, null)
                            }

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                when {
                                    text.contains("\"type\":\"auth\"") ->
                                        webSocket.send("""{"type":"auth_ok"}""")
                                    text.contains("\"type\":\"subscribe_events\"") ->
                                        webSocket.send("""{"id":1,"type":"result","success":true}""")
                                }
                            }
                        }
                    )
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody(entityJson)
                    path.startsWith("/api/services/media_player/") && request.method == "POST" ->
                        MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        server.start()

        try {
            Prefs.haVolumeEnabled = true
            Prefs.haServerUrl = server.url("/").toString().trimEnd('/')
            Prefs.haAccessToken = "token"
            Prefs.haEntityId = "media_player.avr"
            Prefs.haEntityName = "AVR"
            Prefs.haVolumeStepPercent = 5
            Prefs.haCaptureVolumeKeys = true

            val ha = app.container.haVolumeController
            ha.refreshConfig()
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline && !ha.canHandleVolumeStep()) {
                Thread.sleep(10)
            }
            assertTrue("HA controller should hydrate volume step support", ha.canHandleVolumeStep())
            assertFalse("Entity does not support mute", ha.canHandleMute())

            Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                val screensaver = ReflectionHelpers.getField<IdleScreensaver>(activity, "screensaver")
                screensaver.visibility.targetState = true
                assertTrue(screensaver.showing)

                // Supported volume key: captured by HA (press & release), screensaver stays visible.
                assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
                assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
                assertTrue("Screensaver must stay visible on captured volume key", screensaver.showing)
                assertEquals(0.35f, ha.state.value.level!!, 0.001f)

                // Unsupported mute key: left to platform, screensaver stays visible.
                assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)))
                assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_MUTE)))
                assertTrue("Screensaver must stay visible on uncaptured mute key", screensaver.showing)

                // With key capture disabled: volume keys pass to platform, screensaver stays visible.
                Prefs.haCaptureVolumeKeys = false
                ha.refreshConfig()
                assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
                assertFalse(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
                assertTrue("Screensaver must stay visible when capture is disabled", screensaver.showing)
            }
        } finally {
            Prefs.haVolumeEnabled = prevEnabled
            Prefs.haServerUrl = prevUrl
            Prefs.haAccessToken = prevToken
            Prefs.haEntityId = prevEntityId
            Prefs.haEntityName = prevEntityName
            Prefs.haVolumeStepPercent = prevStep
            Prefs.haCaptureVolumeKeys = prevCapture
            app.container.haVolumeController.refreshConfig()
            server.shutdown()
        }
    }

    @Test
    fun dreamServiceCapturesVolumeKeysThroughHomeAssistantWithoutWaking() {
        val app = ApplicationProvider.getApplicationContext<AuraApp>()

        val prevEnabled = Prefs.haVolumeEnabled
        val prevUrl = Prefs.haServerUrl
        val prevToken = Prefs.haAccessToken
        val prevEntityId = Prefs.haEntityId
        val prevEntityName = Prefs.haEntityName
        val prevStep = Prefs.haVolumeStepPercent
        val prevCapture = Prefs.haCaptureVolumeKeys

        // VOLUME_SET (4) + VOLUME_STEP (1024) = 1028 (no VOLUME_MUTE bit 8).
        val entityJson =
            """{"entity_id":"media_player.avr","state":"on","attributes":{""" +
                """"friendly_name":"AVR","supported_features":1028,""" +
                """"volume_level":0.30,"is_volume_muted":false}}"""

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/websocket" -> MockResponse().withWebSocketUpgrade(
                        object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                webSocket.send("""{"type":"auth_required"}""")
                            }

                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(1000, null)
                            }

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                when {
                                    text.contains("\"type\":\"auth\"") ->
                                        webSocket.send("""{"type":"auth_ok"}""")
                                    text.contains("\"type\":\"subscribe_events\"") ->
                                        webSocket.send("""{"id":1,"type":"result","success":true}""")
                                }
                            }
                        }
                    )
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody(entityJson)
                    path.startsWith("/api/services/media_player/") && request.method == "POST" ->
                        MockResponse()
                            .addHeader("Content-Type", "application/json")
                            .setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        server.start()

        val dream = Robolectric.buildService(MusicDreamService::class.java).create()
        try {
            Prefs.haVolumeEnabled = true
            Prefs.haServerUrl = server.url("/").toString().trimEnd('/')
            Prefs.haAccessToken = "token"
            Prefs.haEntityId = "media_player.avr"
            Prefs.haEntityName = "AVR"
            Prefs.haVolumeStepPercent = 5
            Prefs.haCaptureVolumeKeys = true

            val ha = app.container.haVolumeController
            ha.refreshConfig()
            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline && !ha.canHandleVolumeStep()) {
                Thread.sleep(10)
            }
            assertTrue("HA controller should hydrate volume step support", ha.canHandleVolumeStep())
            assertFalse("Entity does not support mute", ha.canHandleMute())

            val service = dream.get()

            // Captured volume key: consumed by the dream (press & release return
            // true — never passed to the platform, so the dream does not wake),
            // and the step lands on the HA entity.
            assertTrue(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
            assertTrue(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
            assertEquals(0.35f, ha.state.value.level!!, 0.001f)

            // Unsupported mute key: not captured — handed to the platform (wakes,
            // exactly like the pre-capture behaviour).
            assertFalse(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)))
            assertFalse(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_MUTE)))

            // With key capture disabled: volume keys pass to the platform again.
            Prefs.haCaptureVolumeKeys = false
            ha.refreshConfig()
            assertFalse(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP)))
            assertFalse(service.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP)))
        } finally {
            dream.destroy()
            Prefs.haVolumeEnabled = prevEnabled
            Prefs.haServerUrl = prevUrl
            Prefs.haAccessToken = prevToken
            Prefs.haEntityId = prevEntityId
            Prefs.haEntityName = prevEntityName
            Prefs.haVolumeStepPercent = prevStep
            Prefs.haCaptureVolumeKeys = prevCapture
            app.container.haVolumeController.refreshConfig()
            server.shutdown()
        }
    }

    @Test
    fun uncapturedFreshPressClearsStaleOwnershipAndCapturedRepeatsStayConsumed() {
        val captured = mutableSetOf(KeyEvent.KEYCODE_VOLUME_UP)

        // A fresh uncaptured press must clear stale ownership and stay with the platform.
        assertFalse(
            handleCapturedVolumeKey(
                KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP),
                null,
                captured
            )
        )
        assertTrue(captured.isEmpty())

        // While a key is owned, repeats and the release are consumed even if
        // the controller can no longer handle it mid-hold.
        captured.add(KeyEvent.KEYCODE_VOLUME_UP)
        val repeat = KeyEvent(
            0L,
            0L,
            KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_VOLUME_UP,
            1
        )
        assertTrue(handleCapturedVolumeKey(repeat, null, captured))
        assertTrue(captured.contains(KeyEvent.KEYCODE_VOLUME_UP))
        assertTrue(
            handleCapturedVolumeKey(
                KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP),
                null,
                captured
            )
        )
        assertFalse(captured.contains(KeyEvent.KEYCODE_VOLUME_UP))

        // A repeat arriving without ownership stays with the platform.
        assertFalse(handleCapturedVolumeKey(repeat, null, captured))
    }

    @Test
    fun windowFocusLossClearsCapturedVolumeKeys() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val captured = ReflectionHelpers.getField<MutableSet<Int>>(
                activity,
                "capturedVolumeKeys"
            )
            captured.add(KeyEvent.KEYCODE_VOLUME_UP)
            activity.onWindowFocusChanged(false)
            assertTrue("losing window focus must drop captured keys", captured.isEmpty())
        }
    }

    @Test
    fun dreamStoppedAndDetachedClearCapturedVolumeKeys() {
        val dream = Robolectric.buildService(MusicDreamService::class.java).create()
        try {
            val service = dream.get()
            val captured = ReflectionHelpers.getField<MutableSet<Int>>(
                service,
                "capturedVolumeKeys"
            )
            captured.add(KeyEvent.KEYCODE_VOLUME_UP)
            MusicDreamService::class.java
                .getDeclaredMethod("onDreamingStopped")
                .apply { isAccessible = true }
                .invoke(service)
            assertTrue("dream stop must drop captured keys", captured.isEmpty())

            captured.add(KeyEvent.KEYCODE_VOLUME_UP)
            MusicDreamService::class.java
                .getDeclaredMethod("onDetachedFromWindow")
                .apply { isAccessible = true }
                .invoke(service)
            assertTrue("dream detach must drop captured keys", captured.isEmpty())
        } finally {
            dream.destroy()
        }
    }
}
