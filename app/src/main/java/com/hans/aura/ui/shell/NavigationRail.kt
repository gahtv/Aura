package com.hans.aura.ui.shell

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.hans.aura.R
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalArtworkTransition
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.artworkRequest
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.nav.StackEntry
import com.hans.aura.ui.common.FocusTrace
import com.hans.aura.ui.common.focusTraceItem
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.sharedRailThumbnail
import com.hans.aura.ui.common.url
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

internal enum class RailDestination(val screen: Screen, @param:StringRes val label: Int, val icon: Int) {
    Home(Screen.Home, R.string.rail_home, R.drawable.ic_nav_home),
    Library(Screen.Albums, R.string.rail_library, R.drawable.ic_library_music),
    Genres(Screen.Genres, R.string.rail_genres, R.drawable.ic_category),
    Liked(Screen.Liked, R.string.rail_liked, R.drawable.ic_favorite),
    Search(Screen.Search, R.string.rail_search, R.drawable.ic_nav_search),
    Settings(Screen.Settings, R.string.rail_settings, R.drawable.ic_nav_settings),
    NowPlaying(Screen.NowPlaying, R.string.rail_now_playing, R.drawable.ic_play_arrow);

    companion object {
        val mainEntries = entries.filterNot { it == NowPlaying }

        fun forStack(stack: List<Screen>): RailDestination = stack.asReversed()
            .firstNotNullOfOrNull { screen ->
                when {
                    NavSpec.isLibraryScreen(screen) -> Library
                    screen is Screen.Genre -> Genres
                    else -> entries.firstOrNull { it.screen == screen }
                }
            } ?: Home
    }
}

internal data class RailPlayback(
    val trackId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val isPlaying: Boolean
)

@Composable
internal fun rememberRailPlayback(player: PlayerConnection, serverUrl: String?): RailPlayback? {
    val item by player.current.collectAsState()
    val isPlaying by player.isPlaying.collectAsState()
    return remember(item, isPlaying, serverUrl) {
        item?.let { track ->
            RailPlayback(
                trackId = track.id,
                title = track.name,
                artist = track.artistNames,
                artworkUrl = serverUrl?.let { track.albumArtwork?.url(it, maxWidth = 480) },
                isPlaying = isPlaying
            )
        }
    }
}

internal val collapsedRailWidth = AuraSizes.minTarget + AuraSpacing.sm * 2
private val expandedWidth = 224.dp
private val entryHeight = AuraSizes.minTarget

