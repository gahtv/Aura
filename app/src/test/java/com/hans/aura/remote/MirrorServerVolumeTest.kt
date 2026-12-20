package com.hans.aura.remote

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.ha.HaVolumeConfig
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MirrorServerVolumeTest {
    private data class HttpResponse(val status: Int, val body: String)
    private data class ServiceCall(val path: String, val body: String)

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var server: MockWebServer
    private var config = HaVolumeConfig()
    private var controller: HomeAssistantVolumeController? = null
    private var token = ""
    private val serviceCalls = Collections.synchronizedList(mutableListOf<ServiceCall>())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val context = ApplicationProvider.getApplicationContext<Context>()
        MirrorServer.init(context)
        MirrorServer.start()
        waitForServer()
        token = pairToken()
    }

    @After
    fun tearDown() {
        controller?.let { MirrorServer.unbindVolume(it) }
        controller?.close()
        controller = null
        server.shutdown()
    }

    @Test
    fun `state includes volume block when bound and omits it when unbound`() {
        val c = startController(level = 0.42f)
        val state = http("GET", "/state", token)
        assertEquals(200, state.status)
        val volume = json.parseToJsonElement(state.body).jsonObject
            .getValue("volume").jsonObject
        assertEquals(true, volume.getValue("enabled").jsonPrimitive.content.toBoolean())
        assertEquals(true, volume.getValue("available").jsonPrimitive.content.toBoolean())
        assertEquals(true, volume.getValue("connected").jsonPrimitive.content.toBoolean())
        assertEquals("media_player.avr", volume.getValue("entityId").jsonPrimitive.content)
        assertEquals("Aura Dummy AVR", volume.getValue("name").jsonPrimitive.content)
        assertEquals(0.42f, volume.getValue("level").jsonPrimitive.content.toFloat(), 0.0001f)
        assertEquals(false, volume.getValue("muted").jsonPrimitive.content.toBoolean())
        assertEquals(true, volume.getValue("supportsSet").jsonPrimitive.content.toBoolean())
        assertEquals(true, volume.getValue("supportsStep").jsonPrimitive.content.toBoolean())
        assertEquals(true, volume.getValue("supportsMute").jsonPrimitive.content.toBoolean())

        MirrorServer.unbindVolume(c)
        val unboundState = http("GET", "/state", token)
        assertEquals(200, unboundState.status)
        assertFalse(json.parseToJsonElement(unboundState.body).jsonObject.containsKey("volume"))
        val disabled = http("POST", "/control?action=volume_up", token)
        assertEquals(409, disabled.status)
        assertEquals("""{"error":"ha_volume_disabled"}""", disabled.body)
    }

    @Test
    fun `volume control actions dispatch canonical level and percent parameters`() {
        val c = startController(level = 0.10f)

        val up = http("POST", "/control?action=volume_up", token)
        assertEquals(204, up.status)
        assertEquals(0.15f, c.state.value.level!!, 0.0001f)
        val firstSet = awaitService("/api/services/media_player/volume_set", 1)
        assertEquals(0.15f, bodyFloat(firstSet.body, "volume_level"), 0.0001f)

        val down = http("POST", "/control?action=volume_down", token)
        assertEquals(204, down.status)
        assertEquals(0.10f, c.state.value.level!!, 0.0001f)
        val secondSet = awaitService("/api/services/media_player/volume_set", 2)
        assertEquals(0.10f, bodyFloat(secondSet.body, "volume_level"), 0.0001f)

        val setFraction = http("POST", "/control?action=volume_set&level=0.01", token)
        assertEquals(204, setFraction.status)
        assertEquals(0.01f, c.state.value.level!!, 0.0001f)
        val thirdSet = awaitService("/api/services/media_player/volume_set", 3)
        assertEquals(0.01f, bodyFloat(thirdSet.body, "volume_level"), 0.0001f)

        val setOne = http("POST", "/control?action=volume_set&level=1", token)
        assertEquals(204, setOne.status)
        assertEquals(1.0f, c.state.value.level!!, 0.0001f)
        val fourthSet = awaitService("/api/services/media_player/volume_set", 4)
        assertEquals(1.0f, bodyFloat(fourthSet.body, "volume_level"), 0.0001f)

        val setPercentOne = http("POST", "/control?action=volume_set&percent=1", token)
        assertEquals(204, setPercentOne.status)
        assertEquals(0.01f, c.state.value.level!!, 0.0001f)
        val fifthSet = awaitService("/api/services/media_player/volume_set", 5)
        assertEquals(0.01f, bodyFloat(fifthSet.body, "volume_level"), 0.0001f)

        val setPercentFull = http("POST", "/control?action=volume_set&percent=100", token)
        assertEquals(204, setPercentFull.status)
        assertEquals(1.0f, c.state.value.level!!, 0.0001f)
        val sixthSet = awaitService("/api/services/media_player/volume_set", 6)
        assertEquals(1.0f, bodyFloat(sixthSet.body, "volume_level"), 0.0001f)

        val toggle = http("POST", "/control?action=volume_mute", token)
        assertEquals(204, toggle.status)
        assertEquals(true, c.state.value.muted)
        val mutedOn = awaitService("/api/services/media_player/volume_mute", 1)
        assertEquals(true, bodyBool(mutedOn.body, "is_volume_muted"))

        val explicitOff = http("POST", "/control?action=volume_mute&muted=false", token)
        assertEquals(204, explicitOff.status)
        assertEquals(false, c.state.value.muted)
        val mutedOff = awaitService("/api/services/media_player/volume_mute", 2)
        assertEquals(false, bodyBool(mutedOff.body, "is_volume_muted"))

        val explicitOn = http("POST", "/control?action=volume_mute&muted=true", token)
        assertEquals(204, explicitOn.status)
        assertEquals(true, c.state.value.muted)
        val mutedOnAgain = awaitService("/api/services/media_player/volume_mute", 3)
        assertEquals(true, bodyBool(mutedOnAgain.body, "is_volume_muted"))
    }

    @Test
    fun `volume control actions return 409 when HA volume is disabled`() {
        val c = startController(level = 0.20f)
        config = config.copy(enabled = false)
        c.refreshConfig()
        assertFalse(c.isActive())

        val actions = listOf(
            "/control?action=volume_up",
            "/control?action=volume_down",
            "/control?action=volume_mute",
            "/control?action=volume_set&percent=50"
        )
        for (path in actions) {
            val response = http("POST", path, token)
            assertEquals("status for $path", 409, response.status)
            assertEquals("""{"error":"ha_volume_disabled"}""", response.body)
        }
        assertEquals(null, c.state.value.level)
        assertEquals(0L, c.state.value.lastInteractionMs)
    }

    @Test
    fun `unknown volume actions and invalid args return 400 even when HA is disabled`() {
        val c = startController(level = 0.20f)

        val unknown = http("POST", "/control?action=volume_typo", token)
        assertEquals(400, unknown.status)

        config = config.copy(enabled = false)
        c.refreshConfig()
        assertFalse(c.isActive())

        assertEquals(400, http("POST", "/control?action=volume_typo", token).status)
        assertEquals(
            400,
            http("POST", "/control?action=volume_set&level=abc", token).status
        )
        assertEquals(
            400,
            http("POST", "/control?action=volume_set&percent=NaN", token).status
        )
    }

    @Test
    fun `state never leaks HA server url or token`() {
        val secretToken = "ha-secret-token-xyz"
        val c = startController(level = 0.42f, accessToken = secretToken)
        val response = http("GET", "/state", token)
        assertEquals(200, response.status)

        assertFalse("HA server URL leaked", response.body.contains(config.serverUrl))
        assertFalse("HA token leaked", response.body.contains(secretToken))
        assertFalse("server url key leaked", response.body.contains("serverUrl"))
        assertFalse("access token key leaked", response.body.contains("accessToken"))

        val volume = json.parseToJsonElement(response.body).jsonObject
            .getValue("volume").jsonObject
        assertEquals("media_player.avr", volume.getValue("entityId").jsonPrimitive.content)
    }

    private fun startController(
        level: Float = 0.42f,
        muted: Boolean = false,
        features: Int = 1036,
        enabled: Boolean = true,
        bridge: Boolean = true,
        accessToken: String = "token"
    ): HomeAssistantVolumeController {
        val initialState = stateJson(level, muted, features)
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
            enabled = enabled,
            serverUrl = server.url("/").toString().trimEnd('/'),
            accessToken = accessToken,
            entityId = "media_player.avr",
            entityName = "Aura Dummy AVR",
            volumeStepPercent = 5,
            bridgeJellyfinVolume = bridge
        )
        val c = HomeAssistantVolumeController(
            client = HomeAssistantClient(),
            configProvider = { config },
            debounceMs = 40L
        )
        controller = c
        MirrorServer.bindVolume(c)
        c.refreshConfig()
        awaitState { it.available && it.connected && it.level != null }
        return c
    }

    private fun stateJson(level: Float, muted: Boolean, features: Int): String =
        """{"entity_id":"media_player.avr","state":"on","attributes":{""" +
            """"friendly_name":"Aura Dummy AVR","supported_features":$features,""" +
            """"volume_level":$level,"is_volume_muted":$muted}}"""

    private fun awaitState(predicate: (HaVolumeState) -> Boolean) {
        val c = controller!!
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (predicate(c.state.value)) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for HA state; last=${c.state.value}")
    }

    private fun awaitService(path: String, minCount: Int): ServiceCall {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val matches = synchronized(serviceCalls) { serviceCalls.filter { it.path == path } }
            if (matches.size >= minCount) return matches[minCount - 1]
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for $path #$minCount; calls=$serviceCalls")
    }

    private fun bodyFloat(body: String, key: String): Float =
        json.parseToJsonElement(body).jsonObject.getValue(key).jsonPrimitive.content.toFloat()

    private fun bodyBool(body: String, key: String): Boolean =
        json.parseToJsonElement(body).jsonObject.getValue(key).jsonPrimitive.content.toBoolean()

    private fun waitForServer() {
        val deadline = System.currentTimeMillis() + 5_000L
        while (true) {
            try {
                val response = http("GET", "/health")
                if (response.status == 200) return
            } catch (e: Exception) {
                if (System.currentTimeMillis() >= deadline) throw e
            }
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("MirrorServer did not start")
            }
            Thread.sleep(25)
        }
    }

    private fun pairToken(): String {
        val result = CompletableFuture<HttpResponse>()
        Thread({
            try {
                result.complete(http("POST", "/pair/request?name=MirrorVolumeTest"))
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }, "pair-test").start()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (MirrorServer.pairing.value == null) {
            if (System.nanoTime() >= deadline) throw AssertionError("Pairing prompt not shown")
            Thread.sleep(10)
        }
        MirrorServer.answerPairing(true)
        val response = result.get(5, TimeUnit.SECONDS)
        assertEquals(200, response.status)
        return json.parseToJsonElement(response.body).jsonObject
            .getValue("token").jsonPrimitive.content
    }

    private fun http(method: String, path: String, token: String? = null): HttpResponse {
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 10_000
            val request = buildString {
                append("$method $path HTTP/1.1\r\nHost: 127.0.0.1:8099\r\nConnection: close\r\n")
                if (token != null) append("X-Aura-Token: $token\r\n")
                append("\r\n")
            }
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            val raw = socket.getInputStream().bufferedReader().readText()
            val status = raw.substringAfter("HTTP/1.1 ").substringBefore("\r\n")
                .substringBefore(" ").trim().toInt()
            val body = raw.substringAfter("\r\n\r\n", "")
            return HttpResponse(status, body)
        }
    }
}
