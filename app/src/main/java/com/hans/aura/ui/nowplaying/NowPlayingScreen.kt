@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.nowplaying

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.VisualizerStyle
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Track
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.DestinationFocusGate
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.VolumeControlDialog
import com.hans.aura.ui.common.navigationKeyCode
import com.hans.aura.ui.common.url
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraDynamicTheme
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.artworkWash
import com.hans.aura.ui.visualizer.Visualizer
import com.hans.aura.ui.visualizer.rememberTrackWaveform
import kotlinx.coroutines.delay

/**
 * Now Playing route: state, the dynamic colour wash, focus entry and the
 * track-vs-lyrics branch. The chrome itself lives in
 * [NowPlayingTopRow] / [TransportBar] / [NowPlayingChip] / [QueuePeekOverlay]
 * and the faces in [NowPlayingFaces.kt].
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
    val npScope = rememberCoroutineScope()

    LaunchedEffect(showLyrics) { MirrorServer.publishLyrics(showLyrics) }
    DisposableEffect(Unit) {
        onDispose { MirrorServer.publishLyrics(false) }
    }

    val currentItem = item
    val artwork = currentItem?.albumArtwork
    val heroArtworkUrl = artwork?.url(session.serverUrl, maxWidth = 800)
    val lyricsArtworkKey = artwork?.let { "lyrics:${it.itemId}" }
    val providerSource = MusicSources.current?.takeIf { it.supportsProviderLyrics }
    var findLyricsOpen by remember(currentItem?.id) { mutableStateOf(false) }
    var lyricsRevision by remember(currentItem?.id) { mutableIntStateOf(0) }

    val albumItem = currentItem?.let { cur ->
        cur.albumId?.let { aid -> Album(id = aid, name = cur.album ?: "") }
    }
    val artistEntry = currentItem?.albumArtists?.firstOrNull()
        ?: currentItem?.artists?.firstOrNull()
    val artistItem = artistEntry?.let { Artist(id = it.id, name = it.name) }

    var dimMode by remember { mutableStateOf(Prefs.nowPlayingDimMode) }

    // Home Assistant volume bridge: an opt-in transport button plus the
    // interactive volume overlay it opens. Both render only when the bridge
    // is active AND the Now Playing control is switched on in Settings.
    val haVolume = app.container.haVolumeController
    val haState by haVolume.state.collectAsState()
    var volumeOpen by remember { mutableStateOf(false) }
    // Hoisted so the transport bar and the dialog's focus restore see the same
    // answer for whether the volume button is actually on screen.
    val showVolumeButton = haVolume.isNowPlayingControlActive()
    val dimFraction by animateFloatAsState(
        targetValue = if (dimMode) 1f else 0f,
        animationSpec = AuraMotion.scheme.slowEffectsSpec(),
        label = "npDim"
    )

    val ambientEnabled = remember { Prefs.ambientNowPlaying }
    var hudInteractionTick by remember { mutableIntStateOf(0) }
    var ambientHidden by remember { mutableStateOf(false) }
    var ambientHasLyrics by remember(currentItem?.id) { mutableStateOf<Boolean?>(null) }

    val queueIndexState by player.queueIndex.collectAsState()
    var peekSize by remember { mutableIntStateOf(0) }
    var peekFocusToken by remember { mutableIntStateOf(0) }
    var peekGraceUntil by remember { mutableLongStateOf(0L) }
    var peekOrigin by remember { mutableStateOf<String?>(null) }
    val upcomingEntries by player.upcoming.collectAsState()
    val upcoming = upcomingEntries.map { it.value }
    val playOrder by player.playOrder.collectAsState()
    val pickerOpen = ContextMenuHost.pickerTracks != null
    val graph = NowPlayingFocus(
        focus, currentItem != null, providerSource != null && currentItem != null,
        albumItem != null, artistItem != null, showLyrics, upcoming.isNotEmpty(),
        lyricEntry, timingEntry, hasVolume = showVolumeButton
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

    LaunchedEffect(findLyricsOpen, pickerOpen, volumeOpen, windowActive, active) {
        val origin = modalReturn ?: return@LaunchedEffect
        if (!findLyricsOpen && !pickerOpen && !volumeOpen && windowActive && active) {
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

    LaunchedEffect(upcoming.isEmpty(), peekSize) {
        if (peekSize > 0 && upcoming.isEmpty()) closePeek()
    }
    BackHandler(enabled = active && peekSize > 0) { closePeek() }
    LaunchedEffect(showLyrics) { if (showLyrics && peekSize > 0) closePeek() }

    LaunchedEffect(ambientEnabled, isPlaying, showLyrics, peekSize, findLyricsOpen, pickerOpen, volumeOpen, active, hudInteractionTick) {
        ambientHidden = false
        if (active && ambientEnabled && isPlaying && !showLyrics && peekSize == 0 && !findLyricsOpen && !pickerOpen && !volumeOpen) {
            delay(6_000L)
            ambientHidden = true
            android.util.Log.d("AURA_NP", "ambient=on")
        }
    }
    var lyricsViewHasLyrics by remember(currentItem?.id) { mutableStateOf(false) }
    var lyricsViewSynced by remember(currentItem?.id) { mutableStateOf(false) }
    var ambientSynced by remember(currentItem?.id) { mutableStateOf(false) }
    val lyricsOnScreen = if (showLyrics) lyricsViewHasLyrics else ambientHidden && ambientHasLyrics == true
    val syncedOnScreen = lyricsOnScreen && if (showLyrics) lyricsViewSynced else ambientSynced
    NowPlayingScreensaverSync(lyricsOnScreen = lyricsOnScreen, syncedOnScreen = syncedOnScreen)

    val hudAlpha by animateFloatAsState(
        targetValue = if (ambientHidden) 0f else 1f,
        animationSpec = AuraMotion.scheme.defaultEffectsSpec(),
        label = "npAmbientHudAlpha"
    )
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
                    onOpenQueue = { resumeKey = "queue"; onOpenQueue() },
                    onFindLyrics = if (providerSource != null && currentItem != null) {
                        { modalReturn = "provider"; findLyricsOpen = true }
                    } else null,
                    onToggleLyrics = {
                        if (showLyrics) closeLyrics() else { enterLyrics = true; showLyrics = true }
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
                        NowPlayingLyricsFace(
                            app = app,
                            player = player,
                            session = session,
                            currentItem = currentItem,
                            artwork = artwork,
                            heroArtworkUrl = heroArtworkUrl,
                            lyricsArtworkKey = lyricsArtworkKey,
                            lyricsRevision = lyricsRevision,
                            headerReturn = focus.id("lyrics"),
                            enterOnCurrentLine = showLyrics && active && windowActive && enterLyrics,
                            artworkVisibility = artworkVisibility,
                            onEntryDispatched = { enterLyrics = false },
                            onTargets = { line, timing ->
                                if (showLyrics) { lyricEntry = line; timingEntry = timing }
                            },
                            onAvailability = { lyricsViewHasLyrics = it },
                            onSynced = { lyricsViewSynced = it }
                        )
                    } else {
                        NowPlayingTrackFace(
                            app = app,
                            player = player,
                            session = session,
                            npScope = npScope,
                            currentItem = currentItem,
                            artwork = artwork,
                            heroArtworkUrl = heroArtworkUrl,
                            lyricsArtworkKey = lyricsArtworkKey,
                            albumItem = albumItem,
                            artistItem = artistItem,
                            isPlaying = isPlaying,
                            fromRail = fromRail,
                            ambientExtrasVisible = ambientExtrasVisible,
                            ambientHasLyrics = ambientHasLyrics,
                            hudAlpha = hudAlpha,
                            dimMode = dimMode,
                            waveform = waveform,
                            waveformMode = waveformMode,
                            artworkVisibility = artworkVisibility,
                            focusModifier = focusModifier,
                            onToggleDimMode = { dimMode = !dimMode },
                            onOpenAlbum = { resumeKey = "album"; onOpenAlbum(it) },
                            onOpenArtist = { resumeKey = "artist"; onOpenArtist(it) },
                            showVolumeButton = showVolumeButton,
                            volumeMuted = haState.muted == true,
                            onOpenVolume = { modalReturn = "volume"; volumeOpen = true }
                        )
                    }
                }
            }
        }
        if (!showLyrics && ambientExtrasVisible) {
            NowPlayingAmbientLyricsOverlay(
                app = app,
                player = player,
                lyricsRevision = lyricsRevision,
                hudAlpha = hudAlpha,
                onAvailability = { ambientHasLyrics = it },
                onSynced = { ambientSynced = it }
            )
        }
        NowPlayingOverlays(
            player = player,
            currentItem = currentItem,
            providerSource = providerSource,
            peekSize = peekSize,
            peekFocusToken = peekFocusToken,
            peekGraceUntil = peekGraceUntil,
            queueIndexState = queueIndexState,
            upcoming = upcoming,
            upcomingEntries = upcomingEntries,
            playOrder = playOrder,
            findLyricsOpen = findLyricsOpen,
            onExtendPeek = ::extendPeek,
            onSetPeekSize = { peekSize = it },
            onClosePeek = ::closePeek,
            onDismissFindLyrics = { findLyricsOpen = false },
            onProviderLyricsSaved = {
                findLyricsOpen = false
                lyricsRevision++
                if (!showLyrics) lyricsExitKey = "provider"
                showLyrics = true
            }
        )
        // Home Assistant volume overlay: last child of the screen-root Box so
        // it draws over the transport row (and the peek) and holds focus.
        // Dismissing restores focus to the Volume button that opened it (the
        // opener), falling back to play/pause only when the button is absent.
        if (volumeOpen) {
            VolumeControlDialog(
                controller = haVolume,
                origin = focus.id(if (showVolumeButton) "volume" else "play"),
                onDismiss = { volumeOpen = false }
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
