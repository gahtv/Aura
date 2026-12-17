package com.hans.aura.ui.common

import android.view.KeyEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

@Composable
internal fun BackNavigableDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    Dialog(onDismissRequest, properties) {
        val window = (LocalView.current.parent as DialogWindowProvider).window
        val dialog = remember(window) { window.callback as ComponentDialog }
        DisposableEffect(dialog) {
            dialog.setOnKeyListener { _, code, event ->
                if (code == event.navigationKeyCode) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    dialog.onBackPressedDispatcher.onBackPressed()
                }
                true
            }
            onDispose { dialog.setOnKeyListener(null) }
        }
        content()
    }
}
