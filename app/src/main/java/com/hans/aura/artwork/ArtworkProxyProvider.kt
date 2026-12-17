package com.hans.aura.artwork

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.hans.aura.data.AuthStore
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Read-only local artwork proxy for Android TV system surfaces (Global Search and Home Channels).
 *
 * Backends whose artwork URLs embed account credentials (e.g. Subsonic `getCoverArt.view`
 * with `u`/`t`/`s` query parameters) publish opaque `content://com.hans.aura.artwork/cover/...`
 * URIs to the launcher instead of raw server URLs. This provider resolves the active
 * [MusicSource]'s authenticated URL internally and streams the image bytes back without ever
 * exposing credentials outside Aura's process.
 */
class ArtworkProxyProvider : ContentProvider() {

    internal var sourceResolver: () -> MusicSource? = { MusicSources.current }
    internal var httpClient: OkHttpClient = defaultClient

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? =
        if (parseRequest(uri) != null) "image/*" else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("ArtworkProxyProvider is read-only")
        val req = parseRequest(uri) ?: throw FileNotFoundException("Invalid artwork URI")
        val source = sourceResolver()?.takeIf { it.servesArtwork && it.proxyLauncherArtwork }
            ?: throw FileNotFoundException("No active artwork-proxying source")
        val upstreamUrl = source.artworkUrl(req.itemId, req.tag, req.maxWidth)
            ?: throw FileNotFoundException("Artwork URL unavailable for item=${req.itemId}")

        val cacheDir = context?.cacheDir ?: throw FileNotFoundException("Cache directory unavailable")
        val tmp = File.createTempFile("aura_art_", ".img", cacheDir)
        try {
            val request = Request.Builder().url(upstreamUrl).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw FileNotFoundException("Upstream artwork HTTP ${response.code}")
                }
                val body = response.body ?: throw FileNotFoundException("Empty artwork body")
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_ARTWORK_BYTES) {
                                throw FileNotFoundException("Artwork exceeds size limit")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
            return ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            // Never log upstreamUrl — it may contain backend auth parameters.
            Log.w(TAG, "artwork proxy fetch failed for item=${req.itemId}: ${e.message}")
            throw FileNotFoundException("Failed to fetch artwork")
        } finally {
            // Unlink immediately: on Android/Linux the open ParcelFileDescriptor keeps the inode
            // alive until the caller closes it, preventing temp-file leaks.
            tmp.delete()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    internal data class ArtworkRequest(val itemId: String, val tag: String?, val maxWidth: Int)

    companion object {
        private const val TAG = "AURA_ART_PROXY"
        const val AUTHORITY = "com.hans.aura.artwork"
        private const val PATH_COVER = "cover"
        private const val PARAM_WIDTH = "w"
        private const val PARAM_TAG = "tag"
        private const val DEFAULT_WIDTH = 480
        private const val MAX_WIDTH = 1024
        internal const val MAX_ARTWORK_BYTES = 10L * 1024L * 1024L

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Returns an artwork URI safe to share with Android TV system surfaces (Global Search,
         * Home Channels). When the active [MusicSource] serves artwork directly (e.g. Navidrome),
         * returns an opaque local [ArtworkProxyProvider] URI with no embedded credentials;
         * otherwise delegates to [AuthStore.imageUrl] for Jellyfin's unauthenticated image URLs.
         */
        fun launcherArtworkUrl(
            serverUrl: String,
            itemId: String,
            tag: String?,
            maxWidth: Int = DEFAULT_WIDTH
        ): String? {
            if (itemId.isBlank()) return null
            val current = MusicSources.current
            if (current?.servesArtwork == true) {
                return if (current.proxyLauncherArtwork) {
                    proxyUri(itemId, tag, maxWidth).toString()
                } else {
                    current.artworkUrl(itemId, tag, maxWidth)
                }
            }
            if (tag == null || serverUrl.isBlank()) return null
            return AuthStore.imageUrl(serverUrl, itemId, tag, maxWidth)
        }

        fun proxyUri(itemId: String, tag: String? = null, maxWidth: Int = DEFAULT_WIDTH): Uri =
            Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(PATH_COVER)
                .appendPath(itemId)
                .appendQueryParameter(PARAM_WIDTH, maxWidth.coerceIn(1, MAX_WIDTH).toString())
                .apply {
                    if (!tag.isNullOrBlank()) appendQueryParameter(PARAM_TAG, tag)
                }
                .build()

        internal fun parseRequest(uri: Uri): ArtworkRequest? {
            if (uri.scheme != "content" || uri.authority != AUTHORITY) return null
            val segments = uri.pathSegments
            if (segments.size != 2 || segments[0] != PATH_COVER) return null
            val itemId = segments[1].takeIf { it.isNotBlank() } ?: return null
            val tag = uri.getQueryParameter(PARAM_TAG)?.takeIf { it.isNotBlank() }
            val width = uri.getQueryParameter(PARAM_WIDTH)?.toIntOrNull()?.coerceIn(1, MAX_WIDTH) ?: DEFAULT_WIDTH
            return ArtworkRequest(itemId = itemId, tag = tag, maxWidth = width)
        }
    }
}
