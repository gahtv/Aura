@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.hans.aura.ui.common

import android.util.Log
import android.view.KeyEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusListener
import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.Owner
import androidx.compose.ui.node.requireLayoutNode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogWindowProvider
import com.hans.aura.BuildConfig

private object TraceSemantics {
    val region = SemanticsPropertyKey<String>("AuraFocusRegion")
    val item = SemanticsPropertyKey<String>("AuraFocusItem")
}

internal fun Modifier.focusTraceRegion(region: String): Modifier =
    if (BuildConfig.DEBUG) semantics { this[TraceSemantics.region] = region } else this

internal fun Modifier.focusTraceItem(role: String, stableKey: String? = null): Modifier =
    if (BuildConfig.DEBUG) semantics {
        this[TraceSemantics.item] = if (stableKey == null) role else "$role#${FocusTrace.alias(role, stableKey)}"
    } else this

@Composable
internal fun InstallFocusTrace(window: String) {
    if (!BuildConfig.DEBUG) return
    val view = LocalView.current
    val owner = view as? Owner ?: return
    val dialogWindow = (view as? DialogWindowProvider)?.window
        ?: (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(owner, window, dialogWindow) {
        val focus = owner.focusOwner
        val initial = focus.activeFocusTargetNode
        var previous = describeTarget(initial)
        val listener = object : FocusListener {
            override fun onFocusChanged(
                previousFocus: FocusTargetModifierNode?,
                currentFocus: FocusTargetModifierNode?
            ) {
                val next = describeTarget(currentFocus)
                FocusTrace.transition(window, previous, next)
                previous = next
            }
        }
        FocusTrace.transition(window, null, previous, "observer_attached")
        focus.listeners.add(listener)
        val original = dialogWindow?.callback
        val callback = original?.let {
            object : Window.Callback by it {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    return FocusTrace.withKey(event) { it.dispatchKeyEvent(event) }
                }
            }
        }
        if (callback != null) dialogWindow.callback = callback
        onDispose {
            focus.listeners.remove(listener)
            if (dialogWindow?.callback === callback && callback != null) dialogWindow.callback = original
        }
    }
}

private fun describeTarget(target: FocusTargetModifierNode?): String? {
    if (target == null) return null
    if (!target.node.isAttached) return "detached"
    return runCatching {
        val layout = target.requireLayoutNode()
        val semantics = layout.semanticsConfiguration
        val role = semantics?.getOrNull(SemanticsProperties.Role)?.toString() ?: when {
            semantics?.contains(SemanticsActions.SetText) == true -> "text_field"
            semantics?.contains(SemanticsActions.OnClick) == true -> "action"
            else -> "focus_target"
        }
        val item = semantics?.getOrNull(TraceSemantics.item) ?: role
        val regions = generateSequence(layout) { it.parent }
            .mapNotNull { it.semanticsConfiguration?.getOrNull(TraceSemantics.region) }
            .toList().asReversed()
        val bounds = layout.coordinates.boundsInWindow()
        "${regions.joinToString("/").ifEmpty { "unscoped" }}/$item" +
            ":${layout.semanticsId}@${bounds.left.toInt()},${bounds.top.toInt()}," +
            "${bounds.right.toInt()},${bounds.bottom.toInt()}"
    }.getOrDefault("unavailable")
}

internal object FocusTrace {
    private const val Tag = "AuraFocus"
    private data class Input(val seq: Long, val code: Int, val action: Int, val repeat: Int)
    private var input: Input? = null
    private var sequence = 0L
    private var reason: String? = null
    private val aliases = mutableMapOf<Pair<String, String>, Int>()

    fun alias(role: String, key: String): Int = aliases.getOrPut(role to key) { aliases.size + 1 }

    fun <T> withKey(event: KeyEvent, block: () -> T): T {
        if (event.keyCode !in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER &&
            event.navigationKeyCode != KeyEvent.KEYCODE_BACK && event.keyCode != KeyEvent.KEYCODE_ENTER &&
            event.keyCode != KeyEvent.KEYCODE_MENU && event.keyCode != KeyEvent.KEYCODE_TAB
        ) return block()
        val previous = input
        val next = Input(++sequence, event.keyCode, event.action, event.repeatCount)
        input = next
        Log.d(Tag, "event=key ${next.fields()}")
        try {
            return block()
        } finally {
            input = previous
        }
    }

    fun <T> because(label: String, block: () -> T): T {
        val old = reason
        reason = label
        try {
            return block()
        } finally {
            reason = old
        }
    }

    fun transition(window: String, before: String?, after: String?, explicitReason: String? = null) {
        val why = explicitReason ?: reason ?: when {
            after == null -> "cleared"
            input != null -> "user_key"
            before == null -> "unattributed_gain"
            else -> "unattributed_move"
        }
        Log.d(Tag, "event=focus window=$window reason=$why before=${before ?: "none"} " +
            "after=${after ?: "none"} ${input?.fields() ?: "key=none"}")
    }

    fun rail(expanded: Boolean) {
        Log.d(Tag, "event=rail region=rail expanded=$expanded ${input?.fields() ?: "key=none"}")
    }

    fun window(active: Boolean) {
        Log.d(Tag, "event=window window=activity active=$active")
    }

    fun shadow(fields: String) {
        Log.d(Tag, "event=shadow $fields ${input?.fields() ?: "key=none"}")
    }

    private fun Input.fields() = "seq=$seq key=$code action=$action repeat=$repeat"
}
