package com.hans.aura.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.hans.aura.AuraApp
import com.hans.aura.ui.DebugNav
import com.hans.aura.ui.common.ContextMenus
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.NavState
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.data.SourceQueries
import com.hans.aura.model.Album
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import com.hans.aura.util.runCatchingCancellable

/**
 * Debug deep-link wiring (adb extras, see ui/DebugNav.kt): jump straight to a
 * screen; optional autoplay queues one random track first, which also triggers
 * the auto-push into Now Playing. Extra hooks drive the session-exit paths,
 * the long-press context menu and queue mutations so tests need no DPAD.
 */
@Composable
internal fun DebugWiring(
    app: AuraApp,
    player: PlayerConnection,
    nav: NavState,
    endSession: (SessionExit) -> Unit
) {
    LaunchedEffect(Unit) {
        DebugNav.request.collect { link ->
            if (link == null) return@collect
            DebugNav.request.value = null
            // Debug hook: drive the HA volume bridge without DPAD keys.
            link.haAction?.let { handleHaAction(app, it) }
            // Debug hook: exercise the session-exit paths (sign in again /
            // change server / sign out) without driving the Settings DPAD.
            // Same code path as the buttons, minus the confirm dialog.
            link.auth?.let { auth ->
                when (auth) {
                    "signinagain" -> endSession(SessionExit.SIGN_IN_AGAIN)
                    "changeserver" -> endSession(SessionExit.CHANGE_SERVER)
                    "signout" -> endSession(SessionExit.SIGN_OUT)
                    // "qcstart" belongs to the login screen's Quick Connect
                    // hook (LoginScreen reads it while signed out); reaching
                    // here means the app is signed in, so there is nothing to do.
                    "qcstart" -> Unit
                    else -> android.util.Log.w("AURA_AUTH", "unknown aura_debug_auth=$auth")
                }
                return@collect
            }
            if (link.autoplay) {
                runCatchingCancellable {
                    val result = SourceQueries.randomTracks(limit = 1)
                    if (result.items.isNotEmpty()) player.playQueue(result.items, 0, resume = false)
                    android.util.Log.d(
                        "AURA_NAV",
                        "autoplay queued ${result.items.size} track(s): ${result.items.firstOrNull()?.name} id=${result.items.firstOrNull()?.id}"
                    )
                }.onFailure { android.util.Log.d("AURA_NAV", "autoplay failed: $it") }
            } else {
                NavSpec.fromDebugScreen(link.screen)?.let { nav.jumpTo(it) }
            }
            // Debug: open the long-press context menu for a specific item and
            // optionally auto-select one of its actions. Everything lands in
            // logcat (AURA_MENU / AURA_QUEUE) so tests need no screenshots.
            link.menuItem?.let { itemId ->
                kotlinx.coroutines.delay(1000)
                runCatchingCancellable {
                    val item = SourceQueries.item(itemId) ?: error("Item not found: $itemId")
                    val spec = when (item) {
                        is Track -> ContextMenus.forTrack(
                            app, player, this, item,
                            onOpenArtist = { nav.openArtist(it) },
                            onOpenCollection = { nav.openCollection(it) }
                        )
                        is com.hans.aura.model.Album -> ContextMenus.forAlbum(
                            app, player, this, item,
                            onOpenArtist = { nav.openArtist(it) }
                        )
                        is Playlist -> ContextMenus.forAlbum(
                            app, player, this, item,
                            onOpenArtist = { nav.openArtist(it) }
                        )
                        is com.hans.aura.model.Genre -> ContextMenus.forAlbum(
                            app, player, this, item,
                            onOpenArtist = { nav.openArtist(it) }
                        )
                        is com.hans.aura.model.Artist -> error("Item $itemId cannot open a track/album context menu")
                    }
                    android.util.Log.d(
                        "AURA_MENU",
                        "open \"${spec.title}\" actions=${spec.actions.map { it.name }}"
                    )
                    app.container.contextMenu.open(spec)
                    if (link.menuAction >= 0) {
                        kotlinx.coroutines.delay(500)
                        val action = spec.actions.getOrNull(link.menuAction)
                        android.util.Log.d("AURA_MENU", "select[" + link.menuAction + "]=" + (action?.name ?: "OUT OF RANGE"))
                        val loadPicker = action?.loadPicker
                        if (loadPicker == null) action?.onSelect?.invoke()
                        else loadPicker()?.let { app.container.contextMenu.openPicker(it) }
                        kotlinx.coroutines.delay(2000)
                        android.util.Log.d(
                            "AURA_QUEUE",
                            "queue=${player.queue.value.map { it.name }} index=${player.queueIndex.value}"
                        )
                    }
                }.onFailure { android.util.Log.d("AURA_MENU", "failed: $it") }
            }
            // Debug: drive a queue mutation without DPAD keys, so reordering
            // and clear-upcoming are verifiable from AURA_QUEUE logcat alone.
            link.queueAction?.let { op ->
                kotlinx.coroutines.delay(1500) // queue mirror settled
                android.util.Log.d(
                    "AURA_QUEUE",
                    "debug op=$op before=${player.queue.value.map { it.id }} index=${player.queueIndex.value}"
                )
                when {
                    op == "clear" -> player.clearUpcoming()
                    op.startsWith("move:") -> {
                        val parts = op.removePrefix("move:").split(',')
                        val from = parts.getOrNull(0)?.trim()?.toIntOrNull()
                        val to = parts.getOrNull(1)?.trim()?.toIntOrNull()
                        if (from != null && to != null) player.moveInQueue(from, to)
                        else android.util.Log.d("AURA_QUEUE", "debug move: bad args \"$op\"")
                    }
                    // Headless hooks for the playback batch: sleep timer (in
                    // seconds, so a 5s test is possible) and smart shuffle.
                    op.startsWith("sleep:") -> {
                        val secs = op.removePrefix("sleep:").trim().toIntOrNull() ?: 0
                        if (secs == 0) player.cancelSleepTimer() else player.startSleepTimer(secs)
                    }
                    op == "smart" -> player.applySmartOrder()
                    op == "normalorder" -> player.restoreNormalOrder()
                    else -> android.util.Log.d("AURA_QUEUE", "debug op unknown: $op")
                }
                kotlinx.coroutines.delay(1500)
                android.util.Log.d(
                    "AURA_QUEUE",
                    "debug after=${player.queue.value.map { it.id }} index=${player.queueIndex.value}"
                )
            }
        }
    }
}

/** Headless `aura_debug_ha_action` hook: up/down/mute or set:<0..100>. */
private fun handleHaAction(app: AuraApp, action: String) {
    val ha = app.container.haVolumeController
    val op = action.trim().lowercase()
    when {
        op == "up" -> ha.volumeUp()
        op == "down" -> ha.volumeDown()
        op == "mute" -> ha.toggleMute()
        op.startsWith("set:") -> {
            val value = op.removePrefix("set:").trim().toFloatOrNull()
            if (value != null && value.isFinite()) {
                ha.setVolume((value / 100f).coerceIn(0f, 1f))
            } else {
                AuraLog.w(AuraTag.HA, "debug ha bad set value: $action")
            }
        }
        else -> AuraLog.w(AuraTag.HA, "debug ha unknown action: $action")
    }
    AuraLog.i(
        AuraTag.HA,
        "debug ha action=$op active=${ha.isActive()} level=${ha.state.value.level} " +
            "muted=${ha.state.value.muted}"
    )
}
