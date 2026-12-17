package com.hans.aura.ui.shell

import com.hans.aura.AuraApp
import com.hans.aura.data.AuthStore
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.tvchannel.HomeChannelPublisher
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.player.PlayerConnection

/** The three authenticated exit paths from Settings / debug hooks. */
internal enum class SessionExit(
    val action: String,
    val forgetServer: Boolean,
    val forgetProfile: Boolean
) {
    SIGN_IN_AGAIN("sign in again", forgetServer = false, forgetProfile = false),
    SIGN_OUT("sign out", forgetServer = false, forgetProfile = true),
    CHANGE_SERVER("change server", forgetServer = true, forgetProfile = false)
}

/**
 * Every way out of a session funnels through here (sign in again, change
 * server, sign out). Order: stop playback and disconnect the controller FIRST —
 * the service owns ExoPlayer, so a live controller keeps the old server
 * streaming under the login screen — then evict everything keyed by its library
 * data, then drop the credentials.
 *
 * Mixing two servers' item ids in one cache renders the wrong artwork and the
 * wrong tracklists, and ArtworkSeedCache is keyed by URL, so it survives a server
 * swap with colliding item ids unless it is cleared here too.
 */
internal fun endSession(
    app: AuraApp,
    player: PlayerConnection,
    exit: SessionExit,
    onSignedOut: () -> Unit
) {
    val oldSession = app.jellyfin.auth.session
    val oldUrl = oldSession?.serverUrl ?: app.jellyfin.auth.lastServerUrl
    val oldHost = AuthStore.host(oldUrl)
    val playerItems = player.teardown()
    app.container.player.value = null
    // Dismiss any open long-press menu or playlist picker before its tracks or
    // focus requesters can leak across sessions.
    ContextMenuHost.close()
    // Nothing this session started may finish into the next one: cancel
    // in-flight mutations before any library store or credential is cleared.
    app.container.mutations.reset()
    val evictedCounts = app.container.session.reset()
    app.container.source.clearCaches()
    app.container.libraryIndex.reset()
    app.container.waveforms.clear()
    HomeChannelPublisher.clear(app)
    if (exit.forgetServer) {
        app.jellyfin.auth.clearServer()
    } else {
        // Signing out drops only this profile's saved session; the server
        // address and every other saved profile stay on the TV.
        if (exit.forgetProfile && oldSession != null) {
            app.jellyfin.auth.removeProfile(
                oldSession.serverUrl,
                oldSession.userId,
                ServerBackend.fromId(oldSession.backend)
            )
        }
        app.jellyfin.auth.clearSession()
    }
    val evicted = "evicted library=${evictedCounts.library} paged=${evictedCounts.paged} " +
        "atmos=${evictedCounts.atmos} palette=${evictedCounts.palette} " +
        "lrclib=${evictedCounts.lrclib} playerItems=$playerItems"
    val fate = when {
        exit.forgetServer -> "old=$oldHost -> cleared (prefill=none)"
        exit.forgetProfile -> "kept server=$oldHost profile=removed (prefill=$oldHost)"
        else -> "kept server=$oldHost token=cleared (prefill=$oldHost)"
    }
    android.util.Log.i("AURA_AUTH", "${exit.action}: $fate; $evicted")
    onSignedOut()
}

/** Switch to another saved household profile on the same server. */
internal fun switchSession(
    app: AuraApp,
    player: PlayerConnection,
    target: Session,
    onSwitched: () -> Unit
) {
    // The old profile's in-flight writes must not land in the new profile's
    // library; cancel them before the session changes.
    player.teardown()
    app.container.player.value = null
    ContextMenuHost.close()
    app.container.mutations.reset()
    app.container.session.reset()
    app.container.source.clearCaches()
    app.container.libraryIndex.reset()
    app.container.waveforms.clear()
    app.jellyfin.auth.save(target)
    app.container.activateBackend(ServerBackend.fromId(target.backend))
    android.util.Log.i(
        "AURA_AUTH",
        "switch profile: backend=${target.backend} server=${AuthStore.host(target.serverUrl)} user=${target.userName}"
    )
    onSwitched()
}
