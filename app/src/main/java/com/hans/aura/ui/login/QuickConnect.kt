@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.login

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.AuthStore
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRecovery
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.delay

/** The open Quick Connect panel: the code to read out, and what to poll for. */
internal data class QuickConnectPanel(
    val code: String,
    val serverUrl: String,
    /** Null in the debug/demo panel, which never touches the network. */
    val secret: String?,
    val demo: Boolean
)

internal suspend fun runQuickConnect(
    app: AuraApp,
    server: String,
    onBusyChange: (Boolean) -> Unit,
    onError: (UiText) -> Unit,
    onPanelChange: (QuickConnectPanel?) -> Unit,
    onRestoreOpener: () -> Unit,
    onSignedIn: () -> Unit
) {
    val api = runCatchingCancellable { app.jellyfin.apiForServer(server) }.getOrElse {
        onBusyChange(false)
        onError(UiText.Res(R.string.login_error_invalid_server))
        onRestoreOpener()
        return
    }
    val enabled = runCatchingCancellable { api.quickConnectEnabled() }.getOrElse { e ->
        onBusyChange(false)
        onError(UiText.Res(R.string.login_error_unreachable, listOf(e.message)))
        onRestoreOpener()
        Log.i("AURA_QC", "enabled check failed: ${e.message}")
        return
    }
    if (!enabled) {
        onBusyChange(false)
        onError(UiText.Res(R.string.quick_connect_error_disabled))
        onRestoreOpener()
        Log.i("AURA_QC", "disabled on $server")
        return
    }
    val res = runCatchingCancellable { api.quickConnectInitiate() }.getOrElse { e ->
        onBusyChange(false)
        onError(UiText.Res(R.string.quick_connect_error_start, listOf(e.message)))
        onRestoreOpener()
        Log.i("AURA_QC", "initiate failed: ${e.message}")
        return
    }
    val code = res.code
    if (code.isNullOrBlank() || res.secret.isBlank()) {
        onBusyChange(false)
        onError(UiText.Res(R.string.quick_connect_error_no_code))
        onRestoreOpener()
        Log.i("AURA_QC", "initiate returned no code/secret")
        return
    }
    onBusyChange(false)
    onPanelChange(QuickConnectPanel(code = code, serverUrl = server, secret = res.secret, demo = false))
    Log.i("AURA_QC", "waiting for approval")

    // Poll for up to ~4 minutes; the user has to pick up another device.
    repeat(120) {
        delay(2000)
        // A failed poll is transient and retried next tick; cancellation is rethrown.
        val state = runCatchingCancellable { api.quickConnectConnect(res.secret) }.getOrNull()
        if (state?.authenticated == true) {
            Log.i("AURA_QC", "authorised — exchanging the secret for a token")
            runCatchingCancellable { app.jellyfin.signInWithQuickConnect(server, res.secret) }
                .onSuccess { s ->
                    Log.i(
                        "AURA_QC",
                        "signed in via quick connect user=${s.userName} host=${AuthStore.host(s.serverUrl)}"
                    )
                    onPanelChange(null)
                    onSignedIn()
                }
                .onFailure { e ->
                    Log.i("AURA_QC", "token exchange failed: ${e.message}")
                    onPanelChange(null)
                    onError(UiText.Res(R.string.quick_connect_error_finish, listOf(e.message)))
                    onRestoreOpener()
                }
            return
        }
    }
    Log.i("AURA_QC", "timed out waiting for authorisation")
    onPanelChange(null)
    onError(UiText.Res(R.string.quick_connect_error_timeout))
    onRestoreOpener()
}

@Composable
internal fun QuickConnectOverlay(panel: QuickConnectPanel, onCancel: () -> Unit, focusSuspended: Boolean) {
    BackHandler(onBack = onCancel)
    val runtime = LocalFocusRuntime.current
    val scope = LocalFocusScope.current
    val cancelModifier = if (runtime != null && scope != null) {
        val cancel = FocusId(scope, QuickConnectRegion, TargetKey(CancelCode))
        FocusRecovery(runtime, scope, if (focusSuspended) emptyList() else listOf(cancel))
        Modifier.coordinatedFocusTarget(runtime, cancel, ownsMovement = true) {
            if (it == Dpad.Ok || it == Dpad.Back) Edge.DelegateToSystem else Edge.Stay
        }
    } else {
        val focus = remember { FocusRequester() }
        LaunchedEffect(focus) { focus.requestFocus() }
        Modifier.focusRequester(focus)
    }
    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("quick_connect")
            .background(AuraColors.DialogScrimSoft),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .width(AuraSizes.loginPanelWidth)
                .clip(AuraShapes.dialog)
                .background(MaterialTheme.colorScheme.surface)
                .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                // Trap the cursor inside the panel; DOWN must not fall
                // back into the login form behind the scrim.
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup()
                .padding(AuraSpacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                stringResource(R.string.quick_connect_title),
                fontSize = AuraTypography.headline,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(AuraSpacing.sm))
            Text(
                stringResource(R.string.quick_connect_instructions),
                fontSize = AuraTypography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(AuraSpacing.lg))
            Text(
                text = panel.code,
                fontSize = AuraTypography.hero,
                letterSpacing = 12.sp,
                color = Accent
            )
            Spacer(Modifier.height(AuraSpacing.md))
            Text(
                panel.serverUrl,
                fontSize = AuraTypography.label,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                if (panel.demo) "Demo panel (debug build)" else stringResource(R.string.quick_connect_waiting),
                fontSize = AuraTypography.label,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(AuraSpacing.lg))
            Button(
                onClick = onCancel,
                modifier = cancelModifier
            ) { Text(stringResource(R.string.action_cancel)) }
        }
    }
}
