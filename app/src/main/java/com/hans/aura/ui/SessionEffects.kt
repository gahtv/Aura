package com.hans.aura.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.hans.aura.AuraApp
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.Session
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Album
import com.hans.aura.model.Artist
import com.hans.aura.model.Genre
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.tvchannel.refreshHomeChannel
import com.hans.aura.ui.common.NavRequests
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.flow.drop

/**
 * Session-scoped side effects wired inside [AppRoot]: deep-link intents,
 * nav breadcrumbs, auto-opening Now Playing, library index refresh, home
 * channel refresh, and keeping the display awake during playback.
 */
@Composable
internal fun AppSessionEffects(
    app: AuraApp,
    player: PlayerConnection,
    nav: NavState,
    session: Session?,
    startScreen: Screen,
    refreshKey: Int
) {
    // System intents: Android TV Global Search + Home Screen Channel deep links.
    LaunchedEffect(Unit) {
        AppIntents.request.collect { req ->
            if (req == null) return@collect
            AppIntents.request.value = null
            when (req) {
                is AppIntentRequest.OpenSearch -> nav.openSearch()
                is AppIntentRequest.OpenItem -> {
                    if (req.type == "Home") {
                        nav.resetToHome()
                        return@collect
                    }
                    runCatchingCancellable { SourceQueries.item(req.itemId) }
                        .onSuccess { item ->
                            when (item) {
                                is Artist -> nav.jumpTo(Screen.Artist(item))
                                is Track -> player.playQueue(listOf(item), 0, resume = false)
                                is Album -> nav.jumpTo(Screen.Collection(item))
                                is Playlist -> nav.jumpTo(Screen.Collection(item))
                                is Genre -> nav.jumpTo(Screen.Collection(item))
                                null -> Unit
                            }
                        }
                        .onFailure { android.util.Log.w("AURA_NAV", "intent open failed: ${it.message}") }
                }
            }
        }
    }

    // Nav breadcrumb: logcat `adb logcat -s AURA_NAV` shows which screen is up.
    LaunchedEffect(nav.entries.toList()) {
        android.util.Log.d(
            "AURA_NAV",
            "top=${NavSpec.key(nav.top)} stack=${nav.stack.joinToString(">") { NavSpec.key(it) }}"
        )
    }

    // First playback of a session auto-opens Now Playing; BACK returns to
    // whatever screen started it. Later track changes don't re-push.
    var hadQueue by remember { mutableStateOf(false) }
    val currentForAutoShow by player.current.collectAsState()
    val queueForAutoShow by player.queue.collectAsState()
    LaunchedEffect(currentForAutoShow, queueForAutoShow) {
        if (currentForAutoShow == null) {
            hadQueue = false
        } else if (!hadQueue && queueForAutoShow.isNotEmpty()) {
            hadQueue = true
            nav.push(Screen.NowPlaying)
        }
    }

    // Explicit "show me what's playing" requests: drop(1) skips the replayed initial 0.
    LaunchedEffect(Unit) {
        NavRequests.openNowPlaying.drop(1).collect { nav.openNowPlaying() }
    }

    // Refresh the known /UserViews list once per launch when something is hidden.
    LaunchedEffect(Unit) {
        if (LibraryFilter.hidden().isNotEmpty()) {
            if (SourceQueries.session() == null) return@LaunchedEffect
            runCatchingCancellable {
                app.container.media.refreshLibraryList()
                app.container.libraryIndex.refresh()
            }.onFailure { android.util.Log.w("AURA_LIBS", "library list refresh failed: ${it.message}") }
        }
    }

    // Local library index (opt-in): catch up on launch, on resume and after library changes.
    LifecycleResumeEffect(refreshKey) {
        app.container.libraryIndex.refresh()
        onPauseOrDispose { }
    }

    // Home publishes the launcher channel when it loads; other start screens may never open it.
    LaunchedEffect(Unit) {
        if (startScreen != Screen.Home) session?.let { refreshHomeChannel(app, it) }
    }

    KeepScreenOnWhilePlaying(player)
}

/** Keeps the display awake while audio is playing (no screensaver mid-album). */
@Composable
private fun KeepScreenOnWhilePlaying(player: PlayerConnection) {
    val isPlayingNow by player.isPlaying.collectAsState()
    val activity = LocalActivity.current
    LaunchedEffect(isPlayingNow) {
        activity?.window?.let { w ->
            if (isPlayingNow) {
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}
