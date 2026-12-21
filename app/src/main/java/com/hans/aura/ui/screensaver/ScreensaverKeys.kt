package com.hans.aura.ui.screensaver

import android.view.KeyEvent
import com.hans.aura.ui.player.PlayerConnection

/**
 * Keys that act on the music and not on the screen: they leave a screensaver up.
 * Transport keys act on the app's player ([handleTransportKey]); volume keys go to
 * the platform unless the Home Assistant bridge captures them (opt-in, see
 * [isVolumeKey] / `handleCapturedVolumeKey`); the rest go to the platform.
 */
internal fun isPlaybackKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP,
    KeyEvent.KEYCODE_MEDIA_NEXT,
    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_REWIND,
    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    KeyEvent.KEYCODE_HEADSETHOOK,
    KeyEvent.KEYCODE_VOLUME_UP,
    KeyEvent.KEYCODE_VOLUME_DOWN,
    KeyEvent.KEYCODE_VOLUME_MUTE -> true
    else -> false
}

/** Hardware volume keys, which the Home Assistant bridge can capture (opt-in). */
internal fun isVolumeKey(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOLUME_UP,
    KeyEvent.KEYCODE_VOLUME_DOWN,
    KeyEvent.KEYCODE_VOLUME_MUTE -> true
    else -> false
}

/** What a transport key asks of the player. */
internal enum class Transport { TOGGLE, PLAY, PAUSE, NEXT, PREVIOUS }

internal fun transportFor(keyCode: Int): Transport? = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> Transport.TOGGLE
    KeyEvent.KEYCODE_MEDIA_PLAY -> Transport.PLAY
    KeyEvent.KEYCODE_MEDIA_PAUSE -> Transport.PAUSE
    KeyEvent.KEYCODE_MEDIA_NEXT -> Transport.NEXT
    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> Transport.PREVIOUS
    else -> null
}

/**
 * Acts on a transport key with the app's own player while a screensaver is up. Some
 * devices (Google TV Streamer) never hand a key the window passed on to the media
 * session, so the screensaver does not rely on the platform for these. True: the key
 * is ours, press and release; it acts once, on the press. False: the platform has it,
 * as before, when there is no player or the key is not a transport key.
 */
internal fun handleTransportKey(event: KeyEvent, player: PlayerConnection?): Boolean =
    performTransportKey(event, player?.let { p -> { transport: Transport -> p.perform(transport) } })

internal fun performTransportKey(event: KeyEvent, perform: ((Transport) -> Unit)?): Boolean {
    val transport = transportFor(event.keyCode) ?: return false
    if (perform == null) return false
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) perform(transport)
    return true
}

/** As the media session would: on the playback intent, and Previous restarts a track well under way. */
internal fun PlayerConnection.perform(transport: Transport) = when (transport) {
    Transport.TOGGLE -> togglePlayWhenReady()
    Transport.PLAY -> play()
    Transport.PAUSE -> pause()
    Transport.NEXT -> next()
    Transport.PREVIOUS -> previousOrRestart()
}