@Composable
internal fun NavigationRailLayout(
    showRail: Boolean,
    selected: RailDestination,
    playback: RailPlayback?,
    onSelect: (RailDestination) -> Unit,
    insetContent: Boolean = true,
    backFocusesRail: Boolean = false,
    onBackToHome: (() -> Unit)? = null,
    artworkTransition: SharedTransitionScope? = null,
    shareRailArtwork: Boolean = false,
    railReturnFrom: StackEntry? = null,
    onRailReturn: (StackEntry) -> Unit = {},
    allowSpatialRailEntry: Boolean = true,
    contentFocus: FocusRequester = remember { FocusRequester() },
    railFocus: FocusRequester = remember { FocusRequester() },
    content: @Composable () -> Unit
) {
    val selectedFocus = remember { FocusRequester() }
    val nowPlayingFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val runtime = LocalFocusRuntime.current
    val explicitRailEntry = runtime?.let { remember(it) { RailEntryPermission() } }
    val railScope = remember(runtime) { runtime?.let { ScopeId(it.nextId()) } }
    DisposableEffect(runtime, railScope) {
        if (railScope != null) runtime?.registerScope(railScope, ScopeKind.Rail)
        onDispose { if (railScope != null) runtime?.unregisterScope(railScope) }
    }
    DisposableEffect(runtime, showRail, explicitRailEntry, selectedFocus) {
        if (runtime != null && showRail && explicitRailEntry != null) {
            runtime.openRail = { origin -> explicitRailEntry.allow(origin) { selectedFocus.requestFocus() } }
        }
        onDispose { runtime?.openRail = null }
    }
    LaunchedEffect(railReturnFrom, showRail) {
        if (showRail && railReturnFrom != null) {
            withFrameNanos { }
            if (explicitRailEntry == null) nowPlayingFocus.requestFocus()
            else explicitRailEntry.allow(explicitRailEntry.returnTarget) { nowPlayingFocus.requestFocus() }
            onRailReturn(railReturnFrom)
        }
    }
    val railAlpha by animateFloatAsState(
        if (showRail) 1f else 0f,
        AuraMotion.scheme.fastEffectsSpec(),
        label = "Rail visibility"
    )
    BackHandler(enabled = showRail && backFocusesRail) {
        if (explicitRailEntry == null) selectedFocus.requestFocus()
        else explicitRailEntry.allow(runtime?.actualTarget()) { selectedFocus.requestFocus() }
    }
    val returnToContent: () -> Boolean = {
        val origin = explicitRailEntry?.returnTarget
        if (railScope != null) runtime?.railFocused(railScope, false)
        val restoring = runtime?.returnFromRail(origin) {
            if (!contentFocus.requestFocus() && railScope != null) {
                runtime.railFocused(railScope, true)
            }
        } == true
        val returned = restoring || contentFocus.requestFocus()
        if (!returned && railScope != null) runtime?.railFocused(railScope, true)
        returned
    }
    // BACK on the rail of another top-level screen goes Home, so BACK alone
    // still reaches the screen that exits the app. Focus follows once Home is up.
    var returnAfterHome by remember { mutableStateOf(false) }
    LaunchedEffect(returnAfterHome, backFocusesRail, showRail) {
        if (!returnAfterHome) return@LaunchedEffect
        // Another rail selection or a screen without the rail made the request stale.
        if (backFocusesRail || !showRail) {
            returnAfterHome = false
            return@LaunchedEffect
        }
        try {
            withFrameNanos { }
            // Hand focus over only if it is still on the rail: Home's own recovery
            // or a modal may have taken it during that frame.
            if (runtime == null || (runtime.canEnterRail() && runtime.actualTarget()?.scope == railScope)) {
                returnToContent()
            }
        } finally {
            returnAfterHome = false
        }
    }
    val backFromRail: () -> Boolean = {
        if (backFocusesRail && onBackToHome != null) {
            returnAfterHome = true
            onBackToHome()
            true
        } else false
    }
    Box(Modifier.fillMaxSize()) {
        // Reserve only the icon column. Expansion overlays the page so it
        // doesn't remeasure the lists or move the focused content under the cursor.
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = if (showRail && insetContent) collapsedRailWidth else 0.dp)
                .focusRequester(contentFocus)
                .focusRestorer()
                .focusGroup()
                .onKeyEvent { event ->
                    if (explicitRailEntry == null || !showRail || !allowSpatialRailEntry ||
                        event.type != KeyEventType.KeyDown || event.key != Key.DirectionLeft
                    ) return@onKeyEvent false
                    if (runtime?.hasAuthoredDestinationReturn() == true) return@onKeyEvent false
                    explicitRailEntry.allow(runtime?.actualTarget()) { focusManager.moveFocus(FocusDirection.Left) }
                }
        ) { content() }

        // The thumbnail must remain measured after the rail chrome has faded:
        // the fullscreen cover uses it as the other endpoint of the glide.
        Box(
            Modifier.graphicsLayer { alpha = railAlpha }
                .then(if (showRail) Modifier else Modifier.clearAndSetSemantics {})
        ) {
            CompositionLocalProvider(LocalArtworkTransition provides artworkTransition) {
                NavigationRail(
                    active = showRail,
                    thumbnailVisible = showRail || !shareRailArtwork,
                    selected = selected,
                    playback = playback,
                    nowPlayingFocus = nowPlayingFocus,
                    selectedFocus = selectedFocus,
                    railFocus = railFocus,
                    explicitRailEntry = explicitRailEntry,
                    runtime = runtime,
                    railScope = railScope,
                    onSelect = onSelect,
                    onBack = backFromRail,
                    onReturnToContent = returnToContent
                )
            }
        }
    }
}

private class RailEntryPermission {
    var allowed = false
        private set
    private var source: FocusId? = null
    var returnTarget: FocusId? = null
        private set

