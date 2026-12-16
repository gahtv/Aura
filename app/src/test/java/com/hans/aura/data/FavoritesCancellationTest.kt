package com.hans.aura.data

import com.hans.aura.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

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
}
