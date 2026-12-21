@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Player
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.ui.common.ConnectedAction
import com.hans.aura.ui.common.ConnectedActions
import com.hans.aura.ui.common.ContextMenus
import com.hans.aura.ui.common.rememberAppContainer
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.TrackRow
import com.hans.aura.ui.nowplaying.PlayerFocusWindow
import com.hans.aura.ui.nowplaying.neighbor
import com.hans.aura.ui.nowplaying.playerFocus
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.player.QueueEntry
import com.hans.aura.ui.player.nextRepeatMode
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/**
 * Play queue management: see what's lined up, jump to any track, reorder or
 * drop tracks, toggle shuffle/repeat.
 *
 * Reordering is MENU-DRIVEN on purpose — a TV has no pointer, so a drag gesture
 * cannot exist. Hold OK (~500ms) on a row for Move up / Move down / Move to top
 * / Remove. The menu itself is the shared ContextMenuOverlay hosted by AppRoot
 * (focus trapping and the OK grace window live there).
 */
@Composable
fun QueueScreen(player: PlayerConnection, onBack: () -> Unit) {
    if (LocalFocusRuntime.current == null) {
        PlayerFocusWindow(ScopeKind.Destination) { dispatch ->
            QueueContent(player, onBack, dispatch)
        }
    } else QueueContent(player, onBack, Modifier)
}

