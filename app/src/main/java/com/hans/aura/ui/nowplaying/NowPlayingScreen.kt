@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.nowplaying

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Track
import com.hans.aura.data.Mixes
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.VisualizerStyle
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.common.AutoFitMarqueeText
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.MotionArtwork
import com.hans.aura.ui.common.LocalArtworkTransition
import com.hans.aura.ui.common.DestinationFocusGate
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.navigationKeyCode
import com.hans.aura.ui.common.railArtworkKey
import com.hans.aura.ui.common.sharedArtwork
import com.hans.aura.ui.common.url
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.screensaver.LocalIdleScreensaver
import com.hans.aura.ui.theme.AuraDynamicTheme
import com.hans.aura.ui.theme.artworkWash
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.visualizer.Visualizer
import com.hans.aura.ui.visualizer.rememberTrackWaveform
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Now Playing route: state, the dynamic colour wash, focus entry and the
 * track-vs-lyrics branch. The chrome itself lives in
 * [NowPlayingTopRow] / [TransportBar] / [NowPlayingChip] / [QueuePeekOverlay].
 */
@Composable
fun NowPlayingScreen(
    app: AuraApp,
    player: PlayerConnection,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenAlbum: (Album) -> Unit = {},
    onOpenArtist: (Artist) -> Unit = {},
    fromRail: Boolean = false
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val item by player.current.collectAsState()
    val artUrl = item?.albumArtwork?.url(session.serverUrl, maxWidth = 480)
    AuraDynamicTheme(artUrl) {
        if (LocalFocusRuntime.current == null) {
            PlayerFocusWindow(ScopeKind.Destination) { dispatch ->
                NowPlayingContent(app, player, onBack, onOpenQueue, onOpenAlbum, onOpenArtist, item, fromRail, dispatch)
            }
        } else {
            NowPlayingContent(app, player, onBack, onOpenQueue, onOpenAlbum, onOpenArtist, item, fromRail, Modifier)
        }
    }
}

