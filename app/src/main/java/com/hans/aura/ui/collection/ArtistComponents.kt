package com.hans.aura.ui.collection

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.hans.aura.R
import com.hans.aura.model.Artist
import com.hans.aura.ui.common.BioFocus
import com.hans.aura.ui.common.BioPreview
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.filterPillShape
import com.hans.aura.ui.common.sharedArtistPortrait
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Canvas
import com.hans.aura.ui.theme.TextPrimary

internal enum class ArtistTab(@param:StringRes val label: Int) {
    DISCOGRAPHY(R.string.artist_tab_discography),
    POPULAR(R.string.artist_tab_popular),
    SIMILAR(R.string.artist_tab_similar)
}

internal fun artistAvailableTabs(
    visibleAlbums: List<*>,
    visibleTracks: List<*>,
    similarArtists: List<*>,
    albumsError: Any?,
    topTracksError: Any?,
    similarError: Any?
): List<ArtistTab> = buildList {
    if (
        visibleAlbums.isNotEmpty() || albumsError != null ||
        (visibleTracks.isEmpty() && topTracksError == null &&
            similarArtists.isEmpty() && similarError == null)
    ) {
        add(ArtistTab.DISCOGRAPHY)
    }
    if (visibleTracks.isNotEmpty() || topTracksError != null) add(ArtistTab.POPULAR)
    if (similarArtists.isNotEmpty() || similarError != null) add(ArtistTab.SIMILAR)
}

internal fun <T : Any> activeArtistTabError(
    tab: ArtistTab,
    albumsError: T?,
    topTracksError: T?,
    similarError: T?,
    fallbackError: T?
): T? = when (tab) {
    ArtistTab.DISCOGRAPHY -> albumsError
    ArtistTab.POPULAR -> topTracksError
    ArtistTab.SIMILAR -> similarError
} ?: fallbackError

internal val artistGridCardSize = 176.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtistProfilePane(
    shownArtist: Artist,
    artUrl: String?,
    logoUrl: String?,
    bio: String?,
    bioFocus: BioFocus,
    showAtmos: Boolean,
    atmosView: Boolean,
    focus: @Composable (String) -> Modifier,
    onPlayRadio: () -> Unit,
    onToggleAtmos: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxHeight(),
        verticalArrangement = Arrangement.Top
    ) {
        if (artUrl != null) {
            AsyncImage(
                model = artworkRequest(artUrl),
                contentDescription = shownArtist.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(180.dp)
                    .sharedArtistPortrait(shownArtist.id)
                    .background(androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh)
            )
            Spacer(Modifier.height(AuraSpacing.md))
        }
        ArtistTitle(shownArtist.name, logoUrl)
        bio?.let { text ->
            BioPreview(text, bioFocus.PreviewModifier(focus(DetailBio)), bioFocus::show)
        }
        Spacer(Modifier.height(AuraSpacing.md))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AuraSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
        ) {
            ArtistRadioButton(
                modifier = focus("radio"),
                onClick = onPlayRadio
            )
            if (showAtmos) {
                com.hans.aura.ui.common.AtmosFilterPill(
                    selected = atmosView,
                    onClick = onToggleAtmos,
                    modifier = focus("atmos")
                )
            }
            androidx.tv.material3.Button(
                modifier = focus(DetailBack),
                onClick = onBack
            ) {
                androidx.tv.material3.Text(stringResource(R.string.action_back))
            }
        }
    }
}

@Composable
internal fun ArtistGrid(
    state: LazyGridState,
    content: LazyGridScope.() -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            vertical = AuraMotion.artworkFocusInset(artistGridCardSize),
            horizontal = AuraSpacing.xs
        ),
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md),
        verticalArrangement = Arrangement.spacedBy(AuraSpacing.lg)
    ) {
        content()
        item { Spacer(Modifier.height(AuraSizes.bottomBarClearance)) }
    }
}

@Composable
internal fun ArtistTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = filterPillShape(selected, focused)
    val fill by animateColorAsState(
        if (focused) AuraColors.FocusedFill else AuraColors.PillBackground,
        animationSpec = AuraMotion.scheme.fastEffectsSpec(),
        label = "artistTabFill"
    )
    val borderColor = when {
        focused -> TextPrimary
        selected -> Color.Transparent
        else -> AuraColors.FocusedFillSubtle
    }
    Box(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .background(if (selected) colors.secondaryContainer else fill)
            .border(if (focused) AuraSizes.focusBorder else AuraSizes.hairline, borderColor, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs)
    ) {
        androidx.tv.material3.Text(
            text = label,
            color = when {
                selected -> colors.onSecondaryContainer
                else -> colors.onSurface
            },
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
internal fun ArtistTitle(name: String, logoUrl: String?) {
    if (logoUrl != null) {
        val context = LocalContext.current
        val request = remember(context, logoUrl) {
            ImageRequest.Builder(context)
                .data(logoUrl)
                .size(640, 160)
                .bitmapConfig(android.graphics.Bitmap.Config.ARGB_8888)
                .build()
        }
        val painter = rememberAsyncImagePainter(request)
        if (painter.state is AsyncImagePainter.State.Success) {
            Image(
                painter = painter,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                modifier = Modifier.widthIn(max = 320.dp).height(64.dp)
            )
            return
        }
    }
    androidx.tv.material3.Text(name, style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
}

@Composable
internal fun ArtistRadioButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(if (focused) TextPrimary else colors.primary)
            .border(3.dp, if (focused) TextPrimary else Color.Transparent, shape)
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        androidx.tv.material3.Text(
            stringResource(R.string.action_radio),
            color = if (focused) Canvas else colors.onPrimary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
    }
}
