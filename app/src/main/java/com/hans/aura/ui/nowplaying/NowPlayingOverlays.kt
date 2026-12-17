package com.hans.aura.ui.nowplaying

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.hans.aura.AuraApp
import com.hans.aura.data.MusicSource
import com.hans.aura.model.Track
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.QueueEntry
import com.hans.aura.ui.screensaver.LocalIdleScreensaver
import com.hans.aura.ui.theme.AuraSpacing

/**
 * Syncs the in-app screensaver's lyrics-on-screen flags so the screensaver
 * stays off the words while the user is reading them.
 */
@Composable
internal fun NowPlayingScreensaverSync(
    lyricsOnScreen: Boolean,
    syncedOnScreen: Boolean
) {
    val screensaver = LocalIdleScreensaver.current
    LaunchedEffect(screensaver, lyricsOnScreen, syncedOnScreen) {
        screensaver?.lyricsOnScreen = lyricsOnScreen
        screensaver?.syncedLyricsOnScreen = syncedOnScreen
    }
    DisposableEffect(screensaver) {
        onDispose {
            screensaver?.lyricsOnScreen = false
            screensaver?.syncedLyricsOnScreen = false
        }
    }
}

/**
 * Right-hand ambient lyrics pane (track view only) rendered when the HUD fades out.
 */
@Composable
internal fun NowPlayingAmbientLyricsOverlay(
    app: AuraApp,
    player: PlayerConnection,
    lyricsRevision: Int,
    hudAlpha: Float,
    onAvailability: (Boolean) -> Unit,
    onSynced: (Boolean) -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - hudAlpha }
    ) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(0.46f)
                .padding(end = AuraSpacing.npHorizontal)
        ) {
            key(lyricsRevision) {
                LyricsPane(
                    app,
                    player,
                    ambient = true,
                    onAvailability = onAvailability,
                    onSynced = onSynced
                )
            }
        }
    }
}

/**
 * Screen-root overlays for Now Playing: Queue Peek (B14) and Provider Lyrics dialog.
 */
@Composable
internal fun NowPlayingOverlays(
    player: PlayerConnection,
    currentItem: Track?,
    providerSource: MusicSource?,
    peekSize: Int,
    peekFocusToken: Int,
    peekGraceUntil: Long,
    queueIndexState: Int,
    upcoming: List<Track>,
    upcomingEntries: List<IndexedValue<Track>>,
    playOrder: List<QueueEntry>,
    findLyricsOpen: Boolean,
    onExtendPeek: () -> Unit,
    onSetPeekSize: (Int) -> Unit,
    onClosePeek: (Boolean) -> Unit,
    onDismissFindLyrics: () -> Unit,
    onProviderLyricsSaved: () -> Unit
) {
    if (peekSize > 0) {
        QueuePeekOverlay(
            upcoming = upcoming.take(peekSize),
            total = upcoming.size,
            focusToken = peekFocusToken,
            graceUntil = peekGraceUntil,
            onExtend = onExtendPeek,
            onCollapse = {
                // 5 -> 3 -> closed, so UP mirrors DOWN instead of throwing
                // the whole list away from the extended state.
                if (peekSize > 3) {
                    onSetPeekSize(3)
                    android.util.Log.d("AURA_PEEK", "open=3 index=$queueIndexState")
                } else {
                    onClosePeek(true)
                }
            },
            onJump = { row ->
                val qIndex = upcomingEntries.getOrNull(row)?.index ?: return@QueuePeekOverlay
                android.util.Log.d("AURA_PEEK", "jump index=$qIndex")
                onClosePeek(false)
                player.skipToQueue(qIndex)
            },
            entryKeys = upcomingEntries.take(peekSize).map { queued ->
                playOrder.firstOrNull { it.queueIndex == queued.index }?.id?.toString()
                    ?: "${queued.value.id}:${queued.index}"
            }
        )
    }
    if (findLyricsOpen && providerSource != null && currentItem != null) {
        ProviderLyricsDialog(
            source = providerSource,
            track = currentItem,
            onDismiss = onDismissFindLyrics,
            onSaved = onProviderLyricsSaved
        )
    }
}
