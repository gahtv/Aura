package com.hans.aura.data.ha

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HomeAssistantVolumeControllerTest {
    private lateinit var server: MockWebServer
    private val client = HomeAssistantClient()
    private val json = Json { ignoreUnknownKeys = true }
    private var config = HaVolumeConfig()
    private var nowMs = 1000L
    private var lifeCounter = 0
    private var controller: HomeAssistantVolumeController? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        controller?.close()
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    private fun stateJson(
        entityId: String = "media_player.tv",
        features: Int = 1036,
        level: Float? = 0.3f,
        muted: Boolean? = false,
        state: String = "on"
    ): String {
        val attrs = buildString {
            append("\"friendly_name\":\"Living Room TV\"")
            append(",\"supported_features\":$features")
            if (level != null) append(",\"volume_level\":$level")
            if (muted != null) append(",\"is_volume_muted\":$muted")
        }
        return """{"entity_id":"$entityId","state":"$state","attributes":{$attrs}}"""
    }

    private fun configureServer(
        initialState: String = stateJson(),
        onService: ((RecordedRequest) -> Unit)? = null
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/websocket" -> MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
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
                    })
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse().setBody(initialState)
                    path == "/api/states" && request.method == "GET" ->
                        MockResponse().setBody("[$initialState]")
                    path.startsWith("/api/services/media_player/") && request.method == "POST" -> {
                        onService?.invoke(request)
                        MockResponse().setBody("[]")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
    }

    private fun activeConfig(
        step: Int = 5,
        entityName: String = "Living Room TV",
        bridge: Boolean = true,
        captureKeys: Boolean = false,
        showNowPlaying: Boolean = false
    ) = HaVolumeConfig(
        enabled = true,
        serverUrl = baseUrl(),
        accessToken = "token",
        entityId = "media_player.tv",
        entityName = entityName,
        volumeStepPercent = step,
        bridgeJellyfinVolume = bridge,
        captureVolumeKeys = captureKeys,
        showNowPlayingVolume = showNowPlaying
    )

    private fun startController(cfg: HaVolumeConfig): HomeAssistantVolumeController {
        config = cfg
        val c = HomeAssistantVolumeController(
            client = client,
            configProvider = { config },
            clockMs = { nowMs },
            debounceMs = 80L
        )
        controller = c
        c.refreshConfig()
        return c
    }

    private fun awaitState(timeoutMs: Long = 4_000L, predicate: (HaVolumeState) -> Boolean): HaVolumeState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val s = controller!!.state.value
            if (predicate(s)) return s
            Thread.sleep(10)
        }
        throw AssertionError("Timed out waiting for state; last=${controller!!.state.value}")
    }

    private fun takeRequestMatching(
        timeoutMs: Long = 4_000L,
        predicate: (RecordedRequest) -> Boolean
    ): RecordedRequest {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val req = server.takeRequest(remaining, TimeUnit.MILLISECONDS) ?: break
            if (predicate(req)) return req
        }
        throw AssertionError("Timed out waiting for matching request")
    }

    private fun isService(pathSuffix: String): (RecordedRequest) -> Boolean =
        { it.method == "POST" && it.path == "/api/services/media_player/$pathSuffix" }

    @Test
    fun `refreshConfig hydrates state and exposes capability flags`() {
        configureServer()
        val c = startController(
            activeConfig(step = 10, bridge = false, captureKeys = true, showNowPlaying = true)
        )

        val hydrated = awaitState { it.available && it.level != null && it.connected }
        assertTrue(c.isActive())
        assertTrue(c.isKeyCaptureActive())
        assertTrue(c.canHandleVolumeStep())
        assertTrue(c.canHandleMute())
        assertFalse(c.isJellyfinBridgeActive())
        assertTrue(c.isNowPlayingControlActive())
        assertTrue(hydrated.configured && hydrated.enabled)
        assertEquals("media_player.tv", hydrated.entityId)
        assertEquals("Living Room TV", hydrated.entityName)
        assertEquals(0.3f, hydrated.level!!, 0.0001f)
        assertEquals(false, hydrated.muted)
        assertTrue(hydrated.supportsSet && hydrated.supportsStep && hydrated.supportsMute)
    }

    @Test
    fun `volumeUp updates optimistically and coalesces rapid steps into one volume_set`() {
        val servicePaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        configureServer(onService = { req ->
            servicePaths.add(req.path.orEmpty())
        })
        val c = startController(activeConfig(step = 5))
        awaitState { it.connected && it.available && it.level != null }

        c.volumeUp()
        assertEquals(0.35f, c.state.value.level!!, 0.0001f)
        assertEquals(1, c.state.value.lastStepDirection)
        assertEquals(1000L, c.state.value.lastInteractionMs)

        c.volumeUp()
        c.volumeUp()
        c.volumeDown()
        // 0.30 + 0.05 + 0.05 + 0.05 - 0.05 = 0.40 latest-wins.
        assertEquals(0.4f, c.state.value.level!!, 0.0001f)

        val req = takeRequestMatching(predicate = isService("volume_set"))
        val body = json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("media_player.tv", body["entity_id"]!!.jsonPrimitive.content)
        assertEquals(0.4f, body["volume_level"]!!.jsonPrimitive.content.toFloat(), 0.0001f)

        // Let any stray extra debounce jobs fire, then confirm exactly one POST landed.
        Thread.sleep(220)
        while (true) {
            val extra = server.takeRequest(50, TimeUnit.MILLISECONDS) ?: break
            if (extra.method == "POST") servicePaths.add(extra.path.orEmpty())
        }
        assertEquals(1, servicePaths.size)
        assertEquals("/api/services/media_player/volume_set", servicePaths.single())
    }

    @Test
    fun `volumeDown uses setVolume path when entity supports volume set`() {
        configureServer()
        val c = startController(activeConfig(step = 10))
        awaitState { it.connected && it.available && it.level != null }

        c.volumeDown()

        assertEquals(0.2f, c.state.value.level!!, 0.0001f)
        val req = takeRequestMatching(predicate = isService("volume_set"))
        val body = json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(0.2f, body["volume_level"]!!.jsonPrimitive.content.toFloat(), 0.0001f)
    }

    @Test
    fun `volumeUp and volumeDown fall back to step service when entity lacks VOLUME_SET`() {
        configureServer(initialState = stateJson(features = 1024, level = null))
        val c = startController(activeConfig())
        val hydrated = awaitState { it.available && it.supportsStep }
        assertFalse(hydrated.supportsSet)
        assertNull("step-only entity may have no level", hydrated.level)

        c.volumeUp()
        assertEquals(1, c.state.value.lastStepDirection)
        assertEquals(1000L, c.state.value.lastInteractionMs)
        val up = takeRequestMatching(predicate = isService("volume_up"))
        assertNotNull(up)
        assertEquals("media_player.tv", json.parseToJsonElement(up.body.readUtf8()).jsonObject["entity_id"]!!.jsonPrimitive.content)

        c.volumeDown()
        assertEquals(-1, c.state.value.lastStepDirection)
        val down = takeRequestMatching(predicate = isService("volume_down"))
        assertEquals("media_player.tv", json.parseToJsonElement(down.body.readUtf8()).jsonObject["entity_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `toggleMute flips muted optimistically and posts volume_mute`() {
        configureServer(initialState = stateJson(features = 12, muted = false))
        val c = startController(activeConfig())
        awaitState { it.connected && it.available && it.muted == false }

        c.toggleMute()
        assertEquals(true, c.state.value.muted)
        assertEquals(1000L, c.state.value.lastInteractionMs)
        val first = takeRequestMatching(predicate = isService("volume_mute"))
        val firstBody = json.parseToJsonElement(first.body.readUtf8()).jsonObject
        assertEquals("true", firstBody["is_volume_muted"]!!.jsonPrimitive.content)

        nowMs = 2222L
        c.toggleMute()
        assertEquals(false, c.state.value.muted)
        assertEquals(2222L, c.state.value.lastInteractionMs)
        val second = takeRequestMatching(predicate = isService("volume_mute"))
        val secondBody = json.parseToJsonElement(second.body.readUtf8()).jsonObject
        assertEquals("false", secondBody["is_volume_muted"]!!.jsonPrimitive.content)
    }

    @Test
    fun `reconnect refreshes stale cached level before stepping`() {
        val currentState = AtomicReference(stateJson(features = 4, level = 0.2f))
        val serverSocket = AtomicReference<WebSocket?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/websocket" -> MockResponse().withWebSocketUpgrade(
                        object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                serverSocket.set(webSocket)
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
                        MockResponse().setBody(currentState.get())
                    path.startsWith("/api/services/media_player/") && request.method == "POST" ->
                        MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        val c = startController(activeConfig(step = 5, captureKeys = true))
        awaitState { it.connected && it.level == 0.2f }
        assertTrue(c.canHandleVolumeStep())
        assertFalse(c.canHandleMute())

        currentState.set(stateJson(features = 4, level = 0.8f))
        serverSocket.get()!!.close(1000, "drop")
        awaitState(timeoutMs = 8_000L) { !it.connected }
        assertEquals(0.2f, c.state.value.level!!, 0.0001f)

        // Reconnect triggers a REST snapshot refresh before the next absolute step.
        awaitState(timeoutMs = 8_000L) { it.connected && it.level == 0.8f }
        c.volumeDown()
        assertEquals(0.75f, c.state.value.level!!, 0.0001f)
        val req = takeRequestMatching(predicate = isService("volume_set"))
        val body = json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(0.75f, body["volume_level"]!!.jsonPrimitive.content.toFloat(), 0.0001f)
    }

    @Test
    fun `slower REST snapshot does not overwrite newer WebSocket event`() {
        val stateRequests = AtomicInteger(0)
        val serverSocket = AtomicReference<WebSocket?>()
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
                                    "subscribe_events" -> {
                                        serverSocket.set(webSocket)
                                        webSocket.send("""{"type":"result","id":1,"success":true}""")
                                    }
                                }
                            }
                        }
                    )
                    path.startsWith("/api/states/") && request.method == "GET" -> {
                        stateRequests.incrementAndGet()
                        MockResponse()
                            .setBody(stateJson(level = 0.2f))
                            .setBodyDelay(800, TimeUnit.MILLISECONDS)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        val c = startController(activeConfig(step = 5))
        awaitState { it.connected }
        val deadline = System.currentTimeMillis() + 4_000L
        while ((stateRequests.get() < 2 || serverSocket.get() == null) &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(10)
        }
        assertTrue("initial and reconnect snapshots should be in flight", stateRequests.get() >= 2)
        val ws = serverSocket.get()!!
        ws.send(
            """
            {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
              "entity_id":"media_player.tv","new_state":{"entity_id":"media_player.tv",
              "state":"on","attributes":{"friendly_name":"Living Room TV",
              "supported_features":1036,"volume_level":0.7,"is_volume_muted":false}}}}}
            """.trimIndent()
        )
        awaitState { it.level == 0.7f }

        // Wait for the delayed REST snapshots (with stale 0.2) to arrive.
        Thread.sleep(1_200)
        assertEquals(0.7f, c.state.value.level!!, 0.0001f)
    }

    @Test
    fun `teardown resets state and flags when config is disabled`() {
        configureServer()
        val c = startController(activeConfig())
        awaitState { it.available && it.level != null && it.connected }
        assertTrue(c.isActive())

        config = config.copy(enabled = false)
        c.refreshConfig()

        assertFalse(c.isActive())
        assertFalse(c.isKeyCaptureActive())
        assertFalse(c.canHandleVolumeStep())
        assertFalse(c.canHandleMute())
        assertFalse(c.isJellyfinBridgeActive())
        assertFalse(c.isNowPlayingControlActive())
        val s = c.state.value
        assertTrue("saved creds stay configured for the Settings UI", s.configured)
        assertFalse(s.enabled)
        assertFalse(s.connected)
        assertFalse(s.available)
        assertNull(s.level)
        assertNull(s.muted)
        assertEquals("media_player.tv", s.entityId)
        assertEquals("Living Room TV", s.entityName)
    }

    @Test
    fun `teardown resets state when entity id is cleared`() {
        configureServer()
        val c = startController(activeConfig())
        awaitState { it.available && it.level != null }

        config = config.copy(entityId = "", entityName = "")
        c.refreshConfig()

        assertFalse(c.isActive())
        assertFalse(c.state.value.configured)
        assertFalse(c.state.value.available)
        assertNull(c.state.value.level)
    }

    @Test
    fun `operations are ignored while inactive`() {
        configureServer()
        val c = startController(HaVolumeConfig())
        assertFalse(c.isActive())

        c.volumeUp()
        c.setVolume(0.8f)
        c.toggleMute()

        assertEquals(0L, c.state.value.lastInteractionMs)
        assertNull(c.state.value.level)
        assertNull(c.state.value.muted)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `concurrent volume steps never lose updates and flush latest level`() {
        configureServer()
        val c = startController(activeConfig(step = 5))
        awaitState { it.connected && it.available && it.level != null }

        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        try {
            repeat(threads) {
                pool.submit {
                    ready.countDown()
                    if (!go.await(5, TimeUnit.SECONDS)) return@submit
                    c.volumeUp()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(0.7f, c.state.value.level!!, 0.0001f)
        val req = takeRequestMatching(predicate = isService("volume_set"))
        val body = json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(0.7f, body["volume_level"]!!.jsonPrimitive.content.toFloat(), 0.0001f)
    }

    @Test
    fun `concurrent mute toggles never double-toggle and post in order`() {
        val calls = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        configureServer(
            initialState = stateJson(features = 1036, muted = false),
            onService = { req ->
                if (req.path == "/api/services/media_player/volume_mute") {
                    val body = json.parseToJsonElement(req.body.readUtf8()).jsonObject
                    calls.add(
                        body["is_volume_muted"]!!.jsonPrimitive.content.toBoolean()
                    )
                }
            }
        )
        val c = startController(activeConfig())
        awaitState { it.connected && it.available && it.muted == false }

        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        try {
            repeat(threads) {
                pool.submit {
                    ready.countDown()
                    if (!go.await(5, TimeUnit.SECONDS)) return@submit
                    c.toggleMute()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(false, c.state.value.muted)
        val deadline = System.currentTimeMillis() + 5_000L
        while (calls.size < threads && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(
            listOf(true, false, true, false, true, false, true, false),
            calls.toList()
        )
    }

    @Test
    fun `target switch drops queued mutation and stale error`() {
        val firstPostArrived = CountDownLatch(1)
        val releaseFirstPost = CountDownLatch(1)
        val servicePosts = AtomicInteger(0)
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
                                    "subscribe_events" ->
                                        webSocket.send("""{"type":"result","id":1,"success":true}""")
                                }
                            }
                        }
                    )
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse().setBody(stateJson())
                    path.startsWith("/api/services/media_player/") && request.method == "POST" -> {
                        servicePosts.incrementAndGet()
                        if (servicePosts.get() == 1) {
                            firstPostArrived.countDown()
                            releaseFirstPost.await(5, TimeUnit.SECONDS)
                        }
                        MockResponse().setResponseCode(500).setBody("boom")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        val c = startController(activeConfig())
        awaitState { it.connected && it.available && it.level != null }

        c.setMute(true)
        c.setMute(false)
        assertTrue(firstPostArrived.await(5, TimeUnit.SECONDS))

        config = config.copy(enabled = false)
        c.refreshConfig()
        releaseFirstPost.countDown()
        Thread.sleep(300)

        assertEquals(1, servicePosts.get())
        assertNull(c.state.value.lastError)
        assertNull(c.state.value.muted)
    }

    @Test
    fun `local preference changes preserve live stream and state`() {
        val wsRequests = AtomicInteger(0)
        val socket = AtomicReference<WebSocket?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/api/websocket" -> {
                        wsRequests.incrementAndGet()
                        MockResponse().withWebSocketUpgrade(
                            object : WebSocketListener() {
                                override fun onOpen(webSocket: WebSocket, response: Response) {
                                    socket.set(webSocket)
                                    webSocket.send("""{"type":"auth_required"}""")
                                }

                                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                    webSocket.close(1000, null)
                                }

                                override fun onMessage(webSocket: WebSocket, text: String) {
                                    val msg = json.parseToJsonElement(text).jsonObject
                                    when (msg["type"]?.jsonPrimitive?.content) {
                                        "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                                        "subscribe_events" ->
                                            webSocket.send("""{"type":"result","id":1,"success":true}""")
                                    }
                                }
                            }
                        )
                    }
                    path.startsWith("/api/states/") && request.method == "GET" ->
                        MockResponse().setBody(stateJson())
                    path == "/api/states" && request.method == "GET" ->
                        MockResponse().setBody("[${stateJson()}]")
                    path.startsWith("/api/services/media_player/") && request.method == "POST" ->
                        MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        val c = startController(activeConfig(step = 5, bridge = true))
        awaitState { it.connected && it.available && it.level != null }
        assertTrue(c.state.value.bridgeJellyfinVolume)
        assertEquals(1, wsRequests.get())

        config = config.copy(
            volumeStepPercent = 10,
            bridgeJellyfinVolume = false,
            captureVolumeKeys = true,
            showNowPlayingVolume = true
        )
        c.refreshConfig()

        assertEquals(1, wsRequests.get())
        val after = c.state.value
        assertTrue(after.connected)
        assertTrue(after.available)
        assertEquals(0.3f, after.level!!, 0.0001f)
        assertTrue(after.supportsSet && after.supportsStep && after.supportsMute)
        assertFalse(after.bridgeJellyfinVolume)
        assertFalse(c.isJellyfinBridgeActive())
        assertTrue(c.isKeyCaptureActive())
        assertTrue(c.isNowPlayingControlActive())

        socket.get()!!.send(
            """
            {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
              "entity_id":"media_player.tv","new_state":{"entity_id":"media_player.tv",
              "state":"on","attributes":{"friendly_name":"Living Room TV",
              "supported_features":1036,"volume_level":0.6,"is_volume_muted":false}}}}}
            """.trimIndent()
        )
        val updated = awaitState { it.level == 0.6f }
        assertEquals(0.6f, updated.level!!, 0.0001f)
        assertEquals(1, wsRequests.get())
    }
}
