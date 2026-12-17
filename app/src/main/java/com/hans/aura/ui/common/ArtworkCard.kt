package com.hans.aura.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import com.hans.aura.R
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Genre
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

private val CardFocusedShape = RoundedCornerShape(AuraShapes.cardRadius - AuraSizes.focusBorder)

/** D-pad-focusable artwork card, circular for artists and rounded-square for albums/playlists. */
@Composable
fun ArtworkCard(
    item: MediaItem,
    serverUrl: String,
    size: Dp,
    badge: String? = null,
    menuInvoker: FocusRequester? = null,
    placeholder: (@Composable () -> Unit)? = null,
    onFocused: ((String) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
    favorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null,
    animate: Boolean = false,
    motionPriority: Int = 0,
    circular: Boolean = item is Artist,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val artworkSource = LocalArtworkSource.current
    val artworkToken = currentCompositeKeyHashCode
    val selectedArtwork = artworkSource?.value == artworkToken
    val sharedArtwork = when {
        circular && item is Artist && selectedArtwork -> Modifier.sharedArtistPortrait(item.id)
        circular -> Modifier.clip(CircleShape)
        selectedArtwork -> Modifier.sharedArtwork(item.id, AuraShapes.cardRadius)
        else -> Modifier.clip(AuraShapes.card)
    }
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) AuraMotion.artworkFocusedScale else 1f,
        animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
        label = "artworkFocusScale"
    )
    Column(
        horizontalAlignment = if (circular) Alignment.CenterHorizontally else Alignment.Start,
        modifier = modifier
            .focusTraceItem("artwork_card", item.id)
            .width(size)
            .zIndex(if (focused) 2f else 0f)
            .then(
                if (menuInvoker != null) Modifier.focusRequester(menuInvoker) else Modifier
            )
            .contextMenuKeys(
                onLongPress,
                menuInvoker,
                openOnMenuKey = item is Album || item is Track
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    artworkSource?.value = artworkToken
                    onFocused?.invoke(item.id)
                }
            }
            .clickable {
                artworkSource?.value = artworkToken
                onClick()
            }
            // Keep the spring inside the focus target so TV scrolling sees stable bounds.
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        val bg by animateColorAsState(
            if (focused) SurfaceHigh else Surface,
            animationSpec = AuraMotion.scheme.fastEffectsSpec(),
            label = "card"
        )
        val innerShape = if (circular) CircleShape else CardFocusedShape
        Box(
            modifier = Modifier
                .aspectRatio(1f)
                .then(sharedArtwork)
                .background(bg)
                .padding(if (focused) AuraSizes.focusBorder else 0.dp)
                .then(
                    if (focused) Modifier.clip(innerShape).border(
                        width = AuraSizes.focusBorderLoud,
                        color = colors.primary,
                        shape = innerShape
                    ) else Modifier
                )
        ) {
            val artwork = item.artwork
            if (artwork != null) {
                Box {
                    val still = artworkRequest(artwork.url(serverUrl, maxWidth = 480))
                    if (animate) {
                        MotionArtwork(
                            itemId = artwork.itemId,
                            posterModel = still,
                            contentDescription = item.name,
                            budgeted = true,
                            motionPriority = motionPriority,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        AsyncImage(
                            model = still,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    badge?.let { ArtworkBadge(it, Modifier.align(Alignment.BottomEnd)) }
                    if (favorite == true) {
                        HeartToggle(
                            favorite = favorite,
                            interactive = false,
                            modifier = Modifier.align(Alignment.TopEnd).padding(AuraSpacing.xxs)
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxSize().background(SurfaceHigh), Alignment.Center) {
                    placeholder?.invoke() ?: androidx.tv.material3.Text(
                        item.name.take(1).uppercase(),
                        fontSize = AuraTypography.display,
                        color = TextSecondary
                    )
                    badge?.let { ArtworkBadge(it, Modifier.align(Alignment.BottomEnd)) }
                }
            }
        }
        androidx.tv.material3.Text(
            item.name,
            color = TextPrimary,
            fontSize = AuraTypography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (circular) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth().padding(top = AuraSpacing.xs)
        )
        androidx.tv.material3.Text(
            subtitleOf(item),
            color = TextSecondary,
            fontSize = AuraTypography.caption,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (circular) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ArtworkBadge(label: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .padding(AuraSpacing.xxs)
            .background(colors.tertiaryContainer, AuraShapes.badge)
            .padding(horizontal = AuraSpacing.xxs, vertical = 2.dp)
    ) {
        androidx.tv.material3.Text(
            label,
            color = colors.onTertiaryContainer,
            fontSize = AuraTypography.caption,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun subtitleOf(item: MediaItem): String = when (item) {
    is Album -> item.albumArtist ?: item.artistNames.ifBlank { stringResource(R.string.kind_album) }
    is Artist -> stringResource(R.string.kind_artist)
    is Playlist -> stringResource(R.string.kind_playlist)
    is Track -> item.artistNames.ifBlank { "" }
    is Genre -> ""
}
