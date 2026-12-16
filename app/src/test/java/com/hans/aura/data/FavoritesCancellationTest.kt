package com.hans.aura.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.di.SessionScope
import com.hans.aura.model.Track
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
class FavoritesCancellationTest {

    private val item = Track(id = "a", name = "Track A", isFavorite = false)

    @Test
    fun `cancelling a toggle mid-flight clears the in-flight override and rethrows`() = runBlocking {
        val favorites = Favorites()
        val sent = CompletableDeferred<Unit>()
        val caught = CompletableDeferred<Throwable>()
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun markFavorite(itemId: String, userId: String): Response<UserData> {
                sent.complete(Unit)
                awaitCancellation()
            }
        }
        val beforeToggle = favorites.mark()
        val job = launch(Dispatchers.Default) {
            try {
                favorites.toggle(api, "anna", item)
            } catch (c: CancellationException) {
                caught.complete(c)
                throw c
            }
        }
        withTimeout(5_000) { sent.await() }
        assertTrue(favorites.isFavorite("a"))
        assertEquals(true, favorites.overrideFor("a"))

        job.cancel()
        job.join()

        assertTrue(withTimeout(5_000) { caught.await() } is CancellationException)
        assertNull(favorites.overrideFor("a"))
        assertEquals(false, favorites.settle("a", false, since = beforeToggle))
        assertEquals(true, favorites.settle("a", true, since = beforeToggle))
    }

    @Test
    fun `cancelling an older toggle does not clobber a newer toggle's override`() = runBlocking {
        val favorites = Favorites()
        val firstSent = CompletableDeferred<Unit>()
        val secondSent = CompletableDeferred<Unit>()
        val secondAnswer = CompletableDeferred<Unit>()
        val caughtFirst = CompletableDeferred<Throwable>()
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun markFavorite(itemId: String, userId: String): Response<UserData> {
                firstSent.complete(Unit)
                awaitCancellation()
            }

            override suspend fun unmarkFavorite(itemId: String, userId: String): Response<UserData> {
                secondSent.complete(Unit)
                secondAnswer.await()
                return Response.success(UserData(isFavorite = false))
            }
        }
        val first = launch(Dispatchers.Default) {
            try {
                favorites.toggle(api, "anna", item)
            } catch (c: CancellationException) {
                caughtFirst.complete(c)
                throw c
            }
        }
        withTimeout(5_000) { firstSent.await() }
        assertEquals(true, favorites.overrideFor("a"))

        val second = launch(Dispatchers.Default) {
            favorites.toggle(api, "anna", item)
        }
        withTimeout(5_000) { secondSent.await() }
        assertEquals(false, favorites.overrideFor("a"))

        first.cancel()
        first.join()

        assertTrue(withTimeout(5_000) { caughtFirst.await() } is CancellationException)
        assertEquals(false, favorites.overrideFor("a"))
        // Still in flight for the second toggle, so it wins over a fresh server read.
        assertEquals(false, favorites.settle("a", true, since = favorites.mark()))

        secondAnswer.complete(Unit)
        second.join()
        assertEquals(false, favorites.overrideFor("a"))
    }

    @Test
    fun `a late like answer does not overwrite a newer unlike`() = runBlocking {
        val favorites = Favorites()
        val likeSent = CompletableDeferred<Unit>()
        val unlikeSent = CompletableDeferred<Unit>()
        val likeAnswer = CompletableDeferred<Unit>()
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun markFavorite(itemId: String, userId: String): Response<UserData> {
                likeSent.complete(Unit)
                likeAnswer.await()
                return Response.success(UserData(isFavorite = true))
            }

            override suspend fun unmarkFavorite(itemId: String, userId: String): Response<UserData> {
                unlikeSent.complete(Unit)
                return Response.success(UserData(isFavorite = false))
            }
        }
        val like = async(Dispatchers.Default) { favorites.toggle(api, "anna", item) }
        withTimeout(5_000) { likeSent.await() }
        assertEquals(true, favorites.overrideFor("a"))

        val unlike = async(Dispatchers.Default) { favorites.toggle(api, "anna", item) }
        withTimeout(5_000) { unlikeSent.await() }
        assertEquals(false, withTimeout(5_000) { unlike.await() })
        assertEquals(false, favorites.overrideFor("a"))

        likeAnswer.complete(Unit)
        assertNull(withTimeout(5_000) { like.await() })
        assertEquals(false, favorites.overrideFor("a"))
    }

    @Test
    fun `a late failed like does not roll back a newer unlike`() = runBlocking {
        val favorites = Favorites()
        val likeSent = CompletableDeferred<Unit>()
        val likeAnswer = CompletableDeferred<Unit>()
        val api = object : JellyfinApi by FakeJellyfinApi() {
            override suspend fun markFavorite(itemId: String, userId: String): Response<UserData> {
                likeSent.complete(Unit)
                likeAnswer.await()
                return Response.error(500, "boom".toResponseBody())
            }

            override suspend fun unmarkFavorite(itemId: String, userId: String): Response<UserData> =
                Response.success(UserData(isFavorite = false))
        }
        val like = async(Dispatchers.Default) { favorites.toggle(api, "anna", item) }
        withTimeout(5_000) { likeSent.await() }
        val unlike = async(Dispatchers.Default) { favorites.toggle(api, "anna", item) }
        assertEquals(false, withTimeout(5_000) { unlike.await() })
        assertEquals(false, favorites.overrideFor("a"))

        likeAnswer.complete(Unit)
        assertNull(withTimeout(5_000) { like.await() })
        assertEquals(false, favorites.overrideFor("a"))
    }

    @Test
    fun `MediaRepository serializes favorite toggles and the index keeps the last one`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Prefs.init(context)
        MusicSources.reset()
        val sessionScope = SessionScope()
        val db = Room.inMemoryDatabaseBuilder(context, CacheDatabase::class.java).build()
        val server = FakeLibraryServer()
        server.track("a")
        val index = LibraryIndex(
            db.libraryIndexDao(), { server },
            { Session("http://server", "anna", "anna", "token", "device") },
            { true }, { server.clock }, sessionScope = sessionScope
        )
        try {
            index.refresh()
            withTimeout(20_000) { index.running!!.join() }
            val markArrived = CountDownLatch(1)
            val unlikeArrived = CountDownLatch(1)
            val likeRelease = CountDownLatch(1)
            val serverFavorite = AtomicBoolean(false)
            MockWebServer().use { web ->
                web.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val path = request.path.orEmpty()
                        return when {
                            request.method == "POST" && path.startsWith("/UserFavoriteItems/a") -> {
                                serverFavorite.set(true)
                                markArrived.countDown()
                                likeRelease.await(5, TimeUnit.SECONDS)
                                MockResponse().setBody("""{"IsFavorite":true}""")
                            }
                            request.method == "DELETE" && path.startsWith("/UserFavoriteItems/a") -> {
                                serverFavorite.set(false)
                                unlikeArrived.countDown()
                                MockResponse().setBody("""{"IsFavorite":false}""")
                            }
                            else -> MockResponse().setResponseCode(404)
                        }
                    }
                }
                val client = JellyfinClient(context)
                val session = Session(web.url("/").toString(), "anna", "anna", "token", "device")
                client.auth.save(session)
                val media = MediaRepository(client, { session }, index = index)
                val track = server.rows.getValue("a").item.toDomainItem()!!
                val like = async(Dispatchers.IO) { media.toggleFavorite(track) }
                assertTrue(markArrived.await(5, TimeUnit.SECONDS))
                val unlike = async(Dispatchers.IO) { media.toggleFavorite(track) }
                // With the per-item gate the unlike cannot reach Jellyfin while the like is held.
                assertFalse(unlikeArrived.await(300, TimeUnit.MILLISECONDS))
                likeRelease.countDown()
                assertEquals(true, withTimeout(5_000) { like.await() })
                assertEquals(false, withTimeout(5_000) { unlike.await() })
                assertTrue(unlikeArrived.await(5, TimeUnit.SECONDS))
                assertFalse("Jellyfin applied the unlike last", serverFavorite.get())
                val liked = media.libraryPage(
                    "lib_liked:anna:SortName:false", "Tracks", "SortName",
                    false, true, false, null, 0, 60, true
                )
                assertTrue("the index matches Jellyfin", liked.items.isEmpty())
            }
        } finally {
            index.reset()
            index.setFavorite("drain", false)
            db.close()
            MusicSources.reset()
            sessionScope.reset()
        }
    }
}
