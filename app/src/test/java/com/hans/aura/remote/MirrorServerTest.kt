package com.hans.aura.remote

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.DeviceNames
import java.net.ConnectException
import java.net.Socket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MirrorServerTest {
    private val deviceName = "Living \"Room\" TV"
    private lateinit var deviceNames: DeviceNames

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_NAME, deviceName)
        deviceNames = DeviceNames()
        MirrorServer.init(context, deviceNames)
        MirrorServer.answerPairing(false)
        MirrorServer.unpair()
        MirrorServer.start()
        awaitListening()
    }

    @Test
    fun stalledHalfSentClientDoesNotBlockHealthAndIsEventuallyClosed() {
        Socket("127.0.0.1", 8099).use { socket ->
            socket.getOutputStream().write("GET /health HTTP/1.0\r\nX-Stalled: half".toByteArray())
            socket.getOutputStream().flush()
            // Give the accept loop time to enter the incomplete header read.
            Thread.sleep(100)
            val healthy = httpRequest("GET", "/health")
            assertEquals("HTTP/1.1 200 OK", statusLine(healthy))
            assertEquals("ok", body(healthy))
            assertNoStore(healthy)
            socket.soTimeout = 5_000
            assertEquals(-1, socket.getInputStream().read())
        }
    }

    @Test
    fun unauthenticatedRequestsAreRejectedBeforePairing() {
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("text/plain", header(health, "content-type"))
        assertEquals("ok", body(health))
        assertNoStore(health)

        val state = httpRequest("GET", "/state")
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(state))
        assertEquals("""{"error":"unauthorized"}""", body(state))
        assertNoStore(state)

        val control = httpRequest("POST", "/control?action=pause")
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(control))
        assertEquals("""{"error":"unauthorized"}""", body(control))
        assertNoStore(control)

        val smart = httpRequest("GET", "/smart-playlists")
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(smart))
        assertEquals("""{"error":"unauthorized"}""", body(smart))
        assertNoStore(smart)

        val unknown = httpRequest("GET", "/does-not-exist")
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(unknown))
        assertEquals("""{"error":"unauthorized"}""", body(unknown))
        assertNoStore(unknown)
    }

    @Test
    fun pairingFlowKeepsServerResponsiveAndIssuesUsableToken() {
        Socket("127.0.0.1", 8099).use { pairing ->
            startPairing(pairing, "Test")
            Thread.sleep(2_200)
            val healthy = httpRequest("GET", "/health")
            assertEquals("HTTP/1.1 200 OK", statusLine(healthy))
            assertEquals("ok", body(healthy))

            MirrorServer.answerPairing(true)
            val response = readResponse(pairing)
            assertEquals("HTTP/1.1 200 OK", statusLine(response))
            assertEquals("application/json", header(response, "content-type"))
            assertNoStore(response)
            val pairBody = Json.parseToJsonElement(body(response)).jsonObject
            val token = pairBody.getValue("token").jsonPrimitive.content
            assertTrue(token.isNotBlank())
            assertEquals(deviceName, pairBody.getValue("device").jsonPrimitive.content)
            assertTrue(MirrorServer.isPaired())

            val state = httpRequest("GET", "/state", token = token)
            assertEquals("HTTP/1.1 200 OK", statusLine(state))
            assertNoStore(state)
            val stateBody = Json.parseToJsonElement(body(state)).jsonObject
            assertEquals(deviceName, stateBody.getValue("deviceName").jsonPrimitive.content)
            assertEquals("home", stateBody.getValue("screen").jsonPrimitive.content)

            // Paired, but no feed yet (the app container has not started): the route answers 503.
            val feed = MirrorServer.smartPlaylists
            MirrorServer.smartPlaylists = null
            val smart = try {
                httpRequest("GET", "/smart-playlists", token = token)
            } finally {
                MirrorServer.smartPlaylists = feed
            }
            assertEquals("HTTP/1.1 503 Service Unavailable", statusLine(smart))
            assertNoStore(smart)

            val unknown = httpRequest("GET", "/unknown", token = token)
            assertEquals("HTTP/1.1 404 Not Found", statusLine(unknown))
            assertNoStore(unknown)

            val wrongToken = httpRequest("POST", "/control?action=pause", token = "wrong")
            assertEquals("HTTP/1.1 401 Unauthorized", statusLine(wrongToken))
            assertEquals("""{"error":"unauthorized"}""", body(wrongToken))
            assertNoStore(wrongToken)

            val missingToken = httpRequest("POST", "/control?action=pause")
            assertEquals("HTTP/1.1 401 Unauthorized", statusLine(missingToken))
            assertEquals("""{"error":"unauthorized"}""", body(missingToken))
        }
        assertEquals(deviceName, deviceNames.get())
    }

    @Test
    fun deniedPairingReturnsForbidden() {
        Socket("127.0.0.1", 8099).use { pairing ->
            startPairing(pairing, "Test")
            MirrorServer.answerPairing(false)
            val response = readResponse(pairing)
            assertEquals("HTTP/1.1 403 Forbidden", statusLine(response))
            assertEquals("""{"error":"denied"}""", body(response))
            assertNoStore(response)
        }
        assertFalse(MirrorServer.isPaired())
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(httpRequest("GET", "/state")))
    }

    @Test
    fun malformedAndEmptyRequestsDoNotCrashServerOrBlockHealth() {
        Socket("127.0.0.1", 8099).use { malformed ->
            malformed.soTimeout = 5_000
            malformed.getOutputStream().write("NOT A REQUEST\r\n\r\n".toByteArray())
            malformed.getOutputStream().flush()
            malformed.shutdownOutput()
            val response = malformed.getInputStream().bufferedReader().readText()
            // Ktor's Netty parser rejects malformed requests with 400.
            assertTrue(
                response,
                response.startsWith("HTTP/1.0 400 Bad Request") ||
                    response.startsWith("HTTP/1.1 400 Bad Request")
            )
        }
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("ok", body(health))

        Socket("127.0.0.1", 8099).use { empty ->
            empty.shutdownOutput()
            empty.soTimeout = 750
            assertEquals(-1, empty.getInputStream().read())
        }
        val afterEmpty = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(afterEmpty))
        assertEquals("ok", body(afterEmpty))
    }

    @Test
    fun oversizedUnterminatedHeadersAreRejectedQuicklyWithoutBlockingHealth() {
        val started = System.nanoTime()
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val request = "GET /health HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "X-Huge: " + "a".repeat(20_000)
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            val response = socket.getInputStream().bufferedReader().readText()
            assertTrue(
                response,
                response.startsWith("HTTP/1.0 400 Bad Request") ||
                    response.startsWith("HTTP/1.1 400 Bad Request")
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("Oversized header took ${elapsedMs}ms", elapsedMs < 2_000)
        }
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("ok", body(health))
        assertNoStore(health)
    }

    @Test
    fun aggregateHeadersOverLimitAreRejectedBeforeAuth() {
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val request = buildString {
                append("GET /state HTTP/1.1\r\nHost: 127.0.0.1:8099\r\n")
                repeat(220) { i ->
                    append("X-Pad-${i.toString().padStart(3, '0')}: ${"a".repeat(40)}\r\n")
                }
                append("\r\n")
            }
            assertTrue("Header total must exceed limit", request.length > 10_000)
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            val response = socket.getInputStream().bufferedReader().readText()
            assertTrue(
                response,
                response.startsWith("HTTP/1.1 431") ||
                    response.startsWith("HTTP/1.1 400") ||
                    response.startsWith("HTTP/1.0 400")
            )
        }
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("ok", body(health))
        assertNoStore(health)
    }

    @Test
    fun idleIncompleteRequestClosesSocketWithinReadTimeout() {
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 4_000
            socket.getOutputStream().write(
                "GET /health HTTP/1.1\r\nHost: 127.0.0.1:8099\r\nX-Half: ".toByteArray()
            )
            socket.getOutputStream().flush()
            val started = System.nanoTime()
            val input = socket.getInputStream()
            while (input.read() != -1) {
                // Drain any 408 response before the server closes the socket.
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("Stalled socket closed in ${elapsedMs}ms", elapsedMs < 4_000)
        }
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("ok", body(health))
    }

    @Test
    fun oversizedRequestBodyIsRejectedWith413BeforePairing() {
        val bodyPayload = "x".repeat(8_192)
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val request = "POST /pair/request?name=BodyFlood HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "Content-Length: ${bodyPayload.length}\r\n" +
                "Connection: close\r\n\r\n" +
                bodyPayload
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            val response = socket.getInputStream().bufferedReader().readText()
            assertTrue(response, statusLine(response).startsWith("HTTP/1.1 413"))
            assertNoStore(response)
        }
        assertNull("Oversized body must not trigger pairing prompt", MirrorServer.pairing.value)
        val health = httpRequest("GET", "/health")
        assertEquals("HTTP/1.1 200 OK", statusLine(health))
        assertEquals("ok", body(health))
    }

    @Test
    fun oversizedChunkedBodyIsRejectedWith413BeforePairing() {
        val chunk = "y".repeat(3_000)
        val chunkHex = chunk.length.toString(16)
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val request = "POST /pair/request?name=ChunkFlood HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Connection: close\r\n\r\n" +
                "$chunkHex\r\n$chunk\r\n$chunkHex\r\n$chunk\r\n0\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            val response = socket.getInputStream().bufferedReader().readText()
            assertTrue(response, statusLine(response).startsWith("HTTP/1.1 413"))
            assertNoStore(response)
        }
        assertNull("Oversized chunked body must not trigger pairing prompt", MirrorServer.pairing.value)
    }

    @Test
    fun pipelinedHealthFlushesImmediatelyWhilePairingWaitsOnSameSocket() {
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val pipelined = "GET /health HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "Connection: keep-alive\r\n\r\n" +
                "POST /pair/request?name=Pipelined HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().write(pipelined.toByteArray())
            socket.getOutputStream().flush()

            // First response (/health) must flush immediately while /pair/request is still pending.
            val reader = socket.getInputStream().bufferedReader()
            val firstStatus = reader.readLine()
            assertEquals("HTTP/1.1 200 OK", firstStatus)
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toInt()
                }
            }
            val firstBody = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(firstBody, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            assertEquals("ok", String(firstBody))

            // Pairing prompt must still be alive past the 2 s read timeout, then succeed on Allow.
            val deadline = System.nanoTime() + 5_000_000_000L
            while (MirrorServer.pairing.value == null) {
                assertTrue("Pairing prompt not shown", System.nanoTime() < deadline)
                Thread.yield()
            }
            Thread.sleep(2_300)
            assertNotNull("Pairing prompt should stay alive past read timeout", MirrorServer.pairing.value)
            MirrorServer.answerPairing(true)

            val secondResponse = reader.readText()
            assertTrue(secondResponse, statusLine(secondResponse).startsWith("HTTP/1.1 200"))
            assertTrue(secondResponse, body(secondResponse).contains("\"token\""))
        }
    }

    @Test
    fun multiChunkRequestsPreserveKeepAliveConnectionReuse() {
        val token = pairWithClient("ChunkReuse")
        Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val reader = socket.getInputStream().bufferedReader()

            val first = "POST /navigate?screen=home HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "X-Aura-Token: $token\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "Connection: keep-alive\r\n\r\n" +
                "2\r\nab\r\n2\r\ncd\r\n0\r\n\r\n"
            out.write(first.toByteArray())
            out.flush()

            assertTrue(reader.readLine().startsWith("HTTP/1.1 204"))
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }

            val second = "POST /navigate?screen=queue HTTP/1.1\r\n" +
                "Host: 127.0.0.1:8099\r\n" +
                "X-Aura-Token: $token\r\n" +
                "Content-Length: 4\r\n" +
                "Connection: close\r\n\r\n" +
                "test"
            out.write(second.toByteArray())
            out.flush()

            val secondResponse = reader.readText()
            assertTrue(secondResponse, statusLine(secondResponse).startsWith("HTTP/1.1 204"))
            assertNoStore(secondResponse)
        }
    }

    @Test
    fun percentEncodedPathsPreserveAuthAndRouteMatching() {
        val encodedHealth = httpRequest("GET", "/%68ealth")
        assertEquals("HTTP/1.1 200 OK", statusLine(encodedHealth))
        assertEquals("ok", body(encodedHealth))
        assertNoStore(encodedHealth)

        val unauthState = httpRequest("GET", "/%73tate")
        assertEquals("HTTP/1.1 401 Unauthorized", statusLine(unauthState))

        val token = pairWithClient("EncodedClient")
        val authState = httpRequest("GET", "/%73tate", token = token)
        assertEquals("HTTP/1.1 200 OK", statusLine(authState))
        assertTrue(body(authState).contains("\"deviceName\""))
        assertNoStore(authState)
    }

    private fun awaitListening() {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (true) {
            try {
                Socket("127.0.0.1", 8099).use { it.shutdownOutput() }
                return
            } catch (e: ConnectException) {
                if (System.nanoTime() >= deadline) throw e
                Thread.sleep(10)
            }
        }
    }

    private fun startPairing(socket: Socket, name: String) {
        val request = "POST /pair/request?name=$name HTTP/1.1\r\n" +
            "Host: 127.0.0.1:8099\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(request.toByteArray())
        socket.getOutputStream().flush()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (MirrorServer.pairing.value == null) {
            assertTrue("Pairing prompt not shown", System.nanoTime() < deadline)
            Thread.yield()
        }
    }

    @Test
    fun `no content responses stay empty even when client accepts gzip`() {
        val token = pairWithClient("GzipClient")
        val response = httpRequest(
            method = "POST",
            target = "/navigate?screen=home",
            token = token,
            extraHeaders = listOf("Accept-Encoding: gzip")
        )
        assertTrue(statusLine(response).startsWith("HTTP/1.1 204"))
        assertNoStore(response)
        assertEquals("", body(response))
        assertEquals(null, header(response, "content-encoding"))
        assertEquals(null, header(response, "transfer-encoding"))
    }

    private fun pairWithClient(name: String): String {
        val socket = Socket("127.0.0.1", 8099)
        socket.use {
            startPairing(it, name)
            MirrorServer.answerPairing(true)
            val response = readResponse(it)
            assertTrue(statusLine(response).startsWith("HTTP/1.1 200"))
            return Regex(""""token"\s*:\s*"([^"]+)"""").find(body(response))!!.groupValues[1]
        }
    }

    private fun httpRequest(
        method: String,
        target: String,
        token: String? = null,
        extraHeaders: List<String> = emptyList()
    ): String {
        val request = buildString {
            append("$method $target HTTP/1.1\r\nHost: 127.0.0.1:8099\r\nConnection: close\r\n")
            if (token != null) append("X-Aura-Token: $token\r\n")
            extraHeaders.forEach { append("$it\r\n") }
            append("\r\n")
        }
        return Socket("127.0.0.1", 8099).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            socket.getInputStream().bufferedReader().readText()
        }
    }

    private fun readResponse(socket: Socket): String {
        socket.soTimeout = 5_000
        return socket.getInputStream().bufferedReader().readText()
    }

    private fun statusLine(response: String): String =
        response.substringBefore("\r\n").trimEnd()

    private fun header(response: String, name: String): String? =
        response.substringBefore("\r\n\r\n")
            .split("\r\n")
            .drop(1)
            .firstOrNull { it.substringBefore(':').equals(name, ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()

    private fun body(response: String): String = response.substringAfter("\r\n\r\n")

    private fun assertNoStore(response: String) {
        assertEquals("no-store", header(response, "cache-control"))
    }
}