@Composable
private fun QueueContent(player: PlayerConnection, onBack: () -> Unit, dispatch: Modifier) {
    val queue by player.queue.collectAsState()
    val queueIndex by player.queueIndex.collectAsState()
    val displayQueue by player.playOrder.collectAsState()
    val queueReady by player.queueReady.collectAsState()
    val shuffle by player.shuffleEnabled.collectAsState()
    val repeatMode by player.repeatMode.collectAsState()
    val smart by player.smartShuffle.collectAsState()
    val contextMenu = rememberAppContainer().contextMenu

    val empty = queue.isEmpty()
    val focus = playerFocus("queue")
    val active = LocalDestinationActive.current
    val windowActive = focus.runtime?.isWindowActive == true
    val list = rememberLazyListState()
    val upcoming = (queue.size - (queueIndex + 1)).coerceAtLeast(0)
    val buttons = buildList {
        addAll(listOf("shuffle", "order", "repeat"))
        if (upcoming > 0) add("clear")
        add("sleep")
        if (!empty) add("save")
        add("back")
    }
    val firstRow = displayQueue.firstOrNull()?.let { "row:${it.id}" }
    val entry = firstRow ?: "back"
    val menuVisible = contextMenu.current != null || contextMenu.pickerTracks != null
    var modalOrigin by remember { mutableStateOf<Pair<String, Int?>?>(null) }
    var focusedRow by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    var cleared by remember { mutableStateOf(false) }

    if (focus.runtime != null && focus.scope != null) {
        FocusMaterializer(focus.runtime, focus.scope, focus.region) { key ->
            val id = key.value.substringAfter(':').toLongOrNull()
            val position = displayQueue.indexOfFirst { it.id == id }
            if (position >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == position }) {
                list.scrollToItem(position)
            }
        }
        LaunchedEffect(active, windowActive) {
            if (active && windowActive && modalOrigin == null && focus.runtime.actualTarget()?.scope != focus.scope) {
                focus.enter(entry)
            }
        }
        LaunchedEffect(active, windowActive, firstRow) {
            if (active && windowActive && firstRow != null && modalOrigin == null &&
                (focus.runtime.actualTarget() == focus.id("back") || focus.runtime.actualTarget() == null)
            ) focus.enter(firstRow)
        }
        LaunchedEffect(menuVisible, active, windowActive) {
            val (origin, position) = modalOrigin ?: return@LaunchedEffect
            if (!menuVisible && active && windowActive) {
                val fallback = position?.let { nearestQueueRow(displayQueue, it) } ?: entry
                val originExists = if (position == null) origin in buttons else displayQueue.any {
                    it.id.toString() == origin.substringAfter(':')
                }
                if (originExists) focus.restore(origin, fallback) else focus.enter(fallback)
                modalOrigin = null
            }
        }
        LaunchedEffect(displayQueue, active, windowActive) {
            val (id, position) = focusedRow ?: return@LaunchedEffect
            if (active && windowActive && !menuVisible && modalOrigin == null && displayQueue.none { it.id == id } &&
                focus.runtime.actualTarget() == null
            ) focus.enter(nearestQueueRow(displayQueue, position) ?: "back")
        }
        LaunchedEffect(upcoming, cleared) {
            if (cleared && upcoming == 0) {
                focus.enter("sleep")
                cleared = false
            }
        }
    }

    @Composable fun header(key: String) = focus.leaf(key) {
        when (it) {
            Dpad.Left -> buttons.neighbor(key, -1)?.let(focus::move) ?: Edge.OpenRail
            Dpad.Right -> focus.move(buttons.neighbor(key, 1))
            Dpad.Down -> focus.move(firstRow)
            else -> Edge.Stay
        }
    }.onFocusChanged { if (it.isFocused) focusedRow = null }

    Column(
        dispatch
            .fillMaxSize()
            .background(Surface)
            .padding(
                horizontal = AuraSpacing.xxl,
                vertical = AuraSpacing.queueHeaderVertical
            )
    ) {
        // Budget note: the title + seven actions must fit 960dp of TV width, so
        // this row keeps the compact 38dp / 13sp / 11dp metrics from AuraSizes.
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.tv.material3.Text(
                stringResource(R.string.queue_title, queue.size),
                style = MaterialTheme.typography.headlineSmall, color = TextPrimary
            )
            Spacer(Modifier.weight(1f))
            ConnectedActions(
                actions = listOf(
                    ConnectedAction(
                        label = stringResource(if (shuffle) R.string.queue_shuffle_on else R.string.queue_shuffle_off),
                        modifier = header("shuffle"),
                        active = shuffle,
                        onClick = { player.setShuffle(!shuffle) }
                    ),
                    ConnectedAction(
                        label = stringResource(if (smart) R.string.queue_normal_order else R.string.queue_smart),
                        modifier = header("order"),
                        active = smart,
                        onClick = {
                            if (smart) player.restoreNormalOrder() else player.applySmartOrder()
                        }
                    ),
                    ConnectedAction(
                        label = when (repeatMode) {
                            Player.REPEAT_MODE_ALL -> stringResource(R.string.repeat_all)
                            Player.REPEAT_MODE_ONE -> stringResource(R.string.repeat_one)
                            else -> stringResource(R.string.repeat_off)
                        },
                        active = repeatMode != Player.REPEAT_MODE_OFF,
                        modifier = header("repeat"),
                        onClick = { player.setRepeat(nextRepeatMode(repeatMode)) }
                    )
                ),
                compact = true
            )
            // Only meaningful while something is actually queued behind the
            // current track; the current track keeps playing either way.
            if (upcoming > 0) {
                Spacer(Modifier.width(AuraSpacing.xs))
                HeaderActionButton(
                    label = stringResource(R.string.queue_clear, upcoming),
                    modifier = header("clear"),
                    onClick = {
                        cleared = true
                        player.clearUpcoming()
                    }
                )
            }
            Spacer(Modifier.width(AuraSpacing.xs))
            // Sleep timer lives on the QUEUE screen: that is the screen you are
            // on when you decide how much longer the music should run, and Now
            // Playing stays transport-only.
            SleepChip(player, header("sleep"))
            if (!empty) {
                Spacer(Modifier.width(AuraSpacing.xs))
                HeaderActionButton(
                    label = stringResource(R.string.queue_save),
                    modifier = header("save"),
                    onClick = {
                        modalOrigin = "save" to null
                        contextMenu.openPicker(queue)
                    }
                )
            }
            Spacer(Modifier.width(AuraSpacing.sm))
            HeaderActionButton(
                label = stringResource(R.string.action_back),
                modifier = header("back"),
                onClick = onBack
            )
        }
        Spacer(Modifier.height(AuraSpacing.md))

        if (displayQueue.isEmpty()) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                androidx.tv.material3.Text(
                    stringResource(if (queueReady && empty) R.string.queue_empty else R.string.queue_loading),
                    color = TextSecondary
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = list
            ) {
                itemsIndexed(
                    items = displayQueue,
                    key = { _, entry -> "queue_${entry.id}" },
                    contentType = { _, _ -> "track" }
                ) { position, entry ->
                    val row = "row:${entry.id}"
                    val overflow = "overflow:${entry.id}"
                    fun vertical(delta: Int, prefix: String): Edge {
                        val neighbor = displayQueue.getOrNull(position + delta)
                        return when {
                            neighbor != null -> focus.move("$prefix:${neighbor.id}")
                            delta < 0 -> focus.move("repeat")
                            else -> Edge.Stay
                        }
                    }
                    TrackRow(
                        index = position + 1,
                        track = entry.track,
                        isCurrent = entry.queueIndex == queueIndex,
                        focusId = "queue_${entry.id}",
                        onFocused = { focusedRow = entry.id to position },
                        contentModifier = focus.leaf(row) {
                            when (it) {
                                Dpad.Up -> vertical(-1, "row")
                                Dpad.Down -> vertical(1, "row")
                                Dpad.Left -> Edge.OpenRail
                                Dpad.Right -> focus.move(overflow)
                                else -> Edge.Stay
                            }
                        },
                        overflowModifier = focus.leaf(overflow) {
                            when (it) {
                                Dpad.Up -> vertical(-1, "overflow")
                                Dpad.Down -> vertical(1, "overflow")
                                Dpad.Left -> focus.move(row)
                                else -> Edge.Stay
                            }
                        }.onFocusChanged { if (it.isFocused) focusedRow = entry.id to position },
                        onClick = { player.skipToQueue(entry.queueIndex) },
                        onLongPress = {
                            if (focus.runtime != null) {
                                val origin = if (focus.runtime.actualTarget() == focus.id(overflow)) overflow else row
                                modalOrigin = origin to position
                                contextMenu.lastInvoker = null
                            }
                            contextMenu.open(
                                ContextMenus.forQueueRow(
                                    player = player,
                                    index = entry.queueIndex,
                                    size = queue.size,
                                    currentIndex = queueIndex,
                                    track = entry.track,
                                    reorderable = !shuffle
                                )
                            )
                        }
                    )
                }
                item {
                    Spacer(Modifier.height(AuraSizes.minTarget))
                    androidx.tv.material3.Text(
                        stringResource(R.string.queue_end),
                        color = TextSecondary, fontSize = AuraTypography.caption,
                        modifier = Modifier.padding(horizontal = AuraSpacing.lg)
                    )
                    // Room for the now-playing bar.
                    Spacer(Modifier.height(AuraSizes.bottomBarClearance))
                }
            }
        }
    }
}

