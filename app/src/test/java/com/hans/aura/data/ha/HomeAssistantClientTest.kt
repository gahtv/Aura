package com.hans.aura.data.ha

import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HomeAssistantClientTest {
    private lateinit var server: MockWebServer
    private val client = HomeAssistantClient()
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `testConnection hits api root with bearer token`() = runTest {
        server.enqueue(MockResponse().setBody("""{"message":"API running."}"""))

        val result = client.testConnection("${baseUrl()}/", "secret-token")

        assertEquals("API running.", result.getOrThrow())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/", request.path)
        assertEquals("Bearer secret-token", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Content-Type"))
    }

    @Test
    fun `testConnection rejects HTTP 200 HTML login page`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<!DOCTYPE html><html><body><form>Sign in</form></body></html>")
        )

        val result = client.testConnection(baseUrl(), "secret-token")

        assertTrue("HTML 200 must fail", result.isFailure)
    }

    @Test
    fun `testConnection rejects empty or message-less JSON bodies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message":"   "}"""))

        repeat(3) { index ->
            val result = client.testConnection(baseUrl(), "token")
            assertTrue("body #$index must fail", result.isFailure)
            server.takeRequest()
        }
    }

    @Test
    fun `listVolumeMediaPlayers filters, decodes bitmasks and sorts available on first`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                [
                  {
                    "entity_id": "media_player.full",
                    "state": "on",
                    "attributes": {
                      "friendly_name": "Living Room AVR",
                      "volume_level": 0.42,
                      "is_volume_muted": false,
                      "supported_features": 1036
                    }
                  },
                  {
                    "entity_id": "media_player.set_only",
                    "state": "off",
                    "attributes": {
                      "friendly_name": "Bedroom TV",
                      "volume_level": 0.2,
                      "is_volume_muted": true,
                      "supported_features": 4
                    }
                  },
                  {
                    "entity_id": "media_player.step_only",
                    "state": "on",
                    "attributes": {
                      "friendly_name": "Alpha Soundbar",
                      "supported_features": 1024
                    }
                  },
                  {
                    "entity_id": "media_player.missing_level",
                    "state": "idle",
                    "attributes": {
                      "friendly_name": "Kitchen Speaker",
                      "supported_features": 4
                    }
                  },
                  {
                    "entity_id": "media_player.unavailable",
                    "state": "unavailable",
                    "attributes": {
                      "friendly_name": "Old Receiver",
                      "volume_level": 0.1,
                      "supported_features": 12
                    }
                  },
                  {
                    "entity_id": "media_player.no_volume",
                    "state": "on",
                    "attributes": {
                      "friendly_name": "Plain Speaker",
                      "supported_features": 0
                    }
                  },
                  {
                    "entity_id": "switch.kitchen",
                    "state": "on",
                    "attributes": {
                      "friendly_name": "Kitchen Switch",
                      "supported_features": 4
                    }
                  }
                ]
                """.trimIndent()
            )
        )

        val players = client.listVolumeMediaPlayers(baseUrl(), "token").getOrThrow()

        assertEquals(
            listOf(
                "media_player.step_only",
                "media_player.full",
                "media_player.set_only",
                "media_player.missing_level",
                "media_player.unavailable"
            ),
            players.map { it.entityId }
        )

        val full = players.first { it.entityId == "media_player.full" }
        assertTrue(full.supportsSet)
        assertTrue(full.supportsMute)
        assertTrue(full.supportsStep)
        assertTrue(full.supportsAnyVolume)
        assertTrue(full.isAvailable)
        assertEquals(0.42f, full.volumeLevel!!, 0.0001f)
        assertEquals(false, full.isVolumeMuted)
        assertEquals("Living Room AVR", full.friendlyName)

        val setOnly = players.first { it.entityId == "media_player.set_only" }
        assertTrue(setOnly.supportsSet)
        assertFalse(setOnly.supportsStep)
        assertFalse(setOnly.supportsMute)

        val stepOnly = players.first { it.entityId == "media_player.step_only" }
        assertFalse(stepOnly.supportsSet)
        assertTrue(stepOnly.supportsStep)
        assertFalse(stepOnly.supportsMute)
        assertNull(stepOnly.volumeLevel)

        val missingLevel = players.first { it.entityId == "media_player.missing_level" }
        assertTrue(missingLevel.supportsSet)
        assertNull(missingLevel.volumeLevel)
        assertNull(missingLevel.isVolumeMuted)

        val unavailable = players.first { it.entityId == "media_player.unavailable" }
        assertFalse(unavailable.isAvailable)
        assertTrue(unavailable.supportsSet && unavailable.supportsMute)

        val request = server.takeRequest()
        assertEquals("/api/states", request.path)
        assertEquals("Bearer token", request.getHeader("Authorization"))
    }

    @Test
    fun `getEntityState fetches one entity`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "entity_id": "media_player.tv",
                  "state": "playing",
                  "attributes": {
                    "friendly_name": "TV",
                    "volume_level": 0.75,
                    "is_volume_muted": false,
                    "supported_features": 1028
                  }
                }
                """.trimIndent()
            )
        )

        val info = client.getEntityState(baseUrl(), "tok", "media_player.tv").getOrThrow()

        assertEquals("media_player.tv", info.entityId)
        assertEquals("TV", info.friendlyName)
        assertEquals("playing", info.state)
        assertEquals(0.75f, info.volumeLevel!!, 0.0001f)
        assertTrue(info.supportsSet)
        assertTrue(info.supportsStep)
        assertFalse(info.supportsMute)
        val request = server.takeRequest()
        assertEquals("/api/states/media_player.tv", request.path)
    }

    @Test
    fun `setVolume posts volume_set payload`() = runTest {
        server.enqueue(MockResponse().setBody("[]"))

        val result = client.setVolume(baseUrl(), "tok", "media_player.tv", 1.4f)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/services/media_player/volume_set", request.path)
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("media_player.tv", body["entity_id"]!!.jsonPrimitive.content)
        assertEquals(1f, body["volume_level"]!!.jsonPrimitive.content.toFloat(), 0.0001f)
    }

    @Test
    fun `volumeStep posts volume_up and volume_down`() = runTest {
        server.enqueue(MockResponse().setBody("[]"))
        server.enqueue(MockResponse().setBody("[]"))

        assertTrue(client.volumeStep(baseUrl(), "tok", "media_player.tv", up = true).isSuccess)
        assertTrue(client.volumeStep(baseUrl(), "tok", "media_player.tv", up = false).isSuccess)

        val up = server.takeRequest()
        assertEquals("/api/services/media_player/volume_up", up.path)
        assertEquals("media_player.tv", json.parseToJsonElement(up.body.readUtf8()).jsonObject["entity_id"]!!.jsonPrimitive.content)

        val down = server.takeRequest()
        assertEquals("/api/services/media_player/volume_down", down.path)
    }

    @Test
    fun `setMute posts volume_mute payload`() = runTest {
        server.enqueue(MockResponse().setBody("[]"))

        assertTrue(client.setMute(baseUrl(), "tok", "media_player.tv", true).isSuccess)

        val request = server.takeRequest()
        assertEquals("/api/services/media_player/volume_mute", request.path)
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("media_player.tv", body["entity_id"]!!.jsonPrimitive.content)
        assertEquals("true", body["is_volume_muted"]!!.jsonPrimitive.content)
    }

    @Test
    fun `non-success responses become failures`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        server.enqueue(MockResponse().setBody("not-json"))

        val unauthorized = client.testConnection(baseUrl(), "bad")
        assertTrue(unauthorized.isFailure)
        assertTrue(unauthorized.exceptionOrNull()!!.message!!.contains("401"))

        val serverError = client.setVolume(baseUrl(), "tok", "media_player.tv", 0.5f)
        assertTrue(serverError.isFailure)
        assertTrue(serverError.exceptionOrNull()!!.message!!.contains("500"))

        val malformed = client.getEntityState(baseUrl(), "tok", "media_player.tv")
        assertTrue(malformed.isFailure)
    }

    @Test
    fun `normalizeBaseUrl adds scheme and strips trailing slashes`() {
        assertEquals("http://ha.local:8123", HomeAssistantClient.normalizeBaseUrl(" ha.local:8123/// "))
        assertEquals("https://ha.example.com", HomeAssistantClient.normalizeBaseUrl("https://ha.example.com/"))
        assertEquals("", HomeAssistantClient.normalizeBaseUrl("   "))
        assertEquals("", HomeAssistantClient.normalizeBaseUrl("http://bad host"))
        assertEquals("", HomeAssistantClient.normalizeBaseUrl("http://[invalid"))
        assertEquals("", HomeAssistantClient.normalizeBaseUrl("https://"))
        assertEquals("ws://ha.local:8123", HomeAssistantClient.toWebSocketUrl("http://ha.local:8123/"))
        assertEquals("wss://ha.example.com", HomeAssistantClient.toWebSocketUrl("https://ha.example.com"))
        assertEquals("ws://ha.local:8123", HomeAssistantClient.toWebSocketUrl("ws://ha.local:8123/"))
        assertEquals("", HomeAssistantClient.toWebSocketUrl("ws://[invalid"))
    }

    @Test
    fun `malformed URLs fail without throwing from REST calls or stream open`() = runTest {
        val errors = AtomicReference<String>()
        val handle = client.openStateStream(
            baseUrl = "http://[invalid",
            token = "token",
            entityId = "media_player.tv",
            onConnected = {},
            onUpdate = {},
            onError = { errors.set(it) }
        )
        handle.close()
        assertEquals("Invalid Home Assistant URL", errors.get())

        val result = client.testConnection("http://[invalid", "token")
        assertTrue(result.isFailure)
        assertTrue(client.listVolumeMediaPlayers("http://[invalid", "token").isFailure)
        assertTrue(client.setVolume("http://[invalid", "token", "media_player.tv", 0.5f).isFailure)
    }

    @Test
    fun `postService rejects 302 redirects without following them`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", server.url("/login").toString())
        )
        server.enqueue(MockResponse().setBody("[]"))

        val result = client.setVolume(baseUrl(), "tok", "media_player.tv", 0.5f)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("302"))
        assertEquals("/api/services/media_player/volume_set", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `postService rejects 200 HTML login pages`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<!DOCTYPE html><html><body>Sign in</body></html>")
        )

        val result = client.setVolume(baseUrl(), "tok", "media_player.tv", 0.5f)

        assertTrue(result.isFailure)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `openStateStream reports auth_invalid without reconnecting in a loop`() {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = json.parseToJsonElement(text).jsonObject
                    if (msg["type"]?.jsonPrimitive?.content == "auth") {
                        webSocket.send("""{"type":"auth_invalid","message":"bad token"}""")
                    }
                }
            })
        )
        val errorLatch = CountDownLatch(1)
        val errors = AtomicReference<String>()
        val connected = AtomicInteger(0)
        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "bad-token",
            entityId = "media_player.tv",
            onConnected = { if (it) connected.incrementAndGet() },
            onUpdate = {},
            onError = {
                errors.set(it)
                errorLatch.countDown()
            }
        )
        try {
            assertTrue(errorLatch.await(5, TimeUnit.SECONDS))
            assertEquals("bad token", errors.get())
            // Longer than the 2 s initial reconnect backoff: auth failure is permanent.
            Thread.sleep(2_400)
            assertEquals(1, server.requestCount)
            assertEquals(0, connected.get())
        } finally {
            handle.close()
        }
    }

    @Test
    fun `openStateStream waits for subscribe_events result ack before connected`() {
        val socket = AtomicReference<WebSocket?>()
        val subscribed = CountDownLatch(1)
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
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
                        "subscribe_events" -> {
                            assertEquals("1", msg["id"]?.jsonPrimitive?.content)
                            subscribed.countDown()
                        }
                    }
                }
            })
        )
        val connected = AtomicInteger(0)
        val errors = AtomicReference<String>()
        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "good-token",
            entityId = "media_player.tv",
            onConnected = { if (it) connected.incrementAndGet() },
            onUpdate = {},
            onError = { errors.set(it) }
        )
        try {
            assertTrue("subscribe was not sent", subscribed.await(5, TimeUnit.SECONDS))
            Thread.sleep(150)
            assertEquals("must not connect before result ack", 0, connected.get())

            socket.get()!!.send("""{"type":"result","id":1,"success":true}""")
            val deadline = System.currentTimeMillis() + 5_000L
            while (connected.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertEquals(1, connected.get())
            assertNull(errors.get())

            socket.get()!!.send("""{"type":"result","id":1,"success":false}""")
            val errorDeadline = System.currentTimeMillis() + 5_000L
            while (errors.get() == null && System.currentTimeMillis() < errorDeadline) {
                Thread.sleep(10)
            }
            assertTrue(errors.get() != null)
        } finally {
            handle.close()
        }
    }

    @Test
    fun `openStateStream authenticates subscribes and streams matching entity updates`() {
        val serverListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"type":"auth_required","ha_version":"2026.1"}""")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = json.parseToJsonElement(text).jsonObject
                when (msg["type"]?.jsonPrimitive?.content) {
                    "auth" -> {
                        if (msg["access_token"]?.jsonPrimitive?.content == "good-token") {
                            webSocket.send("""{"type":"auth_ok","ha_version":"2026.1"}""")
                        } else {
                            webSocket.send("""{"type":"auth_invalid","message":"bad token"}""")
                        }
                    }
                    "subscribe_events" -> {
                        assertEquals("1", msg["id"]?.jsonPrimitive?.content)
                        assertEquals("state_changed", msg["event_type"]?.jsonPrimitive?.content)
                        webSocket.send("""{"type":"result","id":1,"success":true}""")
                        webSocket.send(
                            """
                            {
                              "type": "event",
                              "id": 1,
                              "event": {
                                "event_type": "state_changed",
                                "data": {
                                  "entity_id": "media_player.other",
                                  "new_state": {
                                    "entity_id": "media_player.other",
                                    "state": "on",
                                    "attributes": {
                                      "friendly_name": "Other",
                                      "volume_level": 0.1,
                                      "supported_features": 4
                                    }
                                  }
                                }
                              }
                            }
                            """.trimIndent()
                        )
                        webSocket.send(
                            """
                            {
                              "type": "event",
                              "id": 1,
                              "event": {
                                "event_type": "state_changed",
                                "data": {
                                  "entity_id": "media_player.tv",
                                  "new_state": {
                                    "entity_id": "media_player.tv",
                                    "state": "on",
                                    "attributes": {
                                      "friendly_name": "Living Room TV",
                                      "volume_level": 0.65,
                                      "is_volume_muted": true,
                                      "supported_features": 1036
                                    }
                                  }
                                }
                              }
                            }
                            """.trimIndent()
                        )
                    }
                }
            }
        }
        server.enqueue(MockResponse().withWebSocketUpgrade(serverListener))

        val connectedLatch = CountDownLatch(1)
        val updateLatch = CountDownLatch(1)
        val update = AtomicReference<HaMediaPlayerInfo>()
        val errors = AtomicReference<String>()

        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "good-token",
            entityId = "media_player.tv",
            onConnected = { if (it) connectedLatch.countDown() },
            onUpdate = {
                update.set(it)
                updateLatch.countDown()
            },
            onError = { errors.set(it) }
        )
        try {
            assertTrue("stream never connected", connectedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("state update never arrived", updateLatch.await(5, TimeUnit.SECONDS))
            val info = update.get()
            assertEquals("media_player.tv", info.entityId)
            assertEquals("Living Room TV", info.friendlyName)
            assertEquals(0.65f, info.volumeLevel!!, 0.0001f)
            assertEquals(true, info.isVolumeMuted)
            assertTrue(info.supportsSet && info.supportsMute && info.supportsStep)
            assertNull("no transport error expected", errors.get())
        } finally {
            handle.close()
        }
    }

    @Test
    fun `openStateStream does not follow redirects or leak the token`() {
        val target = MockWebServer()
        val targetAuthFrames = AtomicInteger(0)
        target.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("\"type\":\"auth\"")) targetAuthFrames.incrementAndGet()
                }
            })
        )
        target.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", target.url("/api/websocket").toString())
            )
            val errorLatch = CountDownLatch(1)
            val errors = AtomicReference<String>()
            val handle = client.openStateStream(
                baseUrl = baseUrl(),
                token = "secret-token",
                entityId = "media_player.tv",
                onConnected = {},
                onUpdate = {},
                onError = {
                    errors.set(it)
                    errorLatch.countDown()
                }
            )
            try {
                assertTrue("redirect must fail the handshake", errorLatch.await(5, TimeUnit.SECONDS))
                Thread.sleep(150)
                assertEquals("redirect target must not be contacted", 0, target.requestCount)
                assertEquals("no auth frame may be sent to a redirect", 0, targetAuthFrames.get())
                assertEquals("/api/websocket", server.takeRequest(1, TimeUnit.SECONDS)?.path)
            } finally {
                handle.close()
            }
        } finally {
            target.shutdown()
        }
    }

    @Test
    fun `openStateStream fast-failing attempts keep retrying`() {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503)

            override fun peek(): MockResponse = MockResponse().setResponseCode(503)
        }
        // A direct executor makes OkHttp invoke onFailure synchronously inside
        // newWebSocket(), reproducing the fast-fail reconnect race.
        val directExecutor = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                command.run()
            }

            override fun shutdown() = Unit

            override fun shutdownNow(): List<Runnable> = emptyList()

            override fun isShutdown(): Boolean = false

            override fun isTerminated(): Boolean = false

            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
        }
        val directClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher(directExecutor as ExecutorService))
            .build()
        val errors = AtomicInteger(0)
        val stream = HomeAssistantStateStream(
            httpClient = directClient,
            wsBase = HomeAssistantClient.toWebSocketUrl(baseUrl()),
            token = "token",
            entityId = "media_player.tv",
            onConnected = {},
            onUpdate = {},
            onError = { errors.incrementAndGet() },
            initialBackoffMs = 20L,
            maxBackoffMs = 40L
        )
        try {
            val deadline = System.currentTimeMillis() + 3_000L
            // The server counts a request before the client sees it fail, so wait for both.
            while ((server.requestCount < 4 || errors.get() < 4) && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue(
                "retries must continue after a fast failure, requests=${server.requestCount}",
                server.requestCount >= 4
            )
            assertTrue("failures should surface", errors.get() >= 4)
        } finally {
            stream.close()
        }
    }

    @Test
    fun `openStateStream ignores callbacks from a stale socket`() {
        val serverSocket = AtomicReference<WebSocket?>()
        val connectedLatch = CountDownLatch(1)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/api/websocket") return MockResponse().setResponseCode(404)
                return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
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
                            "subscribe_events" ->
                                webSocket.send("""{"type":"result","id":1,"success":true}""")
                        }
                    }
                })
            }

            override fun peek(): MockResponse = MockResponse().setResponseCode(404)
        }
        val errors = AtomicInteger(0)
        val connectedDrops = AtomicInteger(0)
        val updates = java.util.Collections.synchronizedList(mutableListOf<Float?>())
        val updateLatch = CountDownLatch(1)
        val stream = HomeAssistantStateStream(
            httpClient = OkHttpClient(),
            wsBase = HomeAssistantClient.toWebSocketUrl(baseUrl()),
            token = "good-token",
            entityId = "media_player.tv",
            onConnected = { connected ->
                if (connected) connectedLatch.countDown() else connectedDrops.incrementAndGet()
            },
            onUpdate = {
                updates.add(it.volumeLevel)
                updateLatch.countDown()
            },
            onError = { errors.incrementAndGet() }
        )
        try {
            assertTrue("stream never connected", connectedLatch.await(5, TimeUnit.SECONDS))

            val listenerField = HomeAssistantStateStream::class.java
                .getDeclaredField("activeListener")
            listenerField.isAccessible = true
            val listener = listenerField.get(stream) as WebSocketListener
            val staleSocket = Proxy.newProxyInstance(
                WebSocket::class.java.classLoader,
                arrayOf(WebSocket::class.java)
            ) { _, method, _ ->
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Long.TYPE -> 0L
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            } as WebSocket
            val response = Response.Builder()
                .request(Request.Builder().url(baseUrl()).build())
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(staleSocket, response)
            listener.onMessage(
                staleSocket,
                """
                {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
                  "entity_id":"media_player.tv","new_state":{"entity_id":"media_player.tv",
                  "state":"on","attributes":{"friendly_name":"Stale","supported_features":4,
                  "volume_level":0.1,"is_volume_muted":false}}}}}
                """.trimIndent()
            )
            listener.onClosing(staleSocket, 1000, "stale")
            listener.onClosed(staleSocket, 1000, "stale")
            listener.onFailure(staleSocket, IOException("stale"), null)

            serverSocket.get()!!.send(
                """
                {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
                  "entity_id":"media_player.tv","new_state":{"entity_id":"media_player.tv",
                  "state":"on","attributes":{"friendly_name":"Fresh","supported_features":4,
                  "volume_level":0.9,"is_volume_muted":false}}}}}
                """.trimIndent()
            )
            assertTrue("fresh update never arrived", updateLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertEquals(listOf(0.9f), updates.toList())
            assertEquals("stale callbacks must not surface errors", 0, errors.get())
            assertEquals("stale callbacks must not disconnect", 0, connectedDrops.get())
        } finally {
            stream.close()
        }
    }

    @Test
    fun `openStateStream closes and reconnects when subscribe result fails`() {
        val closedLatch = CountDownLatch(1)
        val errorLatch = CountDownLatch(1)
        val errors = AtomicReference<String>()
        val connected = AtomicInteger(0)
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"auth_required"}""")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    closedLatch.countDown()
                    webSocket.close(1000, null)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val msg = json.parseToJsonElement(text).jsonObject
                    when (msg["type"]?.jsonPrimitive?.content) {
                        "auth" -> webSocket.send("""{"type":"auth_ok"}""")
                        "subscribe_events" ->
                            webSocket.send("""{"type":"result","id":1,"success":false}""")
                    }
                }
            })
        )
        server.enqueue(MockResponse().setResponseCode(503))
        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "good-token",
            entityId = "media_player.tv",
            onConnected = { if (it) connected.incrementAndGet() },
            onUpdate = {},
            onError = {
                errors.set(it)
                errorLatch.countDown()
            }
        )
        try {
            assertTrue("subscribe failure must surface", errorLatch.await(5, TimeUnit.SECONDS))
            assertTrue("subscribe failure must close the socket", closedLatch.await(5, TimeUnit.SECONDS))
            assertEquals(0, connected.get())
            val deadline = System.currentTimeMillis() + 5_000L
            while (server.requestCount < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue(
                "subscribe failure should schedule a reconnect, requests=${server.requestCount}",
                server.requestCount >= 2
            )
            assertEquals(0, connected.get())
        } finally {
            handle.close()
        }
    }

    @Test
    fun `openStateStream reports entity removal only for its entity`() {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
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
                            webSocket.send("""{"type":"result","id":1,"success":true}""")
                            webSocket.send(
                                """
                                {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
                                  "entity_id":"media_player.other","new_state":null}}}
                                """.trimIndent()
                            )
                            webSocket.send(
                                """
                                {"type":"event","id":1,"event":{"event_type":"state_changed","data":{
                                  "entity_id":"media_player.tv","new_state":null}}}
                                """.trimIndent()
                            )
                        }
                    }
                }
            })
        )
        val removedLatch = CountDownLatch(1)
        val removedCount = AtomicInteger(0)
        val updates = AtomicInteger(0)
        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "good-token",
            entityId = "media_player.tv",
            onConnected = {},
            onUpdate = { updates.incrementAndGet() },
            onError = {},
            onEntityRemoved = {
                removedCount.incrementAndGet()
                removedLatch.countDown()
            }
        )
        try {
            assertTrue("entity removal was not reported", removedLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertEquals(1, removedCount.get())
            assertEquals(0, updates.get())
        } finally {
            handle.close()
        }
    }

    @Test
    fun `openStateStream treats unauthorized subscribe error as permanent failure`() {
        val errorLatch = CountDownLatch(1)
        val errors = AtomicReference<String?>(null)
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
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
                        "subscribe_events" -> webSocket.send(
                            """{"id":1,"type":"result","success":false,"error":{"code":"unauthorized","message":"Unauthorized"}}"""
                        )
                    }
                }
            })
        )
        val handle = client.openStateStream(
            baseUrl = baseUrl(),
            token = "limited-token",
            entityId = "media_player.tv",
            onConnected = {},
            onUpdate = {},
            onError = {
                errors.set(it)
                errorLatch.countDown()
            }
        )
        try {
            assertTrue("unauthorized subscribe error must surface", errorLatch.await(5, TimeUnit.SECONDS))
            Thread.sleep(250)
            assertEquals("Unauthorized", errors.get())
            assertFalse("permanent subscribe error must mark handle dead", handle.isAlive)
            assertEquals("permanent subscribe error must not reconnect", 1, server.requestCount)
        } finally {
            handle.close()
        }
    }
}