    fun allow(origin: FocusId? = null, request: () -> Boolean): Boolean {
        allowed = true
        source = origin
        return try {
            request()
        } finally {
            allowed = false
            source = null
        }
    }

    fun recordEntry() {
        returnTarget = source
    }
}

@Composable
private fun NavigationRail(
    active: Boolean,
    thumbnailVisible: Boolean,
    selected: RailDestination,
    playback: RailPlayback?,
    nowPlayingFocus: FocusRequester,
    onSelect: (RailDestination) -> Unit,
    selectedFocus: FocusRequester,
    railFocus: FocusRequester,
    explicitRailEntry: RailEntryPermission?,
    runtime: FocusRuntime?,
    railScope: ScopeId?,
    onBack: () -> Boolean,
    onReturnToContent: () -> Boolean
) {
    var expanded by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val expansion by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = AuraMotion.scheme.defaultSpatialSpec(),
        label = "Navigation rail"
    )
    val progress = expansion.coerceIn(0f, 1f)
    val width = lerp(collapsedRailWidth, expandedWidth, progress)
    val labelAlpha = ((progress - 0.35f) / 0.65f).coerceIn(0f, 1f)

    BackHandler(enabled = expanded && active) {
        if (onBack()) return@BackHandler
        if (!onReturnToContent() && explicitRailEntry == null) {
            if (com.hans.aura.BuildConfig.DEBUG) {
                FocusTrace.because("cleared_failed_rail_return") { focusManager.clearFocus() }
            } else focusManager.clearFocus()
        }
    }
    if (progress > 0f) {
        Box(Modifier.fillMaxSize().background(AuraColors.NeutralScrim.copy(alpha = 0.55f * progress)))
    }
    Column(
        Modifier
            .width(width)
            .fillMaxHeight()
            .background(Surface)
            .focusTraceRegion("rail")
            .onFocusChanged {
                if (runtime != null && railScope != null) runtime.railFocused(railScope, it.hasFocus)
                if (com.hans.aura.BuildConfig.DEBUG && expanded != it.hasFocus) FocusTrace.rail(it.hasFocus)
                expanded = it.hasFocus
            }
            .focusRequester(railFocus)
            .focusProperties {
                onEnter = {
                    if (explicitRailEntry?.allowed == false || runtime?.canEnterRail() == false) cancelFocusChange()
                    else {
                        explicitRailEntry?.recordEntry()
                        if (requestedFocusDirection == FocusDirection.Left) selectedFocus.requestFocus()
                    }
                }
                onExit = {
                    if (requestedFocusDirection == FocusDirection.Up ||
                        requestedFocusDirection == FocusDirection.Down
                    ) cancelFocusChange()
                }
            }
            .focusRestorer()
            .focusGroup()
            .onPreviewKeyEvent {
                it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight && onReturnToContent()
            }
            .padding(horizontal = AuraSpacing.sm, vertical = AuraSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(AuraSpacing.sm)
    ) {
        Row(
            Modifier.height(entryHeight).clearAndSetSemantics {},
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.width(entryHeight), contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(32.dp).clip(AuraShapes.control)
                )
            }
            if (labelAlpha > 0f) {
                Text(
                    "Aura",
                    modifier = Modifier.graphicsLayer { alpha = labelAlpha },
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary,
                    maxLines = 1
                )
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(AuraSpacing.xxs)
        ) {
            RailDestination.mainEntries.forEach { destination ->
                RailItem(
                    destination = destination,
                    active = active,
                    selected = selected == destination,
                    labelAlpha = labelAlpha,
                    modifier = Modifier
                        .focusTraceItem(destination.name)
                        .focusProperties { canFocus = active }
                        .railTarget(runtime, railScope, destination, active)
                        .then(if (selected == destination) Modifier.focusRequester(selectedFocus) else Modifier),
                    onClick = { onSelect(destination) }
                )
            }
        }
        Box(
            Modifier.fillMaxWidth().height(AuraSizes.hairline)
                .background(TextSecondary.copy(alpha = 0.18f))
        )
        RailItem(
            destination = RailDestination.NowPlaying,
            active = active,
            thumbnailVisible = thumbnailVisible,
            selected = selected == RailDestination.NowPlaying,
            labelAlpha = labelAlpha,
            modifier = Modifier
                .focusTraceItem("NowPlaying")
                .focusProperties { canFocus = active }
                .railTarget(runtime, railScope, RailDestination.NowPlaying, active)
                .focusRequester(nowPlayingFocus)
                .then(if (selected == RailDestination.NowPlaying) Modifier.focusRequester(selectedFocus) else Modifier),
            playback = playback,
            onClick = { onSelect(RailDestination.NowPlaying) }
        )
    }
}

