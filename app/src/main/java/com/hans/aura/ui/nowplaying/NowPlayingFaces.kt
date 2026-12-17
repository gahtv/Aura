package com.hans.aura.ui.nowplaying

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.Mixes
import com.hans.aura.data.Prefs
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Artwork
import com.hans.aura.model.Track
import com.hans.aura.playback.TrackWaveform
import com.hans.aura.ui.common.AutoFitMarqueeText
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalArtworkTransition
import com.hans.aura.ui.common.MotionArtwork
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.railArtworkKey
import com.hans.aura.ui.common.sharedArtwork
import com.hans.aura.ui.common.url
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun NowPlayingLyricsFace(
    app: AuraApp,
    player: PlayerConnection,
    session: SourceSessionSnapshot,
    currentItem: Track?,
    artwork: Artwork?,
    heroArtworkUrl: String?,
    lyricsArtworkKey: String?,
    lyricsRevision: Int,
    headerReturn: FocusId?,
    enterOnCurrentLine: Boolean,
    artworkVisibility: AnimatedVisibilityScope,
    onEntryDispatched: () -> Unit,
    onTargets: (FocusId?, FocusId?) -> Unit,
    onAvailability: (Boolean) -> Unit,
    onSynced: (Boolean) -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        key(lyricsRevision) {
            LyricsPane(
                app,
                player,
                headerReturn = headerReturn,
                enterOnCurrentLine = enterOnCurrentLine,
                onEntryDispatched = onEntryDispatched,
                onTargets = onTargets,
                onAvailability = onAvailability,
                onSynced = onSynced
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
}

@Composable
internal fun NowPlayingTrackFace(
    app: AuraApp,
    player: PlayerConnection,
    session: SourceSessionSnapshot,
    npScope: CoroutineScope,
    currentItem: Track?,
    artwork: Artwork?,
    heroArtworkUrl: String?,
    lyricsArtworkKey: String?,
    albumItem: Album?,
    artistItem: Artist?,
    isPlaying: Boolean,
    fromRail: Boolean,
    ambientExtrasVisible: Boolean,
    ambientHasLyrics: Boolean?,
    hudAlpha: Float,
    dimMode: Boolean,
    waveform: TrackWaveform?,
    waveformMode: Boolean,
    artworkVisibility: AnimatedVisibilityScope,
    focusModifier: @Composable (String) -> Modifier,
    onToggleDimMode: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    showVolumeButton: Boolean = false,
    volumeMuted: Boolean = false,
    onOpenVolume: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .padding(horizontal = AuraSpacing.npHorizontal)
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
            // that fades in UNDER it while the HUD fades out.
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
                                    fromRail && currentItem != null ->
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
                // with no artwork still shows its title/artist here.
                if (ambientExtrasVisible) {
                    Column(
                        Modifier
                            .width(AuraSizes.artworkLarge)
                            .graphicsLayer { alpha = 1f - hudAlpha }
                            .padding(top = AuraSpacing.md)
                    ) {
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
                    JumpText(
                        tag = "album",
                        text = ab.name.ifBlank { stringResource(R.string.kind_album) },
                        focusModifier("album")
                    ) { onOpenAlbum(ab) }
                }
                artistItem?.let { ar ->
                    JumpText(
                        tag = "artist",
                        text = ar.name.ifBlank { stringResource(R.string.kind_artist) },
                        focusModifier("artist")
                    ) { onOpenArtist(ar) }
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
                        onToggleDimMode()
                        Prefs.nowPlayingDimMode = !dimMode
                    },
                    waveform = waveform,
                    waveformMode = waveformMode,
                    showVolumeButton = showVolumeButton,
                    volumeMuted = volumeMuted,
                    onOpenVolume = onOpenVolume
                )
            }
        }
    }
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
        androidx.tv.material3.Text(
            text,
            fontSize = AuraTypography.subtitle,
            color = if (focused) colors.onSecondaryContainer else colors.primary
        )
    }
}