private fun nearestQueueRow(entries: List<QueueEntry>, position: Int): String? =
    entries.getOrNull(position.coerceAtMost(entries.lastIndex))?.let { "row:${it.id}" }

/**
 * Header button with the project's loud TV focus state: grey ring + lifted fill
 * on focus, amber text for an "on" state. `.onFocusChanged` MUST come before
 * `.clickable` or the flag never flips and the focus treatment silently never
 * renders.
 */
@Composable
private fun HeaderActionButton(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            // 38dp tall and 11dp of side padding: seven actions plus the title
            // have to fit 960dp of TV width, and the sleep chip was the one that
            // overflowed the row.
            .height(AuraSizes.compactHeaderActionHeight)
            .clip(shape)
            .background(if (focused) SurfaceHigh else Color.Transparent)
            .then(if (focused) Modifier.border(AuraSizes.focusBorder, FocusOutline, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSizes.compactHeaderActionPadding),
        contentAlignment = Alignment.Center
    ) {
        androidx.tv.material3.Text(
            label,
            fontSize = AuraTypography.label,
            color = when {
                active -> Accent
                focused -> TextPrimary
                else -> TextSecondary
            }
        )
    }
}

/**
 * Sleep timer: Off -> 15 -> 30 -> 45 -> 60 minutes, showing the time left while
 * it runs. Expiry PAUSES playback and leaves the queue alone (a sleep timer is
 * not a stop button), which is why it lives here rather than on Now Playing.
 */
@Composable
private fun SleepChip(player: PlayerConnection, modifier: Modifier) {
    val remaining by player.sleepRemaining.collectAsState()
    // 0 = off, 1..4 = the preset index currently armed.
    var step by remember { mutableStateOf(0) }
    val presets = listOf(15, 30, 45, 60)
    // A fired/cancelled timer (remaining -> null) puts the chip back to Off,
    // including when the Settings row armed it.
    androidx.compose.runtime.LaunchedEffect(remaining != null) {
        if (remaining == null) step = 0
    }
    val remainingMs = remaining
    val label = when {
        remainingMs != null -> stringResource(R.string.queue_sleep_left, sleepClock(remainingMs))
        step in 1..4 -> stringResource(R.string.queue_sleep_minutes, presets[step - 1])
        else -> stringResource(R.string.queue_sleep_off)
    }
    HeaderActionButton(label = label, modifier = modifier, active = remainingMs != null) {
        step = (step + 1) % (presets.size + 1)
        if (step == 0) {
            player.cancelSleepTimer()
        } else {
            player.startSleepTimer(presets[step - 1] * 60)
        }
    }
}

/** mm:ss left on the sleep timer. */
private fun sleepClock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
