package com.hans.aura.ui.theme

import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import com.hans.aura.AuraApp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ArtworkSeedCache {
    private val seeds = ConcurrentHashMap<String, Int>()

    fun get(url: String): Int? = seeds[url]
    fun put(url: String, seed: Int) { seeds[url] = seed }
    val size: Int get() = seeds.size
    fun clear() = seeds.clear()
}

/**
 * Optional override for [ArtworkSeedCache] in Compose tests; production falls back
 * to `AuraApp.container.session.artworkSeeds`.
 */
val LocalArtworkSeedCache = staticCompositionLocalOf<ArtworkSeedCache?> { null }

@Composable
private fun currentArtworkSeedCache(): ArtworkSeedCache {
    LocalArtworkSeedCache.current?.let { return it }
    val app = LocalContext.current.applicationContext as? AuraApp
    return app?.container?.session?.artworkSeeds ?: remember { ArtworkSeedCache() }
}

@Composable
fun rememberArtworkSeed(imageUrl: String?): Int? {
    val context = LocalContext.current
    val cache = currentArtworkSeedCache()
    return rememberArtworkSeed(imageUrl, cache) { url ->
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(96)
            .allowHardware(false)
            .build()
        val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
            ?: return@rememberArtworkSeed null
        withContext(Dispatchers.Default) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            extractSeed(pixels)
        }
    }
}

@Composable
internal fun rememberArtworkSeed(
    imageUrl: String?,
    cache: ArtworkSeedCache = currentArtworkSeedCache(),
    loadSeed: suspend (String) -> Int?
): Int? {
    var seed by remember(cache) { mutableStateOf(imageUrl?.let(cache::get)) }
    LaunchedEffect(imageUrl, cache) {
        if (imageUrl == null) {
            seed = null
            return@LaunchedEffect
        }
        seed = cache.get(imageUrl) ?: try {
            loadSeed(imageUrl)?.also {
                cache.put(imageUrl, it)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            // Best-effort palette decode: artwork load/decode failure falls back to the static theme seed.
            android.util.Log.d("AURA_THEME", "palette decode failed: ${e.message}", e)
            null
        }
    }
    return if (imageUrl == null) null else seed
}
