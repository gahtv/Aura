package com.hans.aura.playback

import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.APP_NAME
import com.hans.aura.data.APP_VERSION
import com.hans.aura.data.AuthStore
import com.hans.aura.data.Session
import com.hans.aura.data.jellyfinJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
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
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Jellyfin answers every KeepAlive with a KeepAlive; the client must not answer back. */
@RunWith(RobolectricTestRunner::class)
class PlaybackRemoteKeepAliveTest {
    private val app = ApplicationProvider.getApplicationContext<AuraApp>()
    private val server = MockWebServer()
    private val fromClient = LinkedBlockingQueue<String>()
    private lateinit var remote: PlaybackRemote
    @Volatile private var serverSocket: WebSocket? = null

    @After
    fun tearDown() {
        remote.stop()
        // An open socket keeps the server's queue busy and makes shutdown fail.
        serverSocket?.close(1000, null)
        server.shutdown()
        app.container.auth.clear()
    }

    @Test
    fun serverKeepAliveIsNotAnswered() {
        val socket = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                serverSocket = webSocket
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                fromClient += text
                webSocket.send("""{"MessageType":"KeepAlive"}""")
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = Unit
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path.orEmpty().startsWith("/socket")) MockResponse().withWebSocketUpgrade(socket)
                else MockResponse()
        }
        server.start()
        val url = server.url("/").toString().trimEnd('/')
        app.container.auth.installSession(Session(url, "user", "Test", "token", "device"))
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, _, _ -> null } as Player
        remote = PlaybackRemote(app.jellyfin, player) { _, _, _, _ -> }
        remote.start()

        // The server above answers the subscription with a KeepAlive.
        assertEquals(true, fromClient.poll(5, TimeUnit.SECONDS)?.contains("SessionsStart"))
        assertNull(fromClient.poll(1, TimeUnit.SECONDS))
    }

    @Test
    fun capabilitiesPostUsesDtoAndSharedAuthHeader() {
        val capabilitiesRequests = LinkedBlockingQueue<RecordedRequest>()
        val socketRequests = LinkedBlockingQueue<RecordedRequest>()
        val socket = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                serverSocket = webSocket
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = Unit
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/socket") -> {
                        socketRequests += request
                        MockResponse().withWebSocketUpgrade(socket)
                    }
                    path == "/Sessions/Capabilities/Full" -> {
                        capabilitiesRequests += request
                        MockResponse().setResponseCode(204)
                    }
                    else -> MockResponse()
                }
            }
        }
        server.start()
        val url = server.url("/").toString().trimEnd('/')
        val session = Session(url, "user", "Test", "token-123", "device-456")
        app.container.auth.installSession(session)
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, _, _ -> null } as Player
        remote = PlaybackRemote(app.jellyfin, player) { _, _, _, _ -> }
        remote.start()

        val expectedAuth = app.container.auth.authHeader(session, session.deviceId, APP_NAME, APP_VERSION)
        val wsReq = socketRequests.poll(5, TimeUnit.SECONDS)!!
        assertEquals(expectedAuth, wsReq.getHeader("Authorization"))

        val capReq = capabilitiesRequests.poll(5, TimeUnit.SECONDS)!!
        assertEquals("POST", capReq.method)
        assertEquals(expectedAuth, capReq.getHeader("Authorization"))

        val body = jellyfinJson.decodeFromString<JsonObject>(capReq.body.readUtf8())
        assertEquals(listOf("Audio"), body["PlayableMediaTypes"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(
            listOf("Play", "Playstate", "DisplayMessage", "SetRepeatMode", "SetShuffleQueue"),
            body["SupportedCommands"]!!.jsonArray.map { it.jsonPrimitive.content }
        )
        assertEquals(true, body["SupportsMediaControl"]!!.jsonPrimitive.boolean)
        assertEquals(true, body["SupportsPersistentIdentifier"]!!.jsonPrimitive.boolean)
    }
}
