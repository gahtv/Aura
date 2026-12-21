package com.hans.aura.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.ui.focus.FocusRequester
import com.hans.aura.model.Track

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

/**
 * State holder for the long-press context menu and the playlist picker it can
 * open. Owned by the app's [com.hans.aura.di.AppContainer] (`contextMenu`), so
 * any screen can open the menu and the shell renders it on top.
 */
class ContextMenuHost {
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
