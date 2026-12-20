package com.hans.aura.playback

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.Prefs
import com.hans.aura.data.ResumePointStore
import com.hans.aura.data.Session
import com.hans.aura.util.AuraTag
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackReporterTest {
    @Test
    fun `playing and paused ticks only snapshot the queue for reports and do not rewrite a held position`() = withReporter {
        item = track
        state = Player.STATE_READY
        playing = true
        position = 30_000L
        start()
        repeat(60) {
            position += 1_000L
            tick()
        }
        awaitReports(7)
        assertEquals(6, applies)
        assertEquals(7, queueReads)

        playing = false
        tick()
        awaitReports(1)
        assertEquals(7, applies)
        assertEquals(position, resumePoints.position(session, track.mediaId))

        repeat(60) { tick() }
        awaitReports(6)
        assertEquals(7, applies)
        assertEquals(14, queueReads)

        position += 15_000L
        repeat(10) { tick() }
        awaitReports(1)
        assertEquals(8, applies)
        assertEquals(position, resumePoints.position(session, track.mediaId))
    }

    @Test
    fun `stopping after clearing the queue saves the last position for the removed item`() = withReporter {
        item = track
        state = Player.STATE_READY
        playing = true
        position = 30_000L
        start()
        tick()
        position = 35_000L
        tick()
        item = null
        state = Player.STATE_IDLE
        playing = false
        position = 0L
        tick()
        awaitReports(3)
        assertEquals(35_000L, resumePoints.position(session, track.mediaId))
        repeat(10) { tick() }
        assertEquals(2, applies)
        assertEquals(2, queueReads)
    }

    @Test
    fun `teardown saves the current position even if server reports fail`() = withReporter(responseCode = 503) {
        item = track
        state = Player.STATE_READY
        playing = true
        position = 30_000L
        start()
        awaitReports(1)
        position = 34_000L
        reporter.stop()
        assertEquals(1, applies)
        assertEquals(position, resumePoints.position(session, track.mediaId))
    }

    @Test
    fun `empty queue does not snapshot or write resume points`() = withReporter {
        start()
        repeat(60) { tick() }
        reporter.stop()
        assertEquals(0, applies)
        assertEquals(0, queueReads)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `onError logs the error code and message`() = withReporter {
        ShadowLog.clear()
        reporter.onError(
            PlaybackException(
                "decoder blew up",
                null,
                PlaybackException.ERROR_CODE_DECODING_FAILED
            )
        )
        val log = ShadowLog.getLogsForTag(AuraTag.PLAY.tag)
            .lastOrNull { it.msg.contains("decoder blew up") }
        assertNotNull(log)
        assertEquals(Log.ERROR, log!!.type)
        assertTrue(log.msg.contains("ERROR_CODE_DECODING_FAILED"))
    }

    private fun withReporter(responseCode: Int = 204, test: suspend Fixture.() -> Unit) = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(responseCode)
            }
            val fixture = Fixture(server)
            try {
                fixture.test()
            } finally {
                fixture.reporter.stop()
            }
        }
    }

    private class Fixture(val server: MockWebServer) {
        val track = MediaItem.Builder().setMediaId("a").build()
        var item: MediaItem? = null
        var state = Player.STATE_IDLE
        var playing = false
        var position = 0L
        var applies = 0
        var queueReads = 0
        private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        private val looper = shadowOf(Looper.getMainLooper())
        val session: Session
        val resumePoints = ResumePointStore()
        val reporter: PlaybackReporter

        init {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val prefs = context.getSharedPreferences("aura_prefs", Context.MODE_PRIVATE)
            val countingPrefs = object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val editor = prefs.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            editor.putString(key, value)
                            return this
                        }
                        override fun apply() {
                            applies++
                            editor.apply()
                        }
                    }
                }
            }
            Prefs.init(object : ContextWrapper(context) {
                override fun getApplicationContext() = this
                override fun getSharedPreferences(name: String?, mode: Int) = countingPrefs
            })
            val client = JellyfinClient(context)
            session = Session(server.url("/").toString(), "u", "user", "token", client.deviceId)
            client.auth.save(session)
            val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
                when (method.name) {
                    "getCurrentMediaItem", "getMediaItemAt" -> item
                    "getPlaybackState" -> state
                    "isPlaying", "getPlayWhenReady" -> playing
                    "getCurrentPosition" -> position
                    "getMediaItemCount" -> { queueReads++; if (item == null) 0 else 1 }
                    "getRepeatMode" -> Player.REPEAT_MODE_OFF
                    "getShuffleModeEnabled" -> false
                    else -> error("Unexpected player call: ${method.name}")
                }
            } as Player
            reporter = PlaybackReporter(client, player, scope, resumePoints = resumePoints)
        }

        fun start() {
            looper.idleFor(Duration.ofSeconds(10))
            reporter.start()
            looper.idle()
        }

        fun tick() = looper.idleFor(Duration.ofSeconds(1))

        suspend fun awaitReports(count: Int) {
            repeat(count) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
            scope.coroutineContext.job.children.toList().forEach { it.join() }
        }
    }
}
