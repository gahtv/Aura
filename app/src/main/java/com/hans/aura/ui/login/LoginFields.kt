package com.hans.aura.ui.login

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent.FLAG_SOFT_KEYBOARD
import android.view.ViewTreeObserver
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.tv.material3.Text
import com.hans.aura.data.ServerBackend
import com.hans.aura.data.Session
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

@Composable
internal fun BackendSelectorRow(
    backends: List<ServerBackend>,
    selected: ServerBackend,
    graph: LoginFocusGraph,
    runtime: FocusRuntime?,
    focusScope: ScopeId?,
    enabled: Boolean,
    onFocusKey: (String) -> Unit,
    onSelect: (ServerBackend) -> Unit
) {
    Row(
        modifier = Modifier.width(AuraSizes.loginFormWidth),
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        backends.forEach { backend ->
            val isSelected = backend == selected
            var isFocused by remember { mutableStateOf(false) }
            val containerColor = when {
                isSelected -> Accent
                isFocused -> AuraColors.FocusedFill
                else -> AuraColors.PillBackground
            }
            val contentColor = when {
                isSelected -> AuraColors.OnAccent
                isFocused -> TextPrimary
                else -> TextSecondary
            }
            val border = when {
                isFocused -> BorderStroke(AuraSizes.focusBorder, AuraColors.CursorRing)
                isSelected -> BorderStroke(AuraSizes.hairline, Accent)
                else -> BorderStroke(AuraSizes.hairline, Border)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(AuraSizes.minTarget)
                    .then(
                        graph.modifier(
                            runtime = runtime,
                            scope = focusScope,
                            key = backendFocusKey(backend),
                            formVisible = enabled,
                            onFocused = onFocusKey
                        )
                    )
                    .onFocusChanged { isFocused = it.isFocused }
                    .clip(AuraShapes.pill)
                    .background(containerColor)
                    .border(border, AuraShapes.pill)
                    .semantics { this.selected = isSelected }
                    .clickable(enabled = enabled, role = Role.Tab) { onSelect(backend) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = backend.displayName,
                    color = contentColor,
                    fontSize = AuraTypography.bodySmall,
                    fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
internal fun SavedProfileRow(
    profiles: List<Session>,
    graph: LoginFocusGraph,
    runtime: FocusRuntime?,
    focusScope: ScopeId?,
    enabled: Boolean,
    onFocusKey: (String) -> Unit,
    onSelect: (Session) -> Unit
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        profiles.forEach { profile ->
            var isFocused by remember { mutableStateOf(false) }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = graph.modifier(runtime, focusScope, "profile:${profile.userId}", enabled, onFocused = onFocusKey)
                    .onFocusChanged { isFocused = it.isFocused }
                    .clip(AuraShapes.control)
                    .background(if (isFocused) AuraColors.FocusedFill else Color.Transparent)
                    .border(
                        width = if (isFocused) AuraSizes.focusBorder else 0.dp,
                        color = if (isFocused) AuraColors.CursorRing else Color.Transparent,
                        shape = AuraShapes.control
                    )
                    .clickable { onSelect(profile) }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Accent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = profile.userName.take(1).uppercase(),
                        color = AuraColors.OnAccent,
                        fontSize = AuraTypography.title
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = profile.userName,
                    color = TextPrimary,
                    fontSize = AuraTypography.caption
                )
            }
        }
    }
}

@Composable
internal fun loginImeVisible(): Boolean {
    val view = LocalView.current
    var visible by remember(view) { mutableStateOf(false) }
    DisposableEffect(view) {
        val updateVisibility = ViewTreeObserver.OnGlobalLayoutListener {
            visible = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        updateVisibility.onGlobalLayout()
        view.viewTreeObserver.addOnGlobalLayoutListener(updateVisibility)
        onDispose { view.viewTreeObserver.removeOnGlobalLayoutListener(updateVisibility) }
    }
    return visible
}

@Composable
internal fun LoginTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    imeAction: ImeAction,
    keepKeyboardOpen: Boolean,
    modifier: Modifier = Modifier,
    secure: Boolean = false,
    onKeyboardAction: KeyboardActionHandler? = null
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var keyboardActivated by remember { mutableStateOf(false) }
    LaunchedEffect(keepKeyboardOpen) {
        if (!keepKeyboardOpen) keyboardActivated = false
    }

    fun activateKeyboard() {
        if (keyboardActivated || keepKeyboardOpen) keyboard?.show() else keyboardActivated = true
    }

    AuraTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        modifier = modifier
            .width(AuraSizes.loginFormWidth)
            .focusRequester(focusRequester)
            .onFocusChanged { if (!it.isFocused) keyboardActivated = false }
            .onPreviewKeyEvent { event ->
                if (!event.isLoginActivationKey()) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyUp) activateKeyboard()
                true
            }
            .semantics {
                onClick {
                    if (!focusRequester.requestFocus()) return@onClick false
                    activateKeyboard()
                    true
                }
            },
        secure = secure,
        keyboardOptions = KeyboardOptions(
            imeAction = imeAction,
            showKeyboardOnFocus = keyboardActivated || keepKeyboardOpen
        ),
        onKeyboardAction = onKeyboardAction
    )
}

private fun KeyEvent.isLoginActivationKey(): Boolean {
    if (nativeKeyEvent.flags and FLAG_SOFT_KEYBOARD != 0) return false
    return when (key) {
        Key.DirectionCenter -> true
        Key.Enter, Key.NumPadEnter -> {
            val event = nativeKeyEvent
            val isAlphabeticKeyboard = event.device?.let {
                it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
            } ?: (event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD)
            event.isFromSource(InputDevice.SOURCE_DPAD) || !isAlphabeticKeyboard
        }
        else -> false
    }
}
