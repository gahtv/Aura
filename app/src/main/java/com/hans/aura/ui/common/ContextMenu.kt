@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.common

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import com.hans.aura.R
import com.hans.aura.AuraApp
import com.hans.aura.model.Track
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/** One row in a context menu. `name` identifies the action in the logs and is
 *  never translated; `label` is what the row shows. `icon` is a Material
 *  Symbols drawable id (ic_*); when null the row is text-only. */
data class ContextAction(
    val name: String,
    @param:StringRes val label: Int,
    val icon: Int? = null,
    val loadPicker: (suspend () -> List<Track>?)? = null,
    val onSelect: () -> Unit = {}
)

/** What a long-press opens: title, subtitle and the available actions. */
data class ContextMenuSpec(
    val title: String,
    val subtitle: String? = null,
    val actions: List<ContextAction>,
    val restoreFocus: (() -> Unit)? = null
)

/** Global host: any screen can open the menu; AppRoot renders it on top. */
object ContextMenuHost {
    var current by mutableStateOf<ContextMenuSpec?>(null)
    var pickerTracks by mutableStateOf<List<Track>?>(null)
    // The focusable that long-pressed the menu open. Dismissal returns to it:
    // cleared focus used to fall to the nav rail, which expands on focus
    // (user-reported now that the rail stays pinned while overlays are up).
    var lastInvoker: FocusRequester? = null
    // The menu's invoker, carried over when an action replaces the menu with
    // the playlist picker: closing the picker hands focus back to it too.
    var pickerInvoker: FocusRequester? = null
    internal var pickerRestoreFocus: (() -> Unit)? = null

    fun open(spec: ContextMenuSpec) {
        android.util.Log.d("AURA_MENU", "host.open \"${spec.title}\" actions=${spec.actions.map { it.name }}")
        current = spec
    }
    fun openPicker(tracks: List<Track>, invoker: FocusRequester? = null, restoreFocus: (() -> Unit)? = null) {
        android.util.Log.d("AURA_MENU", "picker open for ${tracks.size} track(s): ${tracks.map { it.name }}")
        pickerInvoker = invoker
        pickerRestoreFocus = restoreFocus
        pickerTracks = tracks
        current = null
        lastInvoker = null
    }
    fun close() {
        val main = android.os.Looper.getMainLooper()
        if (main != null && android.os.Looper.myLooper() != main) {
            android.os.Handler(main).post { clear() }
        } else {
            clear()
        }
    }

    private fun clear() {
        current = null
        pickerTracks = null
        lastInvoker = null
        pickerInvoker = null
        pickerRestoreFocus = null
    }
}

/**
 * Detects a held OK/ENTER on a focused element and fires onLongPress once per
 * hold. Detection is time-based (~500ms of a pressed-down key) so it works
 * with real remotes (key repeats) AND input injectors that hold down+up
 * without emitting repeats. Plain presses pass through to click handling; the
 * release after a hold is consumed so the menu doesn't ALSO trigger the click.
 * On menu targets, a Menu key press invokes the same callback on release.
 */
fun Modifier.contextMenuKeys(
    onLongPress: (() -> Unit)?,
    // The long-pressed node's own focus requester.
    // Recorded when the long-press fires so menu dismissal can hand focus
    // straight back; null for non-menu long-presses (e.g. remove chips).
    invoker: FocusRequester? = null,
    openOnMenuKey: Boolean = false
): Modifier = composed {
    var fired by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun fire() {
        if (invoker != null) ContextMenuHost.lastInvoker = invoker
        onLongPress?.invoke()
    }
    onPreviewKeyEvent { event ->
        if (onLongPress == null) return@onPreviewKeyEvent false
        val k = event.key
        if (openOnMenuKey && k == Key.Menu) {
            if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) fire()
            return@onPreviewKeyEvent true
        }
        if (k != Key.DirectionCenter && k != Key.Enter) return@onPreviewKeyEvent false
        val repeat = (event.nativeKeyEvent as android.view.KeyEvent).repeatCount
        when (event.type) {
            KeyEventType.KeyDown -> when {
                repeat == 0 -> {
                    // Start the hold timer; a release before it fires is a plain click.
                    holdJob?.cancel()
                    fired = false
                    holdJob = scope.launch {
                        kotlinx.coroutines.delay(500)
                        fired = true
                        fire()
                    }
                    false
                }
                repeat >= 1 && !fired -> {
                    // Real remote hold: repeats confirm the hold immediately.
                    holdJob?.cancel()
                    fired = true
                    fire()
                    true
                }
                else -> true // swallow further repeats while the menu is up
            }
            KeyEventType.KeyUp -> {
                holdJob?.cancel()
                if (fired) { fired = false; true } else false
            }
            else -> false
        }
    }
}

