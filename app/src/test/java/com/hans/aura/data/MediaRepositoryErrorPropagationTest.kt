package com.hans.aura.data

import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.HttpException

@RunWith(RobolectricTestRunner::class)
class MediaRepositoryErrorPropagationTest {

    private lateinit var server: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var client: JellyfinClient
    private lateinit var repo: MediaRepository
    private var statusCode = 500
    private var responseBody = """{"error":"server failure"}"""

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        MusicSources.reset()
        Prefs.init(context)
        Prefs.hiddenLibraries = emptySet()
        server = ServerSocket(0)
        serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val reader = it.getInputStream().bufferedReader()
                    val line = reader.readLine() ?: return@use
                    val path = line.split(" ")[1]
                    while (!reader.readLine().isNullOrEmpty()) { }
                    "http://localhost$path".toHttpUrl()
                    val bytes = responseBody.toByteArray()
                    val headers = "HTTP/1.1 $statusCode Response\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    it.getOutputStream().apply {
                        write(headers.toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
        client = JellyfinClient(context)
        client.auth.save(
            Session(
                serverUrl = "http://127.0.0.1:${server.localPort}",
                userId = "u1",
                userName = "tester",
                accessToken = "tok",
                deviceId = "dev1"
            )
        )
        repo = MediaRepository(client, { client.auth.session })
    }

    @After
    fun tearDown() {
        MusicSources.reset()
        runCatching { server.close() }
        serverThread.join(1_000)
    }

    @Test
    fun `rawItem returns null on 404 and propagates 500`() = runTest {
        statusCode = 404
        assertNull(repo.rawItem("missing-id"))

        statusCode = 500
        try {
            repo.rawItem("boom-id")
            fail("Expected HttpException on 500")
        } catch (e: HttpException) {
            assertTrue(e.code() == 500)
        }
    }

    @Test
    fun `artist and search browse helpers propagate server failures`() = runTest {
        statusCode = 500

        assertThrowsHttp500 { repo.rawArtistAlbums("artist-1") }
        assertThrowsHttp500 { repo.rawArtistTopTracks("artist-1") }
        assertThrowsHttp500 { repo.rawSimilarArtists("artist-1") }
        assertThrowsHttp500 { repo.rawSearch("beatles") }
    }

    @Test
    fun `atmosCatalog propagates server failures instead of returning empty`() = runTest {
        statusCode = 500
        assertThrowsHttp500 { repo.atmosCatalog() }
    }

    @Test
    fun `MusicSource default recentlyPlayed and recentArtists propagate failures`() = runTest {
        val failingSource = object : MusicSource {
            override val id: String = "fake-failing"
            override val displayName: String = "Fake"
            override fun streamUri(itemId: String, container: String?, serverUrl: String?) = ""
            override suspend fun cached(prefix: String): List<JellyfinItem>? = null
            override fun cache(prefix: String, items: List<JellyfinItem>) {}
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                throw IOException("network down")
            }
            override fun cachedPage(key: String): PagedLibrary.Page? = null
            override fun storePage(key: String, items: List<JellyfinItem>, total: Int, requiresRefresh: Boolean) {}
            override suspend fun item(itemId: String): JellyfinItem? = null
            override suspend fun artistAlbums(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun artistTopTracks(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun similarArtists(artistId: String, limit: Int): List<JellyfinItem> = emptyList()
            override suspend fun search(term: String, limit: Int): ItemsResponse = ItemsResponse()
            override suspend fun genres(): List<JellyfinItem> = emptyList()
            override suspend fun atmosAlbums(
                sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int
            ): ItemsResponse = ItemsResponse()
            override suspend fun atmosTracks(
                sortBy: String, desc: Boolean, favoritesOnly: Boolean, startIndex: Int, limit: Int
            ): ItemsResponse = ItemsResponse()
            override suspend fun atmosAlbumIds(): Set<String> = emptySet()
            override suspend fun atmosCatalog(): AtmosCatalog.Catalog = AtmosCatalog.Catalog()
            override suspend fun refreshLibraryList(): List<LibraryRef> = emptyList()
            override fun knownLibraries(): List<LibraryRef> = emptyList()
            override suspend fun refreshAll() {}
            override fun clearCaches() {}
        }

        try {
            failingSource.recentlyPlayed()
            fail("Expected IOException from recentlyPlayed")
        } catch (_: IOException) {
            // expected
        }

        try {
            failingSource.recentArtists()
            fail("Expected IOException from recentArtists")
        } catch (_: IOException) {
            // expected
        }
    }

    private suspend fun assertThrowsHttp500(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected HttpException(500)")
        } catch (e: HttpException) {
            assertTrue("Expected 500, got ${e.code()}", e.code() == 500)
        }
    }
}
