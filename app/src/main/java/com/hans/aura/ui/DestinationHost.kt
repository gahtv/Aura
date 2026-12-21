package com.hans.aura.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.hans.aura.AuraApp
import com.hans.aura.data.Session
import com.hans.aura.remote.MirrorPairingHost
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.collection.ArtistScreen
import com.hans.aura.ui.collection.CollectionScreen
import com.hans.aura.ui.common.LocalOverlayReturnGroups
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.genres.GenreScreen
import com.hans.aura.ui.genres.GenresScreen
import com.hans.aura.ui.home.HomeScreen
import com.hans.aura.ui.library.LibraryScreen
import com.hans.aura.ui.login.LoginScreen
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.nowplaying.NowPlayingScreen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.queue.QueueScreen
import com.hans.aura.ui.search.SearchScreen
import com.hans.aura.ui.settings.SettingsScreen
import com.hans.aura.ui.shell.SessionExit
import com.hans.aura.ui.smart.SmartPlaylistEditorScreen
import kotlinx.coroutines.launch

/** Signed-out branch: login screen (with debug Quick Connect hooks) + pairing. */
@Composable
internal fun SignedOutGate(app: AuraApp, onSignedIn: () -> Unit) {
    val debugLink by DebugNav.request.collectAsState()
    val pairingRequest by MirrorServer.pairing.collectAsState()
    val loginFocus = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().focusTraceRegion("login")) {
        Box(Modifier.focusRequester(loginFocus).focusGroup()) {
            LoginScreen(
                app = app,
                initialServerUrl = app.container.auth.lastServerUrl,
                initialBackend = app.container.auth.lastBackend,
                debugDemoCode = if (debugLink?.screen == "quickconnect" && debugLink?.auth != "qcstart") "123456" else null,
                debugStartQuickConnect = debugLink?.screen == "quickconnect" && debugLink?.auth == "qcstart",
                focusSuspended = pairingRequest != null,
                onSignedIn = {
                    val s = app.container.auth.session
                    if (s != null) {
                        app.container.activateBackend(com.hans.aura.data.ServerBackend.fromId(s.backend))
                    }
                    onSignedIn()
                    android.util.Log.i(
                        "AURA_AUTH",
                        "signed in: backend=${s?.backend} server=${com.hans.aura.data.AuthStore.host(s?.serverUrl)} " +
                            "user=${s?.userName}"
                    )
                }
            )
        }
        // A remote can pair before anyone signs in on the TV.
        CompositionLocalProvider(LocalOverlayReturnGroups provides listOf(loginFocus)) { MirrorPairingHost() }
    }
}

/** The one place a [Screen] turns into a screen composable. */
@Composable
internal fun DestinationHost(
    app: AuraApp,
    player: PlayerConnection,
    nav: NavState,
    top: Screen,
    nowPlayingFromRail: Boolean,
    endSession: (SessionExit) -> Unit,
    onSwitchProfile: (Session) -> Unit,
    refreshKey: Int,
    onRefreshKey: () -> Unit,
    homeFocusSuspended: Boolean,
    onOpenSettingsFromHome: () -> Unit
) {
    val scope = rememberCoroutineScope()
    when (top) {
        Screen.Home -> HomeScreen(
            app = app,
            player = player,
            onOpenSearch = nav::openSearch,
            onOpenSettings = onOpenSettingsFromHome,
            onOpenCollection = nav::openCollection,
            onOpenArtist = nav::openArtist,
            onPlayTrack = { _, queue, idx -> player.playQueue(queue, idx, resume = true) },
            refreshKey = refreshKey,
            focusSuspended = homeFocusSuspended
        )

        Screen.Artists, Screen.Albums, Screen.Tracks, Screen.Playlists, Screen.Liked -> LibraryScreen(
            app = app, kind = requireNotNull(NavSpec.libraryKind(top)), player = player,
            refreshKey = refreshKey,
            onOpenCollection = nav::openCollection,
            onOpenArtist = nav::openArtist,
            onSwitchCategory = nav::switchLibraryCategory,
            likedOnly = top == Screen.Liked,
            onEditSmartPlaylist = nav::editSmartPlaylist
        )

        Screen.Settings -> SettingsScreen(
            app = app,
            player = player,
            onRefreshLibrary = {
                scope.launch {
                    app.container.source.refreshAll()
                    onRefreshKey()
                }
            },
            onSignInAgain = { endSession(SessionExit.SIGN_IN_AGAIN) },
            onChangeServer = { endSession(SessionExit.CHANGE_SERVER) },
            onSignOut = { endSession(SessionExit.SIGN_OUT) },
            onLibrariesChanged = onRefreshKey,
            onSwitchProfile = onSwitchProfile
        )

        Screen.Search -> SearchScreen(
            app = app,
            player = player,
            onBack = nav::back,
            onOpenCollection = nav::openCollection,
            onOpenArtist = nav::openArtist,
            // A catalog import just landed in the library: same key Settings uses.
            onLibraryChanged = onRefreshKey
        )

        Screen.NowPlaying -> NowPlayingScreen(
            app = app,
            player = player,
            onBack = nav::back,
            onOpenQueue = nav::openQueue,
            onOpenAlbum = nav::openCollection,
            onOpenArtist = nav::openArtist,
            fromRail = nowPlayingFromRail
        )

        Screen.Queue -> QueueScreen(player = player, onBack = nav::back)

        Screen.Genres -> GenresScreen(
            app = app,
            onBack = nav::back,
            onOpenGenre = nav::openGenre
        )

        is Screen.Genre -> GenreScreen(
            app = app,
            player = player,
            genreName = top.name,
            onBack = nav::back,
            onOpenCollection = nav::openCollection
        )

        is Screen.Collection -> CollectionScreen(
            app = app,
            collection = top.item,
            player = player,
            onBack = nav::back,
            onOpenArtist = nav::openArtist,
            onEditSmartPlaylist = nav::editSmartPlaylist
        )

        is Screen.SmartPlaylistEditor -> SmartPlaylistEditorScreen(
            app = app,
            playlistId = top.id,
            onBack = nav::back
        )

        is Screen.Artist -> ArtistScreen(
            app = app,
            artist = top.item,
            player = player,
            onBack = nav::back,
            onOpenCollection = nav::openCollection,
            onOpenArtist = nav::openArtist
        )
    }
}
