package com.hans.aura.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Animatable
import android.os.Build
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.request.ImageRequest
import com.hans.aura.data.MotionArtworkTarget
import com.hans.aura.data.MotionArtworkType
import com.hans.aura.data.MusicSources
import kotlinx.coroutines.CancellationException

/**
 * Cover art for an album or a playing track, with the backend's motion loop
 * drawn over it when there is one.
 *
 * The static [posterModel] is always drawn first and stays as the poster: the
 * loop fades in only once it has actually rendered a frame, and anything that
 * prevents that (no capability, no URL, a 404 from the index, a decoder error)
 * leaves the still cover exactly as it was — never an error state.
 *
 * The loop is muted (the audio track is the only sound) and pauses whenever the
 * audio player is paused or the screen is not in the foreground, so it never
 * spins a second decoder for nothing on TV hardware.
 *
 * [budgeted] opts a call site into the process-wide [MotionBudget]: used by
 * browse cards, where dozens of covers are on screen at once. Such a call asks
 * for a slot and animates only if it wins one; losing is invisible, because the
 * still poster is already drawn underneath. Detail and Now Playing leave it
 * false — they are one player each on a screen of their own and always animate.
 */
@Composable
fun MotionArtwork(
    itemId: String?,
    posterModel: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    budgeted: Boolean = false,
    // Higher keeps its slot when the budget is full; browse cards pass a rank
    // so the on-screen top rows beat the prefetch rows below them.
    motionPriority: Int = 0
) {
    Box(modifier) {
        if (posterModel != null) {
            // matchParentSize, not fillMaxSize: a fillMaxSize child inside a Box measured to
            // its content settles at its own intrinsic size, which drew the cover as a small
            // inset in the corner of the tile.
            AsyncImage(
                model = posterModel,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize()
            )
        }
        // Capability gate: a source that does not serve motion loops composes nothing extra.
        val source = MusicSources.current
        val syncTarget = remember(source, itemId) {
            if (source?.servesMotionArtwork != true || itemId.isNullOrBlank()) {
                null
            } else {
                // Fast synchronous path for video sources that only override motionArtworkUrl.
                runCatching { source.motionArtworkUrl(itemId) }
                    .getOrNull()
                    ?.let { MotionArtworkTarget(url = it, type = MotionArtworkType.Video) }
            }
        }
        val target by produceState<MotionArtworkTarget?>(
            initialValue = syncTarget,
            key1 = source,
            key2 = itemId
        ) {
            if (source?.servesMotionArtwork != true || itemId.isNullOrBlank()) {
                value = null
            } else {
                value = try {
                    source.motionArtworkTarget(itemId)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    android.util.Log.d(
                        "AURA_MOTION",
                        "motion artwork unavailable item=$itemId: ${e.message}", e
                    )
                    null
                }
            }
        }
        val resolved = target
        if (resolved != null) {
            if (budgeted && !itemId.isNullOrBlank()) {
                BudgetedMotionLoop(
                    itemId = itemId,
                    target = resolved,
                    playing = playing,
                    priority = motionPriority,
                    modifier = Modifier.matchParentSize()
                )
            } else {
                MotionSurface(
                    target = resolved,
                    // The target only exists for a non-blank id; the cast is for the compiler.
                    itemId = itemId.orEmpty(),
                    playing = playing,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
    }
}

/**
 * A loop that only exists while the budget grants this card a slot.
 *
 * Acquire and release are keyed on the same trio so a priority change (the card
 * became visible, or fell back into the prefetch rows) is a clean hand-off:
 * the old slot is released before the new request, and the composable never
 * leaks a reference. When the budget refuses — or evicts this card later — the
 * loop is simply not composed and the poster above it is all that shows.
 */
@Composable
private fun BudgetedMotionLoop(
    itemId: String,
    target: MotionArtworkTarget,
    playing: Boolean,
    priority: Int,
    modifier: Modifier = Modifier
) {
    val active by MotionBudget.active.collectAsState()
    var granted by remember(itemId, target) { mutableStateOf(false) }

    LaunchedEffect(itemId, target, priority) {
        granted = MotionBudget.acquire(itemId, priority)
    }
    DisposableEffect(itemId, target, priority) {
        // Only the holder releases: a card that was refused (or a duplicate of
        // an already-animating id) must not free someone else's slot.
        onDispose { if (granted) MotionBudget.release(itemId) }
    }

    if (granted && itemId in active) {
        MotionSurface(
            target = target,
            itemId = itemId,
            playing = playing,
            onUnavailable = {
                if (granted) {
                    granted = false
                    MotionBudget.release(itemId)
                }
            },
            modifier = modifier
        )
    }
}

@Composable
private fun MotionSurface(
    target: MotionArtworkTarget,
    itemId: String,
    playing: Boolean,
    onUnavailable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    when (target.type) {
        MotionArtworkType.Video -> VideoMotionLoop(
            url = target.url,
            itemId = itemId,
            playing = playing,
            onUnavailable = onUnavailable,
            modifier = modifier
        )
        MotionArtworkType.AnimatedImage -> GifMotionLoop(
            target = target,
            itemId = itemId,
            playing = playing,
            onUnavailable = onUnavailable,
            modifier = modifier
        )
    }
}

/** Animated GIF overlay decoded by Coil, paused when playback stops or the screen backgrounds. */
@Composable
private fun GifMotionLoop(
    target: MotionArtworkTarget,
    itemId: String,
    playing: Boolean,
    onUnavailable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var failed by remember(target) { mutableStateOf(false) }
    var foreground by remember(target) { mutableStateOf(true) }

    val request = remember(context, target) {
        ImageRequest.Builder(context)
            .data(target.url)
            .apply {
                target.headers.forEach { (name, value) -> addHeader(name, value) }
            }
            .decoderFactory(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ImageDecoderDecoder.Factory()
                } else {
                    GifDecoder.Factory()
                }
            )
            // Override AuraApp's RGB_565 default so GIF frame transparency renders cleanly.
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .crossfade(false)
            .build()
    }

    val painter = rememberAsyncImagePainter(
        model = request,
        contentScale = ContentScale.Crop
    )
    val state = painter.state
    val animatable = (state as? AsyncImagePainter.State.Success)?.result?.drawable as? Animatable

    LaunchedEffect(state) {
        when (state) {
            is AsyncImagePainter.State.Error -> {
                android.util.Log.i(
                    "AURA_MOTION",
                    "gif motion unavailable album=$itemId reason=${state.result.throwable.javaClass.simpleName}"
                )
                failed = true
                onUnavailable()
            }
            is AsyncImagePainter.State.Success -> {
                if (state.result.drawable !is Animatable) {
                    failed = true
                    onUnavailable()
                }
            }
            else -> Unit
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> foreground = false
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> foreground = true
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(animatable, playing, foreground, failed) {
        val drawable = animatable ?: return@LaunchedEffect
        if (playing && foreground && !failed) drawable.start() else drawable.stop()
    }

    if (failed) return

    val alpha by animateFloatAsState(
        targetValue = if (animatable != null) 1f else 0f,
        label = "motionArtwork"
    )

    Image(
        painter = painter,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.graphicsLayer { this.alpha = alpha }
    )
}

/** The looping video surface: one ExoPlayer, muted, REPEAT_ONE, cropped to fill. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoMotionLoop(
    url: String,
    itemId: String,
    playing: Boolean,
    onUnavailable: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var failed by remember(url) { mutableStateOf(false) }
    var firstFrame by remember(url) { mutableStateOf(false) }
    // Foreground flag: an activity that goes to the background must stop the loop
    // even though it stays in composition.
    var foreground by remember(url) { mutableStateOf(true) }

    val player = remember(url) { MotionPlayerPool.acquire(context, url) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrame = true
            }

            override fun onPlayerError(error: PlaybackException) {
                // A 404 (album has no loop) lands here: drop the surface and let
                // the static cover stand in, with no error UI.
                // Log the album id, never the URL: its query string carries the
                // index token and logcat is readable by anything on the device.
                android.util.Log.i(
                    "AURA_MOTION",
                    "motion unavailable album=$itemId code=${error.errorCodeName}"
                )
                failed = true
                onUnavailable()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            // Leaving composition (screen popped) returns the player to the pool.
            MotionPlayerPool.release(player)
        }
    }

    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    foreground = false
                    player.pause()
                }
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> foreground = true
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Audio paused -> loop paused; audio resumed -> loop resumes.
    LaunchedEffect(player, playing, foreground, failed) {
        if (playing && foreground && !failed) player.play() else player.pause()
    }

    // A loop that failed (404) has nothing left to do: stop decoding instead of
    // leaving a prepared surface behind the still cover.
    LaunchedEffect(failed) { if (failed) player.stop() }

    if (failed) return

    val alpha by animateFloatAsState(
        targetValue = if (firstFrame) 1f else 0f,
        label = "motionArtwork"
    )

    // media3's own view does the scaling: RESIZE_MODE_ZOOM is exactly "fill and crop", and it
    // re-applies on every layout. Hand-rolled TextureView matrices leave the frame drawn at the
    // wrong size for a few frames (a small inset in the corner of the tile).
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                this.player = player
            }
        },
        onRelease = { view -> view.player = null },
        modifier = modifier.graphicsLayer { this.alpha = alpha }
    )
}

/**
 * Small pool of muted looping ExoPlayers so scrolling browse tiles reuse
 * decoders instead of cold-initializing a new MediaCodec per tile.
 */
private object MotionPlayerPool {
    private const val MAX_POOLED = 3
    private val idle = ArrayDeque<ExoPlayer>()

    fun acquire(context: Context, url: String): ExoPlayer {
        val player = synchronized(idle) { idle.removeFirstOrNull() }
            ?: ExoPlayer.Builder(context.applicationContext).build()
        return player.apply {
            setMediaItem(MediaItem.fromUri(url))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            playWhenReady = false
            prepare()
        }
    }

    fun release(player: ExoPlayer) {
        player.stop()
        player.clearMediaItems()
        val pooled = synchronized(idle) {
            if (idle.size < MAX_POOLED) {
                idle.addLast(player)
                true
            } else false
        }
        if (!pooled) player.release()
    }
}