@Composable
private fun Modifier.railTarget(
    runtime: FocusRuntime?,
    scope: ScopeId?,
    destination: RailDestination,
    active: Boolean
): Modifier {
    if (runtime == null || scope == null || !active) return this
    fun id(entry: RailDestination) = FocusId(scope, RegionId("rail"), TargetKey(entry.name))
    return coordinatedFocusTarget(runtime, id(destination), ownsMovement = true) {
        val delta = when (it) {
            Dpad.Up -> -1
            Dpad.Down -> 1
            Dpad.Left -> return@coordinatedFocusTarget Edge.Stay
            else -> return@coordinatedFocusTarget Edge.DelegateToSystem
        }
        RailDestination.entries.getOrNull(destination.ordinal + delta)?.let { entry -> Edge.Move(id(entry)) }
            ?: Edge.Stay
    }
}

@Composable
private fun RailItem(
    destination: RailDestination,
    active: Boolean,
    selected: Boolean,
    labelAlpha: Float,
    modifier: Modifier = Modifier,
    playback: RailPlayback? = null,
    thumbnailVisible: Boolean = true,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    val fill = when {
        selected -> colors.primary
        focused -> AuraColors.FocusedFill
        else -> Color.Transparent
    }
    val ink = if (selected) colors.onPrimary else colors.onSurface
    val outline = if (focused) Modifier.border(AuraSizes.focusBorder, AuraColors.CursorRing, shape)
    else Modifier
    val label = stringResource(destination.label)
    val description = if (playback == null) label else listOfNotNull(
        label,
        playback.title,
        playback.artist.takeIf { it.isNotBlank() },
        stringResource(if (playback.isPlaying) R.string.rail_state_playing else R.string.rail_state_paused)
    ).joinToString()
    Row(
        modifier
            .fillMaxWidth()
            .height(entryHeight)
            .clip(shape)
            .background(fill)
            .then(outline)
            .onFocusChanged { focused = it.isFocused }
            .then(
                if (active) Modifier.semantics { contentDescription = description }
                    .selectable(selected = selected, role = Role.Tab, onClick = onClick)
                else Modifier
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(entryHeight).clearAndSetSemantics {},
            contentAlignment = Alignment.Center
        ) {
            if (playback == null) {
                Icon(painterResource(destination.icon), null, tint = ink, modifier = Modifier.size(24.dp))
            } else if (playback.artworkUrl == null) {
                PlayingEqualizerIndicator(playback.isPlaying, tint = ink)
            } else {
                Box(Modifier.size(36.dp)) {
                    AsyncImage(
                        model = artworkRequest(playback.artworkUrl),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().sharedRailThumbnail(playback.trackId, visible = thumbnailVisible)
                    )
                    Box(
                        Modifier.align(Alignment.BottomEnd).size(18.dp)
                            .clip(AuraShapes.badge).background(Surface),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayingEqualizerIndicator(
                            playback.isPlaying,
                            tint = colors.primary,
                            modifier = Modifier.graphicsLayer {
                                scaleX = 0.65f
                                scaleY = 0.65f
                            }
                        )
                    }
                }
            }
        }
        if (labelAlpha > 0f) {
            Column(
                Modifier.padding(end = AuraSpacing.sm)
                    .graphicsLayer { alpha = labelAlpha }
                    .clearAndSetSemantics {}
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleMedium,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (playback != null) {
                    Text(
                        if (playback.artist.isBlank()) playback.title else "${playback.title} · ${playback.artist}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) ink else TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
