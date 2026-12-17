package com.hans.aura.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Genre
import com.hans.aura.model.MediaItem
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.LocalArtworkSource
import com.hans.aura.ui.common.artistArtworkKey
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.contextMenuKeys
import com.hans.aura.ui.common.sharedArtistPortrait
import com.hans.aura.ui.common.sharedArtwork
import com.hans.aura.ui.common.url
import com.hans.aura.ui.nowplaying.AtmosBadge
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraDynamicTheme
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.ui.theme.artworkWash
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import com.hans.aura.R

/**
 * Non-focusable live-preview hero banner at the top of Home: crossfades
 * backdrop art, metadata, and subtle tonal wash as D-pad focus moves.
 */
@Composable
internal fun HomeLivePreviewHero(
    item: MediaItem,
    serverUrl: String,
    isAtmos: Boolean,
    shareArtwork: Boolean
) {
    val art = item.artwork
    AuraDynamicTheme(art?.url(serverUrl, maxWidth = 240)) {
        val colors = MaterialTheme.colorScheme
        val wash = colors.artworkWash

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AuraSpacing.screenHorizontal)
                // 200dp fits the worst case — eyebrow + DD+ ATMOS badge, a
                // TWO-line headlineLarge title and the artist line (~188dp) —
                // with margin. At 184dp a long title pushed the "ALBUM · 2025"
                // row out through the top of the banner.
                .height(200.dp)
                .clip(AuraShapes.cardHero)
                .background(Brush.horizontalGradient(listOf(wash, colors.surface)))
                .border(AuraSizes.hairline, AuraColors.FocusedFillSubtle, AuraShapes.cardHero)
        ) {
            AnimatedContent(
                targetState = item,
                transitionSpec = {
                    fadeIn(AuraMotion.scheme.defaultEffectsSpec()) togetherWith
                        fadeOut(AuraMotion.scheme.defaultEffectsSpec())
                },
                label = "heroArt",
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxWidth(0.55f)
                    .fillMaxHeight()
            ) { preview ->
                val url = preview.artwork?.url(serverUrl, maxWidth = 720)
                if (url != null) {
                    val glide = if (shareArtwork && preview == item && preview !is Track) {
                        val artworkKey = if (preview is Artist) artistArtworkKey(preview.id) else preview.id
                        Modifier.sharedArtwork(artworkKey, 0.dp)
                    } else Modifier
                    AsyncImage(
                        model = artworkRequest(url),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().then(glide)
                    )
                }
            }
            // Horizontal readability scrim so bright covers never wash out text.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to wash,
                            0.45f to wash.copy(alpha = 0.92f),
                            0.75f to colors.background.copy(alpha = 0.55f),
                            1.0f to colors.background.copy(alpha = 0.25f)
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth(0.68f)
                    .padding(horizontal = AuraSpacing.xl, vertical = AuraSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(AuraSpacing.xs)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
                ) {
                    val typeLabel = when (item) {
                        is Album -> item.year?.let { stringResource(R.string.home_hero_album_year, it.toString()) }
                            ?: stringResource(R.string.home_hero_album)
                        is Artist -> stringResource(R.string.home_hero_artist)
                        is Playlist -> stringResource(R.string.home_hero_playlist)
                        is Track -> stringResource(R.string.home_hero_track)
                        is Genre -> ""
                    }
                    androidx.tv.material3.Text(
                        text = typeLabel,
                        color = colors.primary,
                        fontSize = AuraTypography.caption,
                        fontWeight = FontWeight.Bold
                    )
                    if (isAtmos) {
                        AtmosBadge()
                    }
                }
                androidx.tv.material3.Text(
                    text = item.name,
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when (item) {
                    is Album -> item.albumArtist ?: item.artistNames
                    is Track -> listOfNotNull(item.artistNames.takeIf { it.isNotBlank() }, item.album).joinToString(" · ")
                    is Playlist -> item.childCount?.let { pluralStringResource(R.plurals.home_hero_playlist_tracks, it, it) }
                        ?: stringResource(R.string.kind_playlist)
                    is Artist -> ""
                    is Genre -> ""
                }
                if (subtitle.isNotBlank()) {
                    androidx.tv.material3.Text(
                        text = subtitle,
                        color = colors.onSurfaceVariant,
                        fontSize = AuraTypography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Compact 2x4 Quick-Access shortcut grid below the Home hero. */
@Composable
internal fun QuickAccessGrid(
    items: List<MediaItem>,
    serverUrl: String,
    atmosAlbumIds: Set<String>,
    slots: List<HomeFocusSlot>,
    focus: HomeFocusBindings,
    onOpen: (MediaItem, Long) -> Unit,
    onLongPress: (MediaItem) -> Unit
) {
    val rows = items.take(8).chunked(4)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AuraSpacing.screenHorizontal),
        verticalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
    ) {
        rows.forEachIndexed { lane, rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
            ) {
                rowItems.forEachIndexed { column, item ->
                    val slot = slots[lane * 4 + column]
                    key(slot.key) {
                        QuickAccessTile(
                            item = item,
                            serverUrl = serverUrl,
                            isAtmos = item.id in atmosAlbumIds || (item as? Track)?.albumId in atmosAlbumIds,
                            onLongPress = { onLongPress(item) },
                            onClick = { token -> onOpen(item, token) },
                            modifier = Modifier.weight(1f).then(focus.modifier(slot))
                        )
                    }
                }
                repeat(4 - rowItems.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun QuickAccessTile(
    item: MediaItem,
    serverUrl: String,
    isAtmos: Boolean,
    onLongPress: () -> Unit,
    onClick: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = AuraMotion.scheme.fastSpatialSpec(),
        label = "quickTileScale"
    )
    val bg by animateColorAsState(
        targetValue = if (focused) SurfaceHigh else Surface,
        animationSpec = AuraMotion.scheme.fastEffectsSpec(),
        label = "quickTileBg"
    )
    val thumbShape = if (item is Artist) CircleShape else RoundedCornerShape(8.dp)
    val artworkToken = currentCompositeKeyHashCode
    val shareArtwork = LocalArtworkSource.current?.value == artworkToken
    val artUrl = item.artwork?.url(serverUrl, maxWidth = 480)

    Row(
        modifier = modifier
            .height(64.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(AuraShapes.quickTile)
            .background(bg)
            .then(
                if (focused) Modifier.border(AuraSizes.focusBorder, Accent, AuraShapes.quickTile)
                else Modifier.border(AuraSizes.hairline, AuraColors.FocusedFillSubtle, AuraShapes.quickTile)
            )
            .contextMenuKeys(
                onLongPress,
                openOnMenuKey = item is Album || item is Track
            )
            .onFocusChanged {
                focused = it.isFocused
            }
            .clickable { onClick(artworkToken) }
            .padding(AuraSpacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (artUrl != null) {
            val artworkModifier = when {
                !shareArtwork || item is Track -> Modifier.clip(thumbShape)
                item is Artist -> Modifier.sharedArtistPortrait(item.id)
                else -> Modifier.sharedArtwork(item.id, 8.dp)
            }
            AsyncImage(
                model = artworkRequest(artUrl),
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .then(artworkModifier)
                    .background(SurfaceHigh)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(thumbShape)
                    .background(SurfaceHigh),
                contentAlignment = Alignment.Center
            ) {
                androidx.tv.material3.Text(
                    item.name.take(1).uppercase(),
                    color = TextSecondary,
                    fontSize = AuraTypography.subtitle
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = AuraSpacing.sm)
        ) {
            androidx.tv.material3.Text(
                text = item.name,
                color = TextPrimary,
                fontSize = AuraTypography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isAtmos) {
            Box(
                Modifier
                    .padding(end = AuraSpacing.xs)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Accent)
            )
        }
    }
}
