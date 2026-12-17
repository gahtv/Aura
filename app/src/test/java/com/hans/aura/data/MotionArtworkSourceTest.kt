package com.hans.aura.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MotionArtworkSourceTest {

    private val server = MockWebServer()
    private lateinit var client: JellyfinClient
    private lateinit var source: JellyfinSource
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server.start()
        baseUrl = server.url("/").toString().trimEnd('/')
        client = JellyfinClient(ApplicationProvider.getApplicationContext<Context>())
        client.auth.save(Session(baseUrl, "user-1", "hans", "tok-1", "dev-1"))
        source = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
    }

    @After
    fun tearDown() {
        MusicSources.reset()
        server.shutdown()
    }

    @Test
    fun `gif primary image resolves to AnimatedImage target and caches hit`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "image/gif"))

        assertTrue(source.servesMotionArtwork)
        assertNull(source.motionArtworkUrl("alb-gif"))

        val first = source.motionArtworkTarget("alb-gif")
        val second = source.motionArtworkTarget("alb-gif")

        val expected = MotionArtworkTarget(
            url = "$baseUrl/Items/alb-gif/Images/Primary",
            type = MotionArtworkType.AnimatedImage
        )
        assertEquals(expected, first)
        assertEquals(expected, second)
        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("HEAD", req.method)
        assertEquals("/Items/alb-gif/Images/Primary", req.path)
    }

    @Test
    fun `gif content-type with parameters is recognized`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).addHeader("Content-Type", "IMAGE/GIF; charset=binary")
        )

        val target = source.motionArtworkTarget("alb-gif-params")
        assertEquals(MotionArtworkType.AnimatedImage, target?.type)
    }

    @Test
    fun `static jpeg and 404 primary images return null and are cached`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "image/jpeg"))
        server.enqueue(MockResponse().setResponseCode(404))

        assertNull(source.motionArtworkTarget("alb-jpg"))
        assertNull(source.motionArtworkTarget("alb-jpg"))
        assertNull(source.motionArtworkTarget("alb-missing"))
        assertNull(source.motionArtworkTarget("alb-missing"))

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `transient 5xx response is not cached`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "image/gif"))

        assertNull(source.motionArtworkTarget("alb-retry"))
        val recovered = source.motionArtworkTarget("alb-retry")

        assertEquals(MotionArtworkType.AnimatedImage, recovered?.type)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `clearCaches invalidates probed gif results`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "image/jpeg"))
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Content-Type", "image/gif"))

        assertNull(source.motionArtworkTarget("alb-updated"))
        source.clearCaches()
        val updated = source.motionArtworkTarget("alb-updated")

        assertEquals(MotionArtworkType.AnimatedImage, updated?.type)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `signed out or blank item id returns null without probing`() = runTest {
        assertNull(source.motionArtworkTarget("   "))

        client.auth.clear()
        assertNull(source.motionArtworkTarget("alb-1"))

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `video-only MusicSource fork keeps working through default motionArtworkTarget`() = runTest {
        val videoSource = object : MusicSource by source {
            override val servesMotionArtwork: Boolean = true
            override fun motionArtworkUrl(itemId: String): String =
                "https://media.example/motion/$itemId.mp4"
            override suspend fun motionArtworkTarget(itemId: String): MotionArtworkTarget? =
                super<MusicSource>.motionArtworkTarget(itemId)
        }

        val target = videoSource.motionArtworkTarget("alb-42")
        assertEquals(
            MotionArtworkTarget(
                url = "https://media.example/motion/alb-42.mp4",
                type = MotionArtworkType.Video
            ),
            target
        )
        assertEquals(0, server.requestCount)
    }
}
