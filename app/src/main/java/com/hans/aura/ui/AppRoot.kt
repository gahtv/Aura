package com.hans.aura.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.ui.NavDisplay
import com.hans.aura.AuraApp
import com.hans.aura.data.Prefs
import com.hans.aura.data.SourceQueries
import com.hans.aura.remote.MirrorPairingHost
import com.hans.aura.ui.common.ArtworkCorners
import com.hans.aura.ui.common.ContextMenuHosts
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.DestinationFocusGate
import com.hans.aura.ui.common.LocalArtworkCorners
import com.hans.aura.ui.common.LocalArtworkSource
import com.hans.aura.ui.common.VolumeHudOverlay
import com.hans.aura.ui.common.LocalArtworkTransition
import com.hans.aura.ui.common.LocalArtworkVisibility
import com.hans.aura.ui.common.LocalAppContainer
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalOverlayReturnGroups
import com.hans.aura.ui.common.PlaybackErrorBanner
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.nav.rememberNavState
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.screensaver.BehindScreensaver
import com.hans.aura.ui.screensaver.IdleScreensaver
import com.hans.aura.ui.screensaver.IdleScreensaverHost
import com.hans.aura.ui.shell.DebugWiring
import com.hans.aura.ui.shell.MirrorWiring
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.shell.collapsedRailWidth
import com.hans.aura.ui.shell.endSession
import com.hans.aura.ui.shell.rememberRailPlayback
import com.hans.aura.ui.shell.switchSession
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Canvas

/**
 * App shell: auth gate, then the navigation rail + a single destination host over the
 * back stack in [com.hans.aura.ui.nav.NavState]; destination mapping lives in
 * [DestinationHost], session side-effects in [AppSessionEffects], and remote/debug
 * wiring in ui/shell.
 */