/**
 * Full-screen context menu on long-press. Focus is trapped inside, the first
 * action is focused on open, BACK dismisses.
 */
@Composable
fun ContextMenuOverlay(spec: ContextMenuSpec, onDismiss: () -> Unit) = OverlayFocusScope(spec) {
    ContextMenuContent(spec, ContextMenuHost.lastInvoker, onDismiss)
}

@Composable
private fun ContextMenuContent(spec: ContextMenuSpec, invoker: FocusRequester?, onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    val focus = rememberOverlayFocus("context_menu")
    val scope = rememberCoroutineScope()
    var preparing by remember(spec) { mutableStateOf(false) }
    var pickerError by remember(spec) { mutableStateOf(false) }
    val actions = spec.actions.ifEmpty { listOf(ContextAction("Close", R.string.action_close) {}) }
    // The opening hold started off-menu. Only accept repeats and releases
    // that match a fresh key-down received by this menu.
    val pressedOk = remember(spec) { mutableSetOf<Pair<Key, Int>>() }
    val swallowOk = Modifier.onPreviewKeyEvent { event ->
        val k = event.key
        if (k != Key.DirectionCenter && k != Key.Enter) return@onPreviewKeyEvent false
        val native = event.nativeKeyEvent
        val key = k to native.deviceId
        when (event.type) {
            KeyEventType.KeyDown -> {
                if (native.repeatCount != 0) return@onPreviewKeyEvent key !in pressedOk
                pressedOk.add(key)
                false
            }
            KeyEventType.KeyUp -> !pressedOk.remove(key)
            else -> false
        }
    }
    focus.Entry("action:0", spec)

    Box(Modifier.fillMaxSize().focusTraceRegion("context_menu").background(AuraColors.Scrim).then(swallowOk)) {
        Column(
            Modifier
                .align(Alignment.Center)
                .widthIn(max = AuraSizes.contextMenuWidth)
                .clip(AuraShapes.sheet)
                .background(Surface)
                .overlayInputTrap()
                .padding(AuraSpacing.lg)
        ) {
            androidx.tv.material3.Text(spec.title, fontSize = AuraTypography.title, color = TextPrimary,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            spec.subtitle?.let {
                androidx.tv.material3.Text(it, fontSize = AuraTypography.label, color = TextSecondary,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            if (preparing || pickerError) {
                androidx.tv.material3.Text(
                    stringResource(if (preparing) R.string.menu_loading_tracks else R.string.menu_tracks_failed),
                    color = TextSecondary
                )
            }
            Spacer(Modifier.height(AuraSpacing.md))
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .fillMaxHeight(0.7f)
            ) {
                actions.forEachIndexed { i, action ->
                    MenuAction(
                        label = stringResource(action.label),
                        icon = action.icon,
                        modifier = focus.target(
                            "action:$i",
                            up = (i - 1).takeIf { it >= 0 }?.let { "action:$it" },
                            down = (i + 1).takeIf { it < actions.size }?.let { "action:$it" }
                        )
                    ) {
                        if (!preparing) {
                            android.util.Log.d("AURA_MENU", "select[$i]=${action.name}")
                            val load = action.loadPicker
                            if (load == null) {
                                onDismiss()
                                action.onSelect()
                            } else {
                                preparing = true
                                pickerError = false
                                scope.launch {
                                    val tracks = load()
                                    preparing = false
                                    if (tracks.isNullOrEmpty()) pickerError = true
                                    else ContextMenuHost.openPicker(tracks, invoker, spec.restoreFocus)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(AuraSpacing.xxs))
                }
            }
        }
    }
}

/**
 * AppRoot-level hosts: the long-press menu itself and the playlist picker it
 * can open ("Add to playlist" reuses the existing picker dialog). Rendered as
 * the last child of the root Box so they draw over everything, incl. the
 * now-playing pill in the top bar. Closing either hands focus back to the
 * node that long-pressed the menu open, so cleared focus never falls through
 * to the nav rail — and a screen pushed from a menu action (e.g. "View
 * artist") sees the same entry state as a normal push from a focused card.
 */
@Composable
fun ContextMenuHosts(app: AuraApp) {
    val spec = ContextMenuHost.current
    val tracks = ContextMenuHost.pickerTracks
    val invoker = if (tracks != null) ContextMenuHost.pickerInvoker else ContextMenuHost.lastInvoker
    val runtime = LocalFocusRuntime.current
    var compatibilityReturn by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(spec, tracks, compatibilityReturn) {
        if (spec == null && tracks == null) {
            compatibilityReturn?.tryRequestFocus()
            compatibilityReturn = null
        }
    }
    if (spec != null || tracks != null) {
        val authoredReturn = if (tracks != null) ContextMenuHost.pickerRestoreFocus else spec?.restoreFocus
        OverlayFocusScope(Unit, invoker, restoreAfterFrame = true, authoredReturn = authoredReturn) {
            if (tracks != null) {
                com.hans.aura.ui.playlist.PlaylistPickerContent(app, tracks) {
                    if (runtime == null) compatibilityReturn = invoker
                    ContextMenuHost.pickerInvoker = null
                    ContextMenuHost.pickerRestoreFocus = null
                    ContextMenuHost.pickerTracks = null
                }
            } else if (spec != null) {
                key(spec) {
                    ContextMenuContent(spec, invoker) {
                        if (runtime == null) compatibilityReturn = invoker
                        ContextMenuHost.lastInvoker = null
                        ContextMenuHost.current = null
                    }
                }
            }
        }
    }
}

/**
 * One context-menu action. Focus has to be loud on TV — the old tv-material
 * Button only tinted its container, which read as "focus is somewhere" — so a
 * focused row gets a filled background, a 2dp neutral outline and an accent bar
 * on the leading edge.
 */
@Composable
private fun MenuAction(
    label: String,
    icon: Int? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Row(
        modifier
            .fillMaxWidth()
            .height(AuraSizes.minTarget)
            .clip(shape)
            .background(if (focused) SurfaceHigh else Color.Transparent)
            .then(
                if (focused) Modifier.border(AuraSizes.focusBorder, FocusOutline, shape) else Modifier
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(AuraSizes.rowAccentBarWidth)
                .height(AuraSpacing.lg)
                .background(
                    if (focused) Accent else Color.Transparent,
                    AuraShapes.pill
                )
        )
        Spacer(Modifier.width(AuraSpacing.sm))
        if (icon != null) {
            androidx.compose.material3.Icon(
                painter = androidx.compose.ui.res.painterResource(icon),
                contentDescription = null,
                tint = if (focused) Accent else TextSecondary,
                modifier = Modifier.size(AuraSizes.iconSmall)
            )
            Spacer(Modifier.width(AuraSpacing.sm))
        }
        androidx.tv.material3.Text(
            label,
            fontSize = AuraTypography.subtitle,
            color = if (focused) TextPrimary else TextSecondary
        )
    }
}
