package com.hans.aura.ui.nowplaying

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.hans.aura.data.LyricCredits
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Track
import com.hans.aura.ui.common.AutoFitMarqueeText
import com.hans.aura.ui.common.url
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import androidx.compose.ui.res.stringResource
import com.hans.aura.R

/** Empty state when Lyrics is opened with nothing playing. */
@Composable
internal fun NoTrackLyricsState() {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = AuraSpacing.npHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            stringResource(R.string.np_nothing_playing),
            color = TextPrimary,
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(AuraSpacing.xs))
        Text(
            stringResource(R.string.lyrics_nothing_playing_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * Empty state that reads as a real screen: the track's own metadata card plus
 * an explicit "no synced lyrics" line, and — when the online lookup is on and
 * came back empty — a hint that LRCLIB found nothing either.
 */
@Composable
internal fun NoLyricsState(
    item: Track?,
    webChecked: Boolean,
    webFound: Boolean,
    webEnabled: Boolean,
    instrumental: Boolean
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = AuraSpacing.npHorizontal),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
    ) {
        if (item != null) {
            LyricsTrackCard(item = item)
            Spacer(Modifier.height(AuraSpacing.lg))
        }
        androidx.tv.material3.Text(
            stringResource(if (instrumental) R.string.lyrics_instrumental else R.string.lyrics_none),
            color = TextPrimary,
            fontSize = AuraTypography.title
        )
        Spacer(Modifier.height(AuraSpacing.xs))
        androidx.tv.material3.Text(
            stringResource(
                when {
                    instrumental -> R.string.lyrics_instrumental_hint
                    !webEnabled -> R.string.lyrics_none_enable_web
                    webChecked && !webFound -> R.string.lyrics_none_web
                    else -> R.string.lyrics_searching_web
                }
            ),
            color = TextSecondary,
            fontSize = AuraTypography.bodySmall,
            textAlign = TextAlign.Center
        )
    }
}

/** Album art + title/artist/album card for the no-lyrics state (not focusable). */
@Composable
private fun LyricsTrackCard(item: Track) {
    val colors = MaterialTheme.colorScheme
    val artworkUrl = SourceQueries.session()?.let {
        item.artwork?.url(it.serverUrl, maxWidth = 240)
    }
    val shape = AuraShapes.card
    Row(
        Modifier
            .widthIn(max = AuraSizes.lyricCardWidth)
            .clip(shape)
            .background(AuraColors.CardScrim, shape)
            .padding(AuraSpacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (artworkUrl != null) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(AuraSizes.artworkChipLarge)
                    .clip(AuraShapes.card)
                    .background(SurfaceHigh)
            )
            Spacer(Modifier.width(AuraSpacing.md))
        }
        Column {
            AutoFitMarqueeText(
                text = item.name,
                widthCap = 340.dp,
                sizes = AuraTypography.lyricCardFit,
                color = TextPrimary
            )
            if (item.artistNames.isNotBlank()) {
                androidx.tv.material3.Text(
                    item.artistNames,
                    color = colors.primary,
                    fontSize = AuraTypography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            item.album?.takeIf { it.isNotBlank() }?.let { album ->
                androidx.tv.material3.Text(
                    album,
                    color = TextSecondary,
                    fontSize = AuraTypography.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun LyricCreditsFooter(credits: LyricCredits) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(
            start = AuraSpacing.screenHorizontal,
            end = AuraSpacing.screenHorizontal,
            top = AuraSpacing.lg
        ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (credits.writers.isNotEmpty()) {
            Text(
                text = stringResource(R.string.lyrics_written_by, credits.writers.joinToString()),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
        if (credits.transcribers.isNotEmpty()) {
            Text(
                text = stringResource(R.string.lyrics_transcribed_by, credits.transcribers.joinToString()),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
    }
}