@Composable
private fun NowPlayingContent(
    app: AuraApp,
    player: PlayerConnection,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    item: Track?,
    fromRail: Boolean,
    dispatch: Modifier
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    val isPlaying by player.isPlaying.collectAsState()
    val focus = playerFocus("player")
    val active = LocalDestinationActive.current
    val windowActive = focus.runtime?.isWindowActive == true
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var lyricsExitKey by rememberSaveable { mutableStateOf("lyrics") }
    var resumeKey by rememberSaveable { mutableStateOf<String?>(null) }
    var modalReturn by remember { mutableStateOf<String?>(null) }
    var lyricEntry by remember { mutableStateOf<FocusId?>(null) }
    var timingEntry by remember { mutableStateOf<FocusId?>(null) }
    var enterLyrics by remember { mutableStateOf(false) }
    // Screen-local work; favourite writes run on the session mutation scope so
    // leaving this screen does not cancel them.
    val npScope = rememberCoroutineScope()

    // Tell the mirror link which face of this screen is up, so a remote shows
    // its own lyrics view exactly when the TV does.
    LaunchedEffect(showLyrics) { MirrorServer.publishLyrics(showLyrics) }
    DisposableEffect(Unit) {
        onDispose { MirrorServer.publishLyrics(false) }
    }

    // One stable local for the current track so nothing below has to force-unwrap.
    val currentItem = item
    val artwork = currentItem?.albumArtwork
    val heroArtworkUrl = artwork?.url(session.serverUrl, maxWidth = 800)
    val lyricsArtworkKey = artwork?.let { "lyrics:${it.itemId}" }
    val providerSource = MusicSources.current?.takeIf { it.supportsProviderLyrics }
    var findLyricsOpen by remember(currentItem?.id) { mutableStateOf(false) }
    var lyricsRevision by remember(currentItem?.id) { mutableIntStateOf(0) }

    // Jump targets: stub items (id + name + type) are enough — the album and
    // artist screens refetch the full item by id on entry.
    val albumItem = currentItem?.let { cur ->
        cur.albumId?.let { aid ->
            Album(id = aid, name = cur.album ?: "")
        }
    }
    val artistEntry = currentItem?.albumArtists?.firstOrNull()
        ?: currentItem?.artists?.firstOrNull()
    val artistItem = artistEntry?.let {
        Artist(id = it.id, name = it.name)
    }

    var dimMode by remember { mutableStateOf(Prefs.nowPlayingDimMode) }
    val dimFraction by animateFloatAsState(
        targetValue = if (dimMode) 1f else 0f,
        animationSpec = AuraMotion.scheme.slowEffectsSpec(),
        label = "npDim"
    )

    val ambientEnabled = remember { Prefs.ambientNowPlaying }
    var hudInteractionTick by remember { mutableIntStateOf(0) }
    var ambientHidden by remember { mutableStateOf(false) }
    // Per-track ambient lyrics verdict. null = still loading/unknown (keep the
    // standard cover-left layout), true = lyrics show on the right, false =
    // confirmed lyric-less (the cover slides to screen centre). Survives
    // ambient cycles for the same track; resets on track change.
    var ambientHasLyrics by remember(currentItem?.id) { mutableStateOf<Boolean?>(null) }

    // ---- Queue peek (B14) ---------------------------------------------------
    // 0 = closed, 3 = peek, 5 = extended peek.
    val queueIndexState by player.queueIndex.collectAsState()
    var peekSize by remember { mutableStateOf(0) }
    var peekFocusToken by remember { mutableStateOf(0) }
    var peekGraceUntil by remember { mutableStateOf(0L) }
    var peekOrigin by remember { mutableStateOf<String?>(null) }
    // Everything queued after the playing track, in real play order (the
    // player's order, not the order the user tapped — shuffle included).
    val upcomingEntries by player.upcoming.collectAsState()
    val upcoming = upcomingEntries.map { it.value }
    val playOrder by player.playOrder.collectAsState()
    val pickerOpen = ContextMenuHost.pickerTracks != null
    val graph = NowPlayingFocus(
        focus, currentItem != null, providerSource != null && currentItem != null,
        albumItem != null, artistItem != null, showLyrics, upcoming.isNotEmpty(),
        lyricEntry, timingEntry
    )
    val entryKey = if (showLyrics) "lyrics" else "play"
    var needsEntry by remember { mutableStateOf(true) }
    LaunchedEffect(active, windowActive) {
        if (!active) needsEntry = true
        else if (windowActive && needsEntry) {
            focus.enter(resumeKey?.takeIf(graph::eligible) ?: entryKey)
            resumeKey = null
            needsEntry = false
        }
    }
    LaunchedEffect(currentItem?.id, showLyrics, lyricEntry == null) {
        if (active && windowActive && !needsEntry && modalReturn == null && peekSize == 0 &&
            focus.runtime?.actualTarget() == null
        ) focus.enter(entryKey)
    }

    fun closeLyrics() {
        showLyrics = false
        enterLyrics = false
        lyricEntry = null
        timingEntry = null
        focus.enter(lyricsExitKey.takeIf(graph::eligible) ?: "lyrics")
        lyricsExitKey = "lyrics"
    }

    BackHandler(enabled = active) {
        if (showLyrics) closeLyrics() else onBack()
    }

    LaunchedEffect(findLyricsOpen, pickerOpen, windowActive, active) {
        val origin = modalReturn ?: return@LaunchedEffect
        if (!findLyricsOpen && !pickerOpen && windowActive && active) {
            focus.restore(origin.takeIf(graph::eligible) ?: entryKey, entryKey)
            modalReturn = null
        }
    }
    fun closePeek(log: Boolean = true) {
        if (peekSize == 0) return
        peekSize = 0
        if (log) android.util.Log.d("AURA_PEEK", "closed")
    }

    fun openPeek(origin: String) {
        if (peekSize != 0 || upcoming.isEmpty()) return
        peekOrigin = origin
        peekSize = 3
        peekFocusToken++
        // The DOWN that opened the peek is still held: swallow its repeats (and
        // any OK release) for a second so the peek cannot skip straight to 5 or
        // click the first row on the same press.
        peekGraceUntil = android.os.SystemClock.uptimeMillis() + 1000L
        android.util.Log.d("AURA_PEEK", "open=3 index=$queueIndexState")
    }

    LaunchedEffect(peekSize == 0, windowActive, active) {
        val origin = peekOrigin ?: return@LaunchedEffect
        if (peekSize == 0 && windowActive && active) {
            focus.restore(origin.takeIf(graph::eligible) ?: entryKey, entryKey)
            peekOrigin = null
        }
    }

    fun extendPeek() {
        if (peekSize >= 5 || upcoming.size <= 3) return
        peekSize = 5
        android.util.Log.d("AURA_PEEK", "open=5 index=$queueIndexState")
    }

    // The queue can change under an open peek (a track ends, something is
    // removed): an empty list would leave focus with nothing to land on.
    LaunchedEffect(upcoming.isEmpty(), peekSize) {
        if (peekSize > 0 && upcoming.isEmpty()) closePeek()
    }

    // BACK closes the peek instead of leaving the screen. Only one of the two
    // BACK handlers (lyrics / peek) can be enabled at a time.
    BackHandler(enabled = active && peekSize > 0) { closePeek() }

    // The lyrics view has no transport row, so a peek cannot survive into it.
    LaunchedEffect(showLyrics) { if (showLyrics && peekSize > 0) closePeek() }

    LaunchedEffect(ambientEnabled, isPlaying, showLyrics, peekSize, findLyricsOpen, pickerOpen, active, hudInteractionTick) {
        ambientHidden = false
        if (active && ambientEnabled && isPlaying && !showLyrics && peekSize == 0 && !findLyricsOpen && !pickerOpen) {
            delay(6_000L)
            ambientHidden = true
            android.util.Log.d("AURA_NP", "ambient=on")
        }
    }
    // Keeps the in-app screensaver off the words while they are being read.
    var lyricsViewHasLyrics by remember(currentItem?.id) { mutableStateOf(false) }
    var lyricsViewSynced by remember(currentItem?.id) { mutableStateOf(false) }
    var ambientSynced by remember(currentItem?.id) { mutableStateOf(false) }
    val screensaver = LocalIdleScreensaver.current
    val lyricsOnScreen = if (showLyrics) lyricsViewHasLyrics else ambientHidden && ambientHasLyrics == true
    val syncedOnScreen = lyricsOnScreen && if (showLyrics) lyricsViewSynced else ambientSynced
    LaunchedEffect(screensaver, lyricsOnScreen, syncedOnScreen) {
        screensaver?.lyricsOnScreen = lyricsOnScreen
        screensaver?.syncedLyricsOnScreen = syncedOnScreen
    }
    DisposableEffect(screensaver) {
        onDispose {
            screensaver?.lyricsOnScreen = false
            screensaver?.syncedLyricsOnScreen = false
        }
    }

    val hudAlpha by animateFloatAsState(
        targetValue = if (ambientHidden) 0f else 1f,
        animationSpec = AuraMotion.scheme.defaultEffectsSpec(),
        label = "npAmbientHudAlpha"
    )
    // Composition gate for the ambient extras: derived, so the enclosing scope
    // recomposes only when the boolean flips, not on every fade frame.
    val ambientExtrasVisible by remember { derivedStateOf { hudAlpha < 0.99f } }
    val intercept = rememberUpdatedState<(android.view.KeyEvent) -> Boolean> { event ->
        hudInteractionTick++
        if (!ambientHidden) false else {
            ambientHidden = false
            android.util.Log.d("AURA_NP", "ambient=off")
            focus.enter("play")
            event.navigationKeyCode != android.view.KeyEvent.KEYCODE_BACK &&
                (!event.isSystem || event.keyCode == android.view.KeyEvent.KEYCODE_MENU)
        }
    }
    DisposableEffect(focus.runtime, focus.scope, active) {
        val scope = focus.scope
        if (active && scope != null) focus.runtime?.interceptKeys(scope) { intercept.value(it) }
        onDispose { if (scope != null) focus.runtime?.interceptKeys(scope, null) }
    }

    val focusModifier: @Composable (String) -> Modifier = { key ->
        focus.leaf(key, action = { openPeek(key) }) { graph.edge(key, it) }
    }

    val visualizerStyle = remember { Prefs.visualizerStyle }
    val waveformMode = visualizerStyle == VisualizerStyle.WAVEFORM
    val waveform = rememberTrackWaveform(
        app.container.waveforms, currentItem, enabled = waveformMode
    )
    val lyricsFraction by animateFloatAsState(
        // Ambient mode puts the lyrics on screen too, when the track has any.
        targetValue = if (showLyrics || (ambientHidden && ambientHasLyrics == true)) 1f else 0f,
        animationSpec = AuraMotion.scheme.slowEffectsSpec(),
        label = "npVisualizerLyrics"
    )

    val colors = MaterialTheme.colorScheme
    Box(
        dispatch
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(lerp(colors.artworkWash, colors.background, dimFraction), colors.surface)))
    ) {
        // First child: behind the cover, the controls and the lyrics.
        Visualizer(
            style = visualizerStyle,
            tap = app.container.audioTap,
            isPlaying = isPlaying,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(AuraSizes.visualizerHeight),
            alpha = { nowPlayingVisualizerAlpha(hudAlpha, lyricsFraction, dimFraction) }
        )
        Column(Modifier.fillMaxSize()) {
            // Column, not Box: the top row emits its pills AND the spacer below
            // them. A Box stacks children — the spacer overlapped the pill row
            // and never took vertical space, so the bar sat on the album cover
            // with a zero gap no matter how large the spacer was.
            Column(
                Modifier
                    .padding(
                        start = if (showLyrics) 0.dp else AuraSpacing.npHorizontal,
                        end = if (showLyrics) 0.dp else AuraSpacing.npHorizontal,
                        top = if (showLyrics) 0.dp else AuraSpacing.xl
                    )
                    .graphicsLayer { alpha = if (showLyrics) 1f else hudAlpha }
            ) {
                NowPlayingTopRow(
                    visible = true,
                    lyricsMode = showLyrics,
                    item = currentItem,
                    onBack = { if (showLyrics) closeLyrics() else onBack() },
                    onOpenQueue = {
                        resumeKey = "queue"
                        onOpenQueue()
                    },
                    onFindLyrics = if (providerSource != null && currentItem != null) {
                        {
                            modalReturn = "provider"
                            findLyricsOpen = true
                        }
                    } else null,
                    onToggleLyrics = {
                        if (showLyrics) closeLyrics() else {
                            enterLyrics = true
                            showLyrics = true
                        }
                    },
                    focusModifier = focusModifier,
                    onAddToPlaylist = {
                        modalReturn = "playlist"
                        ContextMenuHost.openPicker(listOf(it))
                    }
                )
            }

            AnimatedContent(
                targetState = showLyrics,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    fadeIn(AuraMotion.scheme.fastEffectsSpec()) togetherWith
                        fadeOut(AuraMotion.scheme.fastEffectsSpec())
                },
                label = "nowPlayingFace"
            ) { lyricsMode ->
                val artworkVisibility = this
                DestinationFocusGate(active = lyricsMode == showLyrics) {
                    if (lyricsMode) {
                        Box(Modifier.fillMaxSize()) {
                            key(lyricsRevision) {
                                LyricsPane(
                                    app,
                                    player,
                                    headerReturn = focus.id("lyrics"),
                                    enterOnCurrentLine = showLyrics && active && windowActive && enterLyrics,
                                    onEntryDispatched = { enterLyrics = false },
                                    onTargets = { line, timing ->
                                        if (showLyrics) {
                                            lyricEntry = line
                                            timingEntry = timing
                                        }
                                    },
                                    onAvailability = { lyricsViewHasLyrics = it },
                                    onSynced = { lyricsViewSynced = it }
                                )
                            }
                            // Album art + song details, bottom-left, ALWAYS visible —
                            // draws over the lyric lines once the controls hide.
                            NowPlayingChip(
                                currentItem = currentItem,
                                artworkUrl = artwork?.url(session.serverUrl, maxWidth = 200),
                                placeholderKey = heroArtworkUrl,
                                artworkModifier = lyricsArtworkKey?.let {
                                    Modifier.sharedArtwork(it, artworkVisibility)
                                } ?: Modifier
                            )
                        }
                    } else {
                        BoxWithConstraints(
                            Modifier.fillMaxSize().padding(horizontal = AuraSpacing.npHorizontal)
                                .padding(bottom = if (waveformMode) AuraSpacing.sm else AuraSpacing.xl)
                        ) {
                            // Ambient with the lyrics CONFIRMED absent: slide the whole
                            // cover block (art plus the info under it) to the horizontal
                            // centre of the screen instead of leaving the right half
                            // empty. An offset, not a re-layout — the HUD column behind
                            // keeps its exact size, so waking the HUD never reflows the
                            // title or the transport.
                            val ambientSlide by animateDpAsState(
                                targetValue = if (ambientExtrasVisible && ambientHasLyrics == false) {
                                    ((maxWidth - AuraSizes.artworkLarge) / 2).coerceAtLeast(0.dp)
                                } else 0.dp,
                                animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
                                label = "npAmbientCoverSlide"
                            )
                            Row(Modifier.fillMaxSize()) {
                                // Cover column: the artwork plus the ambient info block
                                // that fades in UNDER it while the HUD fades out. This
                                // replaces the old bottom-left chip, whose mini cover made
                                // ambient mode show the same album art twice.
                                // Without artwork the column takes no row width, so
                                // the ambient info composing in or out never resizes
                                // the weighted HUD beside it; the info draws past it.
                                Column(
                                    Modifier
                                        .offset(x = ambientSlide)
                                        .then(
                                            if (artwork == null) {
                                                Modifier.width(0.dp).wrapContentWidth(Alignment.Start, unbounded = true)
                                            } else Modifier
                                        )
                                ) {
                                    if (artwork != null) {
                                        // Motion artwork for the playing album when the source provides it.
                                        // Elsewhere this is exactly the still cover it always was.
                                        MotionArtwork(
                                            itemId = artwork.itemId,
                                            posterModel = artworkRequest(
                                                heroArtworkUrl,
                                                placeholderKey = artwork.url(session.serverUrl, maxWidth = 480)
                                            ),
                                            contentDescription = currentItem?.name,
                                            playing = isPlaying,
                                            modifier = Modifier
                                                .width(AuraSizes.artworkLarge)
                                                .height(AuraSizes.artworkLarge)
                                                .then(
                                                    lyricsArtworkKey?.let {
                                                        Modifier.sharedArtwork(it, artworkVisibility)
                                                    } ?: Modifier
                                                )
                                                .then(
                                                    when {
                                                        LocalArtworkTransition.current == null -> Modifier.clip(AuraShapes.card)
                                                        fromRail ->
                                                            Modifier.sharedArtwork(railArtworkKey(currentItem.id), AuraShapes.cardRadius)
                                                        artwork.itemId == currentItem?.albumId ->
                                                            Modifier.sharedArtwork(artwork.itemId, AuraShapes.cardRadius)
                                                        else -> Modifier.clip(AuraShapes.card)
                                                    }
                                                )
                                                .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh)
                                        )
                                    }
                                    // Ambient info, always under the cover slot — a track
                                    // with no artwork still shows its title/artist here
                                    // (the old chip never depended on art either).
                                    if (ambientExtrasVisible) {
                                        Column(
                                            Modifier
                                                .width(AuraSizes.artworkLarge)
                                                .graphicsLayer { alpha = 1f - hudAlpha }
                                                .padding(top = AuraSpacing.md)
                                        ) {
                                            // Same shrink-then-marquee treatment as the
                                            // full Now Playing title.
                                            AutoFitMarqueeText(
                                                text = currentItem?.name ?: "",
                                                widthCap = AuraSizes.artworkLarge,
                                                sizes = AuraTypography.chipTitleFit,
                                                color = colors.onSurface
                                            )
                                            Spacer(Modifier.height(AuraSpacing.xxs))
                                            androidx.tv.material3.Text(
                                                currentItem?.artistNames ?: "",
                                                color = colors.onSurfaceVariant,
                                                fontSize = AuraTypography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                Column(
                                    Modifier
                                        .weight(1f)
                                        .padding(
                                            start = AuraSpacing.xxl,
                                            top = if (waveformMode) 0.dp else AuraSpacing.npTitleTop
                                        )
                                        .graphicsLayer { alpha = hudAlpha }
                                ) {
                                    // Big title: shrink to fit, then marquee. Available width
                                    // comes from the row's weight(1f) column.
                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                        AutoFitMarqueeText(
                                            text = currentItem?.name ?: stringResource(R.string.np_nothing_playing),
                                            widthCap = maxWidth,
                                            sizes = AuraTypography.npTitleFit,
                                            color = colors.onSurface
                                        )
                                    }
                                    // Album / artist lines open their detail screens.
                                    albumItem?.let { ab ->
                                        JumpText(tag = "album", text = ab.name.ifBlank { stringResource(R.string.kind_album) }, focusModifier("album")) {
                                            resumeKey = "album"
                                            onOpenAlbum(ab)
                                        }
                                    }
                                    artistItem?.let { ar ->
                                        JumpText(tag = "artist", text = ar.name.ifBlank { stringResource(R.string.kind_artist) }, focusModifier("artist")) {
                                            resumeKey = "artist"
                                            onOpenArtist(ar)
                                        }
                                    }
                                    Spacer(Modifier.height(if (waveformMode) AuraSpacing.xs else AuraSpacing.xl))
                                    LiveTransportBar(
                                        player = player,
                                        isPlaying = isPlaying,
                                        focusModifier = focusModifier,
                                        favorite = currentItem?.let { app.container.session.favorites.isFavorite(it) } == true,
                                        onToggleFavorite = currentItem?.let { cur ->
                                            {
                                                app.container.mutations.scope.launch {
                                                    app.container.media.toggleFavorite(cur)
                                                }
                                            }
                                        },
                                        // Track radio: re-seed an Instant Mix from the
                                        // CURRENT track through the shared Mixes entry
                                        // point (the request itself is not reimplemented).
                                        onRadio = currentItem?.let { seed ->
                                            {
                                                npScope.launch {
                                                    Mixes.playMix(
                                                        media = app.container.media,
                                                        player = player,
                                                        kind = Mixes.Kind.TRACK,
                                                        seed = seed
                                                    )
                                                }
                                            }
                                        },
                                        dimMode = dimMode,
                                        onToggleDimMode = {
                                            dimMode = !dimMode
                                            Prefs.nowPlayingDimMode = dimMode
                                        },
                                        waveform = waveform,
                                        waveformMode = waveformMode
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // Ambient extras (track view only): the HUD's own info column fades to
        // nothing, so the cover column carries the track info under the art
        // and this right-hand pane carries the LYRICS when any exist. When the
        // pane confirms there are none, the cover instead slides to the screen
        // centre (ambientSlide above) — no empty right half.
        if (!showLyrics && ambientExtrasVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 1f - hudAlpha }
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .fillMaxWidth(0.46f)
                        .padding(end = AuraSpacing.npHorizontal)
                ) {
                    key(lyricsRevision) {
                        // onAvailability: "no lyrics" confirms the centre slide;
                        // "has lyrics" keeps the cover left with this pane as
                        // the right half of the ambient view.
                        LyricsPane(
                            app,
                            player,
                            ambient = true,
                            onAvailability = { ambientHasLyrics = it },
                            onSynced = { ambientSynced = it }
                        )
                    }
                }
            }
        }
        // Queue peek (B14): the LAST child of the screen-root Box, so it draws
        // over the lower part of the screen — including the transport row that
        // opened it — and never in place of the full queue screen, which the
        // Queue button still opens.
        if (peekSize > 0) {
            QueuePeekOverlay(
                upcoming = upcoming.take(peekSize),
                total = upcoming.size,
                focusToken = peekFocusToken,
                graceUntil = peekGraceUntil,
                onExtend = { extendPeek() },
                onCollapse = {
                    // 5 -> 3 -> closed, so UP mirrors DOWN instead of throwing
                    // the whole list away from the extended state.
                    if (peekSize > 3) {
                        peekSize = 3
                        android.util.Log.d("AURA_PEEK", "open=3 index=$queueIndexState")
                    } else {
                        closePeek()
                    }
                },
                onJump = { row ->
                    val qIndex = upcomingEntries.getOrNull(row)?.index ?: return@QueuePeekOverlay
                    android.util.Log.d("AURA_PEEK", "jump index=$qIndex")
                    closePeek(log = false)
                    player.skipToQueue(qIndex)
                },
                entryKeys = upcomingEntries.take(peekSize).map { queued ->
                    playOrder.firstOrNull { it.queueIndex == queued.index }?.id?.toString()
                        ?: "${queued.value.id}:${queued.index}"
                }
            )
        }
        if (findLyricsOpen && providerSource != null && currentItem != null) {
            ProviderLyricsDialog(
                source = providerSource,
                track = currentItem,
                onDismiss = { findLyricsOpen = false },
                onSaved = {
                    findLyricsOpen = false
                    lyricsRevision++
                    if (!showLyrics) lyricsExitKey = "provider"
                    showLyrics = true
                }
            )
        }
    }
}

/**
 * Full strength in ambient mode, quieter behind the controls and quieter still
 * behind the lyrics, where text has to stay readable; dim mode halves it all.
 */
internal fun nowPlayingVisualizerAlpha(hudAlpha: Float, lyricsFraction: Float, dimFraction: Float): Float {
    val track = 0.85f + (0.4f - 0.85f) * hudAlpha
    return (track + (0.25f - track) * lyricsFraction) * (1f - 0.5f * dimFraction)
}

/** Clickable "jump to album/artist" line with a clear focus state. */
@Composable
private fun JumpText(tag: String, text: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            // Pill padding hangs into the gutter so text aligns with the title.
            .offset(x = -AuraSpacing.sm)
            .padding(top = AuraSpacing.xs)
            .clip(AuraShapes.control)
            .background(if (focused) colors.secondaryContainer else Color.Transparent)
            .border(
                width = if (focused) AuraSizes.focusBorderLoud else 0.dp,
                color = if (focused) colors.primary else Color.Transparent,
                shape = AuraShapes.control
            )
            // Before the focus target, like every other focusable in the app.
            .onFocusChanged {
                android.util.Log.d("AURA_NAV", "jump focus $tag focused=${it.isFocused}")
                focused = it.isFocused
            }
            .clickable(onClickLabel = tag) { onClick() }
            .padding(horizontal = AuraSpacing.sm, vertical = AuraSpacing.xs)
    ) {
        androidx.tv.material3.Text(text, fontSize = AuraTypography.subtitle, color = if (focused) colors.onSecondaryContainer else colors.primary)
    }
}
