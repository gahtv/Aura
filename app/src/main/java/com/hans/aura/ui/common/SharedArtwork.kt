package com.hans.aura.ui.common

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateDp
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.request.ImageRequest
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes

/** Shared artwork host, absent outside destination navigation. */
internal val LocalArtworkTransition = compositionLocalOf<SharedTransitionScope?> { null }
/** Visibility of the owning destination entry. */
internal val LocalArtworkVisibility = compositionLocalOf<AnimatedVisibilityScope?> { null }
/** Whether this destination may accept focus. */
internal val LocalDestinationActive = compositionLocalOf { true }
/** Composition key of the selected artwork occurrence. */
internal val LocalArtworkSource = compositionLocalOf<MutableState<Long?>?> { null }
/** Corner endpoints for matching artwork within one transition host. */
internal val LocalArtworkCorners = compositionLocalOf<MutableMap<String, ArtworkCorners>?> { null }

internal class ArtworkCorners {
    val endpoints = mutableStateMapOf<Any, Dp>()

    fun otherRadius(endpoint: Any, fallback: Dp): Dp =
        endpoints.entries.firstOrNull { it.key !== endpoint }?.value ?: fallback
}

@Composable
internal fun artworkRequest(url: String?, placeholderKey: String? = url): ImageRequest {
    val context = LocalContext.current
    return remember(context, url, placeholderKey) {
        ImageRequest.Builder(context).data(url)
            .memoryCacheKey(url)
            .placeholderMemoryCacheKey(placeholderKey)
            .build()
    }
}

@Composable
internal fun DestinationFocusGate(
    active: Boolean,
    restoreFocus: Boolean = false,
    focusRequester: FocusRequester? = null,
    content: @Composable () -> Unit
) {
    val focusPolicy = when {
        !active -> Modifier.focusProperties { onEnter = { cancelFocusChange() } }
        restoreFocus -> Modifier.focusRestorer()
        else -> Modifier
    }
    Box(
        Modifier.fillMaxSize()
            .onPreviewKeyEvent { !active }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .then(focusPolicy)
            .focusGroup()
    ) { content() }
}

/** Shares an artwork tile by item ID, or preserves the modifier outside a host. */
@Composable
fun Modifier.sharedArtwork(key: String, cornerRadius: Dp): Modifier {
    val shared = LocalArtworkTransition.current ?: return this
    val visibility = LocalArtworkVisibility.current ?: return this
    val registry = LocalArtworkCorners.current ?: return this
    val corners = remember(registry, key) { registry.getOrPut(key) { ArtworkCorners() } }
    val endpoint = remember { Any() }
    DisposableEffect(corners, endpoint, cornerRadius) {
        registry[key] = corners
        corners.endpoints[endpoint] = cornerRadius
        onDispose {
            corners.endpoints.remove(endpoint)
            if (corners.endpoints.isEmpty()) registry.remove(key, corners)
        }
    }
    val otherRadius = corners.otherRadius(endpoint, cornerRadius)
    val radius by visibility.transition.animateDp(
        transitionSpec = { AuraMotion.scheme.defaultSpatialSpec() },
        label = "artworkCorners"
    ) { state ->
        if (state == EnterExitState.Visible) cornerRadius else otherRadius
    }
    return shared.artworkElement(this, key, visibility).clip(artworkCornerShape(radius))
}

internal fun artworkCornerShape(animatedRadius: Dp): RoundedCornerShape =
    RoundedCornerShape(animatedRadius.coerceAtLeast(0.dp))

@Composable
internal fun Modifier.sharedArtistPortrait(artistId: String): Modifier =
    sharedArtwork(artistArtworkKey(artistId), LocalArtworkVisibility.current).clip(CircleShape)

internal fun artistArtworkKey(artistId: String): String = "artist:$artistId"

internal fun railArtworkKey(trackId: String): String = "now-playing-rail:$trackId"

@Composable
internal fun Modifier.sharedRailThumbnail(trackId: String, visible: Boolean): Modifier {
    val scope = LocalArtworkTransition.current ?: return clip(AuraShapes.control)
    return with(scope) {
        sharedElementWithCallerManagedVisibility(
            sharedContentState = rememberSharedContentState(railArtworkKey(trackId)),
            visible = visible,
            boundsTransform = { _, _ -> AuraMotion.scheme.defaultSpatialSpec() }
        )
    }.clip(AuraShapes.card)
}

@Composable
internal fun Modifier.sharedArtwork(key: String, visibility: AnimatedVisibilityScope?): Modifier {
    val shared = LocalArtworkTransition.current ?: return this
    return if (visibility != null) shared.artworkElement(this, key, visibility) else this
}

@Composable
private fun SharedTransitionScope.artworkElement(
    modifier: Modifier,
    key: String,
    visibility: AnimatedVisibilityScope
): Modifier = modifier.sharedElement(
    sharedContentState = rememberSharedContentState(key),
    animatedVisibilityScope = visibility,
    boundsTransform = { _, _ -> AuraMotion.scheme.defaultSpatialSpec() }
)
