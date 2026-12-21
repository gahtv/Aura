package com.hans.aura.playback

import android.app.Application
import android.content.Context
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.Session
import com.hans.aura.data.ha.HaVolumeConfig
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackRemoteVolumeBridgeTest {
    private data class ServiceCall(val path: String, val body: String)

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var server: MockWebServer
    private lateinit var jellyfin: JellyfinClient
    private var config = HaVolumeConfig()
    private var controller: HomeAssistantVolumeController? = null
    private var remote: PlaybackRemote? = null
    private val serviceCalls = Collections.synchronizedList(mutableListOf<ServiceCall>())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val context = ApplicationProvider.getApplicationContext<Context>()
        jellyfin = JellyfinClient(context)
    }

    @After
    fun tearDown() {
        remote?.stop()
        remote = null
        controller?.close()
        controller = null
        server.shutdown()
    }

    private val baseCommands = listOf(
        "Play", "Playstate", "DisplayMessage", "SetRepeatMode", "SetShuffleQueue"
    )

    private fun supportedCommands(
        bridgeActive: Boolean,
        state: HaVolumeState?
    ): List<String> {
        val json = Json.parseToJsonElement(PlaybackRemote.capabilitiesJson(bridgeActive, state))
            .jsonObject
        return json.getValue("SupportedCommands").jsonArray.map { it.jsonPrimitive.content }
    }

    @Test
    fun `capabilities include volume commands only when Jellyfin bridge is active`() {
        val full = HaVolumeState(
            supportsSet = true,
            supportsStep = true,
            supportsMute = true
        )
        val off = Json.parseToJsonElement(PlaybackRemote.capabilitiesJson(false, full)).jsonObject
        assertEquals(baseCommands, supportedCommands(false, full))
        assertEquals(true, off.getValue("SupportsMediaControl").jsonPrimitive.content.toBoolean())

        val displayed = Json.parseToJsonElement(PlaybackRemote.capabilitiesJson(true, full)).jsonObject
        assertEquals(
            baseCommands + listOf(
                "SetVolume", "VolumeUp", "VolumeDown", "ToggleMute", "Mute", "Unmute"
            ),
            supportedCommands(true, full)
        )
        assertEquals(true, displayed.getValue("SupportsMediaControl").jsonPrimitive.content.toBoolean())
    }

    @Test
    fun `step-only entity advertises only step commands without SetVolume`() {
        val stepOnly = HaVolumeState(
            supportsSet = false,
            supportsStep = true,
            supportsMute = false
        )
        assertEquals(
            baseCommands + listOf("VolumeUp", "VolumeDown"),
            supportedCommands(true, stepOnly)
        )
    }

    @Test
    fun `set-only entity advertises set and step commands without mute commands`() {
        val setOnly = HaVolumeState(
            supportsSet = true,
            supportsStep = false,
            supportsMute = false
        )
        assertEquals(
            baseCommands + listOf("SetVolume", "VolumeUp", "VolumeDown"),
            supportedCommands(true, setOnly)
        )
    }

    @Test
    fun `full entity advertises all volume and mute commands`() {
        val full = HaVolumeState(
            supportsSet = true,
            supportsStep = true,
            supportsMute = true
        )
        assertEquals(
            baseCommands + listOf(
                "SetVolume", "VolumeUp", "VolumeDown", "ToggleMute", "Mute", "Unmute"
            ),
            supportedCommands(true, full)
        )
    }

    @Test
    fun `general volume commands route to HA while bridge is active`() {
        val c = startController(level = 0.20f, muted = false, bridge = true)
        val r = createRemote(c)

        command(r, "SetVolume", "Volume", "42", numeric = true)
        assertEquals(0.42f, c.state.value.level!!, 0.0001f)

        command(r, "SetVolume", "Volume", "25", numeric = false)
        assertEquals(0.25f, c.state.value.level!!, 0.0001f)

        command(r, "VolumeUp")
        assertEquals(0.35f, c.state.value.level!!, 0.0001f)

        command(r, "VolumeDown")
        assertEquals(0.25f, c.state.value.level!!, 0.0001f)

        command(r, "ToggleMute")
        assertEquals(true, c.state.value.muted)

        command(r, "Unmute")
        assertEquals(false, c.state.value.muted)

        command(r, "Mute")
        assertEquals(true, c.state.value.muted)

        command(r, "ToggleMute")
        assertEquals(false, c.state.value.muted)
    }

    @Test
    fun `general volume commands are ignored when bridge or controller is disabled`() {
        val c = startController(level = 0.20f, muted = false, bridge = false)
        assertTrue(c.isActive())
        assertFalse(c.isJellyfinBridgeActive())
        val r = createRemote(c)

        command(r, "SetVolume", "Volume", "80", numeric = true)
        command(r, "VolumeUp")
        command(r, "VolumeDown")
        command(r, "ToggleMute")
        command(r, "Mute")
        command(r, "Unmute")

        assertEquals(0.20f, c.state.value.level!!, 0.0001f)
        assertEquals(false, c.state.value.muted)
        assertEquals(0L, c.state.value.lastInteractionMs)
        Thread.sleep(150)
        assertTrue("no volume service should be posted: $serviceCalls", serviceCalls.isEmpty())

        // A null controller must keep the same log-and-drop behavior.
        val nullRemote = createRemote(null)
        command(nullRemote, "SetVolume", "Volume", "80", numeric = true)
        command(nullRemote, "VolumeUp")
        command(nullRemote, "ToggleMute")
        assertEquals(0.20f, c.state.value.level!!, 0.0001f)
        assertEquals(false, c.state.value.muted)
    }

    @Test
    fun `target switch serializes capabilities posts so delayed reset cannot overtake hydrated commands`() {
        val allowAvrHydrate = CountDownLatch(1)
        val initialPosted = CountDownLatch(1)
        val resetPostStarted = CountDownLatch(1)
        val releaseResetPost = CountDownLatch(1)
        val finalPosted = CountDownLatch(1)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val postedCommands = Collections.synchronizedList(mutableListOf<List<String>>())
        val jellyfinSocket = AtomicReference<WebSocket?>(null)

        val tvState = stateJson(level = 0.30f, muted = false, entityId = "media_player.tv", name = "Living Room TV")
        val avrState = stateJson(level = 0.45f, muted = false, entityId = "media_player.avr", name = "Living Room AVR")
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
                                val msg = json.parseToJsonElement(text).jsonObject
                                when (msg["type"]?.jsonPrimitive?.content) {
                                    "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                                    "subscribe_events" -> webSocket.send("""{"type":"result","id":1,"success":true}""")
                                }
                            }
                        }
                    )
                    path == "/api/states/media_player.tv" && request.method == "GET" ->
                        MockResponse().setBody(tvState)
                    path == "/api/states/media_player.avr" && request.method == "GET" -> {
                        allowAvrHydrate.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody(avrState)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }

        val jellyfinServer = MockWebServer()
        jellyfinServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/socket")) {
                    return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            jellyfinSocket.set(webSocket)
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = Unit
                    })
                }
                if (path == "/Sessions/Capabilities/Full" && request.method == "POST") {
                    val active = inFlight.incrementAndGet()
                    maxInFlight.accumulateAndGet(active, ::maxOf)
                    try {
                        val body = request.body.readUtf8()
                        val cmds = Json.parseToJsonElement(body).jsonObject
                            .getValue("SupportedCommands").jsonArray
                            .map { it.jsonPrimitive.content }
                        val hasVolume = "SetVolume" in cmds
                        if (!hasVolume && initialPosted.count == 0L) {
                            resetPostStarted.countDown()
                            releaseResetPost.await(5, TimeUnit.SECONDS)
                        }
                        postedCommands.add(cmds)
                        if (hasVolume && initialPosted.count > 0L) {
                            initialPosted.countDown()
                        } else if (hasVolume && resetPostStarted.count == 0L) {
                            finalPosted.countDown()
                        }
                        return MockResponse().setResponseCode(204)
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
                return MockResponse().setResponseCode(404)
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        jellyfinServer.start()
        try {
            config = HaVolumeConfig(
                enabled = true,
                serverUrl = server.url("/").toString().trimEnd('/'),
                accessToken = "token",
                entityId = "media_player.tv",
                entityName = "Living Room TV",
                volumeStepPercent = 5,
                bridgeJellyfinVolume = true
            )
            val c = HomeAssistantVolumeController(
                client = HomeAssistantClient(),
                configProvider = { config },
                debounceMs = 40L
            )
            controller = c
            c.refreshConfig()
            awaitState { it.entityId == "media_player.tv" && it.supportsSet && it.connected }

            val jfUrl = jellyfinServer.url("/").toString().trimEnd('/')
            jellyfin.auth.installSession(Session(jfUrl, "user", "Test", "jf-token", "device-1"))
            val r = createRemote(c)
            r.start()

            assertTrue("initial capabilities should be posted", initialPosted.await(5, TimeUnit.SECONDS))

            // Switch target: refreshConfig() resets capabilities while AVR state fetch is still pending.
            config = config.copy(entityId = "media_player.avr", entityName = "Living Room AVR")
            c.refreshConfig()

            assertTrue("reset capabilities POST should start", resetPostStarted.await(5, TimeUnit.SECONDS))

            // Hydrate the AVR while the reset POST is still in-flight on the server.
            allowAvrHydrate.countDown()
            awaitState { it.entityId == "media_player.avr" && it.supportsSet }
            Thread.sleep(80)
            assertEquals("hydrated POST must wait for in-flight reset POST", 1, maxInFlight.get())

            // Complete the delayed reset POST and verify the coalesced hydrated POST follows it.
            releaseResetPost.countDown()
            assertTrue("hydrated capabilities POST should follow reset", finalPosted.await(5, TimeUnit.SECONDS))
            assertEquals("capabilities POSTs must never overlap", 1, maxInFlight.get())
            assertEquals(
                baseCommands + listOf(
                    "SetVolume", "VolumeUp", "VolumeDown", "ToggleMute", "Mute", "Unmute"
                ),
                postedCommands.last()
            )
        } finally {
            releaseResetPost.countDown()
            allowAvrHydrate.countDown()
            remote?.stop()
            remote = null
            jellyfinSocket.get()?.close(1000, null)
            jellyfinServer.shutdown()
            jellyfin.auth.clear()
        }
    }

    private fun startController(
        level: Float,
        muted: Boolean,
        bridge: Boolean
    ): HomeAssistantVolumeController {
        val initialState = stateJson(level, muted)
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
                                val msg = json.parseToJsonElement(text).jsonObject
                                when (msg["type"]?.jsonPrimitive?.content) {
                                    "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                                    "subscribe_events" -> webSocket.send("""{"type":"result","id":1,"success":true}""")
                                }
                            }
                        }
                    )
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse().setBody(initialState)
                    path == "/api/states" && request.method == "GET" ->
                        MockResponse().setBody("[$initialState]")
                    path.startsWith("/api/services/media_player/") && request.method == "POST" -> {
                        serviceCalls.add(ServiceCall(path, request.body.readUtf8()))
                        MockResponse().setBody("[]")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        config = HaVolumeConfig(
            enabled = true,
            serverUrl = server.url("/").toString().trimEnd('/'),
            accessToken = "token",
            entityId = "media_player.avr",
            entityName = "Aura Dummy AVR",
            volumeStepPercent = 10,
            bridgeJellyfinVolume = bridge
        )
        val c = HomeAssistantVolumeController(
            client = HomeAssistantClient(),
            configProvider = { config },
            debounceMs = 40L
        )
        controller = c
        c.refreshConfig()
        awaitState { it.available && it.connected && it.level != null }
        return c
    }

    private fun awaitState(predicate: (HaVolumeState) -> Boolean) {
        val c = controller!!
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (predicate(c.state.value)) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for HA state; last=${c.state.value}")
    }

    private fun createRemote(ha: HomeAssistantVolumeController?): PlaybackRemote {
        val r = PlaybackRemote(
            jellyfin = jellyfin,
            player = fakePlayer(),
            haVolume = ha
        ) { _, _, _, _ -> }
        remote = r
        return r
    }

    private fun fakePlayer(): Player =
        Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isPlaying", "getPlayWhenReady" -> false
                "getPlaybackState" -> Player.STATE_IDLE
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getShuffleModeEnabled" -> false
                "getMediaItemCount" -> 0
                "getCurrentMediaItem", "getCurrentMediaItemIndex" -> null
                else -> error("Unexpected player call: ${method.name}")
            }
        } as Player

    private fun command(
        remote: PlaybackRemote,
        name: String,
        argKey: String? = null,
        argValue: String? = null,
        numeric: Boolean = false
    ) {
        val message = buildJsonObject {
            put("MessageType", "GeneralCommand")
            put("Data", buildJsonObject {
                put("Name", name)
                if (argKey != null && argValue != null) {
                    put("Arguments", buildJsonObject {
                        if (numeric) {
                            put(argKey, JsonPrimitive(argValue.toFloat()))
                        } else {
                            put(argKey, argValue)
                        }
                    })
                }
            })
        }.toString()
        remote.handle(message)
    }

    private fun stateJson(
        level: Float,
        muted: Boolean,
        entityId: String = "media_player.avr",
        name: String = "Aura Dummy AVR"
    ): String =
        """{"entity_id":"$entityId","state":"on","attributes":{""" +
            """"friendly_name":"$name","supported_features":1036,""" +
            """"volume_level":$level,"is_volume_muted":$muted}}"""
}
