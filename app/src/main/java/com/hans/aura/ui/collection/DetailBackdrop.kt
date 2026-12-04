package com.hans.aura.ui.collection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.tv.material3.MaterialTheme
import coil.compose.AsyncImage
import com.hans.aura.ui.theme.artworkWash

@Composable
internal fun DetailBackdrop(
    imageUrl: String?,
    imageAlpha: Float,
    washAlpha: Float,
    midAlpha: Float,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.artworkWash, colors.surface, colors.background)))
    ) {
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = imageAlpha,
                modifier = Modifier.fillMaxSize()
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to colors.artworkWash.copy(alpha = washAlpha),
                        0.45f to colors.background.copy(alpha = midAlpha),
                        1.0f to colors.background.copy(alpha = 0.94f)
                    )
                )
        )
        content()
    }
}