@Composable
fun AppRoot(screensaver: IdleScreensaver = remember { IdleScreensaver() }) {
    val app = LocalContext.current.applicationContext as AuraApp
    val sessionViewModels = viewModel { SessionViewModels() }
    var signedIn by remember { mutableStateOf(app.container.auth.isSignedIn) }
    var sessionGeneration by remember { mutableIntStateOf(0) }

    CompositionLocalProvider(LocalAppContainer provides app.container) {
        if (signedIn) {

            val session = app.container.auth.session
            val sessionKey = remember(sessionGeneration, session) {
                SessionKey(
                    serverUrl = session?.serverUrl.orEmpty(),
                    userId = session?.userId.orEmpty(),
                    backend = session?.backend.orEmpty()
                )
            }

            key(sessionKey) {
                val sessionOwner = sessionViewModels.owner
                val player = remember { PlayerConnection(app) { app.container.auth.session } }
                val startScreen = remember { NavSpec.startScreen(Prefs.startScreen) }
                val nav = rememberNavState(startScreen)
                LaunchedEffect(player) { app.container.player.value = player }

                val onSignedOut: () -> Unit = {
                    sessionViewModels.reset()
                    signedIn = false
                }
                val exitSession: (com.hans.aura.ui.shell.SessionExit) -> Unit = { exit ->
                    endSession(app, player, exit, onSignedOut)
                }
                val onSwitchProfile: (com.hans.aura.data.Session) -> Unit = { target ->
                    switchSession(app, player, target) {
                        sessionViewModels.reset()
                        sessionGeneration++
                    }
                }

                MirrorWiring(app = app, player = player, nav = nav)
                DebugWiring(app = app, player = player, nav = nav, endSession = exitSession)
                AppSessionEffects(
                    app = app,
                    player = player,
                    nav = nav,
                    session = session,
                    startScreen = startScreen,
                    refreshKey = sessionViewModels.refreshKey
                )

                val isNonHomeRoot = nav.entries.size == 1 && nav.top != Screen.Home
                val backFocusesRail = isNonHomeRoot && NavSpec.isSessionScopedTabRoot(nav.top)
                BackHandler(enabled = isNonHomeRoot && !backFocusesRail, onBack = nav::resetToHome)

                val hasLoadedMedia by player.hasLoadedMedia.collectAsState()
                val playbackError by player.playbackError.collectAsState()

                val tabStateHolder = rememberSaveableStateHolder()
                val contentFocus = remember { FocusRequester() }
                val railContentFocus = remember { FocusRequester() }
                val railFocus = remember { FocusRequester() }
                val destFocus = remember { FocusRequester() }
                val pairingRequest by com.hans.aura.remote.MirrorServer.pairing.collectAsState()
                val modalOverlayOpen = app.container.contextMenu.current != null ||
                    app.container.contextMenu.pickerTracks != null ||
                    pairingRequest != null

                CompositionLocalProvider(LocalOverlayReturnGroups provides listOf(destFocus, railContentFocus, contentFocus)) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Canvas)
                    ) {
                        val showRail = nav.top != Screen.NowPlaying
                        fun destinationInset(screen: Screen) =
                            if (screen == Screen.NowPlaying) 0.dp else collapsedRailWidth
                        BehindScreensaver(screensaver) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .focusRequester(contentFocus)
                                    .focusGroup()
                            ) {
                                SharedTransitionLayout {
                                    val artworkCorners = remember { mutableMapOf<String, ArtworkCorners>() }
                                    NavigationRailLayout(
                                        showRail = showRail,
                                        insetContent = false,
                                        backFocusesRail = backFocusesRail,
                                        onBackToHome = nav::resetToHome,
                                        allowSpatialRailEntry = nav.top != Screen.Home,
                                        selected = RailDestination.forStack(nav.stack),
                                        playback = rememberRailPlayback(player, SourceQueries.session()?.serverUrl),
                                        artworkTransition = this@SharedTransitionLayout,
                                        shareRailArtwork = nav.shareRailArtwork,
                                        railReturnFrom = nav.railReturnFrom,
                                        onRailReturn = nav::consumeRailReturn,
                                        contentFocus = railContentFocus,
                                        railFocus = railFocus,
                                        onSelect = { destination ->
                                            when (destination) {
                                                RailDestination.Search -> nav.openSearch()
                                                RailDestination.NowPlaying -> nav.openNowPlaying(fromRail = true)
                                                else -> nav.selectTab(destination.screen)
                                            }
                                        }
                                    ) {
                                        val navTransition = {
                                            fadeIn(AuraMotion.scheme.fastEffectsSpec()) togetherWith
                                                fadeOut(AuraMotion.scheme.fastEffectsSpec())
                                        }
                                        NavDisplay(
                                            backStack = nav.entries,
                                            modifier = Modifier.fillMaxSize(),
                                            onBack = nav::pop,
                                            entryDecorators = listOf(
                                                rememberSaveableStateHolderNavEntryDecorator(),
                                                rememberViewModelStoreNavEntryDecorator(viewModelStoreOwner = sessionOwner)
                                            ),
                                            sharedTransitionScope = this@SharedTransitionLayout,
                                            transitionSpec = { navTransition() },
                                            popTransitionSpec = { navTransition() },
                                            predictivePopTransitionSpec = { navTransition() },
                                            entryProvider = { entry ->
                                                val contentKey = if (NavSpec.isSessionScopedTabRoot(entry.screen)) {
                                                    NavSpec.key(entry.screen)
                                                } else {
                                                    "${entry.id}:${NavSpec.key(entry.screen)}"
                                                }
                                                NavEntry(
                                                    key = entry,
                                                    contentKey = contentKey
                                                ) {
                                                    val screen = entry.screen
                                                    val active = entry == nav.topEntry
                                                    val isTabRoot = NavSpec.isSessionScopedTabRoot(screen)
                                                    val renderDestination: @Composable () -> Unit = {
                                                        val artworkSource = rememberSaveable { mutableStateOf<Long?>(null) }
                                                        CompositionLocalProvider(
                                                            LocalArtworkTransition provides this@SharedTransitionLayout,
                                                            LocalArtworkVisibility provides LocalNavAnimatedContentScope.current,
                                                            LocalDestinationActive provides active,
                                                            LocalArtworkSource provides artworkSource,
                                                            LocalArtworkCorners provides artworkCorners
                                                        ) {
                                                            Box(
                                                                Modifier.fillMaxSize().padding(start = destinationInset(screen))
                                                                    .let {
                                                                        if (com.hans.aura.BuildConfig.DEBUG) {
                                                                            it.focusTraceRegion(screen::class.simpleName ?: "destination")
                                                                        } else it
                                                                    }
                                                            ) {
                                                                DestinationFocusGate(
                                                                    active,
                                                                    focusRequester = if (active) destFocus else null
                                                                ) {
                                                                    DestinationHost(
                                                                        app = app,
                                                                        player = player,
                                                                        nav = nav,
                                                                        top = screen,
                                                                        nowPlayingFromRail = entry.openedFromRail && nav.shareRailArtwork,
                                                                        endSession = exitSession,
                                                                        onSwitchProfile = onSwitchProfile,
                                                                        refreshKey = sessionViewModels.refreshKey,
                                                                        onRefreshKey = sessionViewModels::bumpRefreshKey,
                                                                        homeFocusSuspended = modalOverlayOpen || playbackError != null,
                                                                        onOpenSettingsFromHome = { nav.push(Screen.Settings) }
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                    CoordinatedFocusScope(entry, ScopeKind.Destination, active) {
                                                        if (isTabRoot) {
                                                            tabStateHolder.SaveableStateProvider(key = NavSpec.key(screen)) {
                                                                CompositionLocalProvider(LocalViewModelStoreOwner provides sessionOwner) {
                                                                    renderDestination()
                                                                }
                                                            }
                                                        } else {
                                                            renderDestination()
                                                        }
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                            playbackError?.let { error ->
                                PlaybackErrorBanner(
                                    error = error,
                                    canRetry = hasLoadedMedia,
                                    onRetry = player::retryPlayback,
                                    onDismiss = player::clearPlaybackError,
                                    claimFocus = !modalOverlayOpen,
                                    returnTargets = listOf(destFocus, railContentFocus, contentFocus),
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .padding(bottom = AuraSizes.bottomBarClearance)
                                )
                            }
                            ContextMenuHosts(app)
                        }

                        IdleScreensaverHost(app, player, screensaver) { nav.topEntry }
                        // Above the screensaver host: captured hardware volume keys (HA bridge)
                        // pop the pill over the in-app screensaver too, instead of vanishing
                        // behind it. Still under the pairing prompt.
                        VolumeHudOverlay(
                            app.container.haVolumeController,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = AuraSpacing.lg, end = AuraSpacing.xxl)
                        )
                        MirrorPairingHost()
                    }
                }
            }
        } else {
            SignedOutGate(app) { signedIn = true }
        }
    }
}

/**
 * Recreation-stable identity of the signed-in session, used as the composition
 * key for the whole signed-in subtree.
 */
private data class SessionKey(
    val serverUrl: String,
    val userId: String,
    val backend: String
)

private class SessionViewModels : ViewModel() {
    var owner = newOwner()
        private set
    var refreshKey by mutableIntStateOf(0)
        private set

    fun bumpRefreshKey() {
        refreshKey++
    }

    fun reset() {
        owner.viewModelStore.clear()
        owner = newOwner()
        refreshKey = 0
    }

    override fun onCleared() {
        owner.viewModelStore.clear()
    }

    private fun newOwner(): ViewModelStoreOwner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
}
