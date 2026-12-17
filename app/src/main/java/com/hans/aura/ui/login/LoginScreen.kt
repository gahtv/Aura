@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package com.hans.aura.ui.login

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent.FLAG_SOFT_KEYBOARD
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hans.aura.AuraApp
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.RegionId
import com.hans.aura.ui.common.TargetKey
import com.hans.aura.ui.common.coordinatedFocusTarget
import com.hans.aura.ui.common.requestFocusOnFrame
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The open Quick Connect panel: the code to read out, and what to poll for. */
private data class QuickConnectPanel(
    val code: String,
    val serverUrl: String,
    /** Null in the debug/demo panel, which never touches the network. */
    val secret: String?,
    val demo: Boolean
)

@Composable
fun LoginScreen(
    app: AuraApp,
    onSignedIn: () -> Unit,
    initialServerUrl: String? = null,
    /** Debug deep link: render the Quick Connect panel with this fake code. */
    debugDemoCode: String? = null,
    /** Debug deep link: start a real Quick Connect against the filled URL. */
    debugStartQuickConnect: Boolean = false
) {
    // Prefilled after "Sign in again" (the server address survives the
    // sign-out); empty after "Change server" / a fresh install.
    var serverUrl by remember { mutableStateOf(initialServerUrl.orEmpty()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var qcPanel by remember { mutableStateOf<QuickConnectPanel?>(null) }
    var qcJob by remember { mutableStateOf<Job?>(null) }
    val cancelFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val imeVisible = loginImeVisible()
    var fieldsFocused by remember { mutableStateOf(false) }
    var keepKeyboardOpen by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        keepKeyboardOpen = imeVisible && fieldsFocused
    }

    // With the URL already provided, send the cursor straight to the username
    // field — otherwise the user has to tab past a field they don't need.
    val usernameFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (initialServerUrl.isNullOrBlank()) return@LaunchedEffect
        usernameFocus.requestFocusOnFrame()
    }

    fun cancelQuickConnect() {
        qcJob?.cancel()
        qcJob = null
        if (qcPanel != null) android.util.Log.i("AURA_QC", "cancelled by user")
        qcPanel = null
    }

    /**
     * Quick Connect: ask the server for a code, show it, and poll until another
     * Jellyfin client authorises it. This is the only way to sign in on a TV
     * without typing a password with a D-pad.
     */
    fun startQuickConnect() {
        if (busy) return
        val server = serverUrl.trim()
        if (server.isBlank()) {
            error = "Enter the server address first."
            return
        }
        busy = true
        error = null
        qcJob = scope.launch {
            val api = app.jellyfin.apiForServer(server)
            val enabled = runCatchingCancellable { api.quickConnectEnabled() }.getOrElse { e ->
                busy = false
                error = "Could not reach the server. Check the URL: ${e.message}"
                android.util.Log.i("AURA_QC", "enabled check failed: ${e.message}")
                return@launch
            }
            if (!enabled) {
                busy = false
                error = "Quick Connect is off on this server (Dashboard > General > Quick Connect)."
                android.util.Log.i("AURA_QC", "disabled on $server")
                return@launch
            }
            val res = runCatchingCancellable { api.quickConnectInitiate() }.getOrElse { e ->
                busy = false
                error = "Quick Connect could not start: ${e.message}"
                android.util.Log.i("AURA_QC", "initiate failed: ${e.message}")
                return@launch
            }
            val code = res.code
            if (code.isNullOrBlank() || res.secret.isBlank()) {
                busy = false
                error = "The server returned no Quick Connect code."
                android.util.Log.i("AURA_QC", "initiate returned no code/secret")
                return@launch
            }
            busy = false
            qcPanel = QuickConnectPanel(code = code, serverUrl = server, secret = res.secret, demo = false)
            android.util.Log.i("AURA_QC", "pending code=$code server=$server")

            // Poll for up to ~4 minutes; the user has to pick up another device.
            repeat(120) {
                delay(2000)
                // A failed poll is transient and retried next tick; cancellation is rethrown.
                val state = runCatchingCancellable { api.quickConnectConnect(res.secret) }.getOrNull()
                if (state?.authenticated == true) {
                    android.util.Log.i("AURA_QC", "authorised — exchanging the secret for a token")
                    runCatchingCancellable { app.jellyfin.signInWithQuickConnect(server, res.secret) }
                        .onSuccess { s ->
                            android.util.Log.i(
                                "AURA_QC",
                                "signed in via quick connect user=${s.userName} host=${com.hans.aura.data.AuthStore.host(s.serverUrl)}"
                            )
                            qcPanel = null
                            onSignedIn()
                        }
                        .onFailure { e ->
                            android.util.Log.i("AURA_QC", "token exchange failed: ${e.message}")
                            qcPanel = null
                            error = "Quick Connect could not finish: ${e.message}"
                        }
                    return@launch
                }
            }
            android.util.Log.i("AURA_QC", "timed out waiting for authorisation")
            qcPanel = null
            error = "Quick Connect timed out. Try again."
        }
    }

    // Debug deep link (aura_debug_screen quickconnect): panel with a fake code,
    // no network, so the layout can be checked headlessly.
    LaunchedEffect(debugDemoCode) {
        if (debugDemoCode != null) {
            qcPanel = QuickConnectPanel(
                code = debugDemoCode,
                serverUrl = serverUrl.ifBlank { "http://server:8096" },
                secret = null,
                demo = true
            )
            android.util.Log.i("AURA_QC", "demo panel code=$debugDemoCode")
        }
    }

    // Debug deep link: --es aura_debug_screen quickconnect --es aura_debug_auth
    // qcstart runs the real initiate/poll flow against the prefilled URL, so the
    // end-to-end path is testable without driving the D-pad through the form
    // (a focused TextField eats arrow keys).
    LaunchedEffect(debugStartQuickConnect) {
        if (debugStartQuickConnect) {
            android.util.Log.i("AURA_QC", "debug start for server=${serverUrl.trim()}")
            delay(400)
            startQuickConnect()
        }
    }

    fun submitPassword() {
        if (busy || serverUrl.isBlank() || username.isBlank()) return
        busy = true
        error = null
        scope.launch {
            runCatchingCancellable { app.jellyfin.signIn(serverUrl, username, password) }
                .onSuccess { onSignedIn() }
                .onFailure { e ->
                    error = when {
                        e.message?.contains("401") == true -> "Wrong username or password."
                        else -> "Could not reach the server. Check the URL: ${e.message}"
                    }
                }
            busy = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = AuraSizes.loginHorizontalInset),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Aura",
                style = MaterialTheme.typography.displayLarge,
                letterSpacing = 8.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                text = "Your Jellyfin library, direct to your receiver",
                fontSize = AuraTypography.body,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val savedProfiles = remember(serverUrl) {
                app.jellyfin.auth.profilesForServer(serverUrl)
            }
            if (savedProfiles.isNotEmpty()) {
                Spacer(Modifier.height(AuraSpacing.lg))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    savedProfiles.forEach { profile ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .mirrorReturnTarget("profile:${profile.serverUrl}:${profile.userId}")
                                .clip(AuraShapes.control)
                                .clickable {
                                    app.jellyfin.auth.save(profile)
                                    onSignedIn()
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(com.hans.aura.ui.theme.Accent),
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
                                color = com.hans.aura.ui.theme.TextPrimary,
                                fontSize = AuraTypography.caption
                            )
                        }
                    }
                }
                Spacer(Modifier.height(AuraSpacing.lg))
            } else {
                Spacer(Modifier.height(AuraSpacing.xxl))
            }

            Column(
                modifier = Modifier.onFocusChanged {
                    fieldsFocused = it.hasFocus
                    if (!it.hasFocus) keepKeyboardOpen = false
                }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(AuraSpacing.md)
            ) {
                LoginTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    placeholder = "http://server:8096",
                    imeAction = ImeAction.Next,
                    keepKeyboardOpen = keepKeyboardOpen,
                    modifier = Modifier.mirrorReturnTarget("server")
                )
                LoginTextField(
                    value = username,
                    onValueChange = { username = it },
                    placeholder = "Username",
                    imeAction = ImeAction.Next,
                    keepKeyboardOpen = keepKeyboardOpen,
                    modifier = Modifier.mirrorReturnTarget("username").focusRequester(usernameFocus)
                )
                LoginTextField(
                    value = password,
                    onValueChange = { password = it },
                    placeholder = "Password",
                    secure = true,
                    imeAction = ImeAction.Done,
                    keepKeyboardOpen = keepKeyboardOpen,
                    modifier = Modifier.mirrorReturnTarget("password"),
                    onKeyboardAction = { submitPassword() }
                )
            }
            Spacer(Modifier.height(AuraSpacing.lg))

            error?.let {
                Text(text = it, color = AuraColors.ErrorText, fontSize = AuraTypography.bodySmall)
                Spacer(Modifier.height(AuraSpacing.sm))
            }

            Button(
                onClick = { submitPassword() },
                enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank(),
                modifier = Modifier.mirrorReturnTarget("sign-in").width(AuraSizes.loginFormWidth)
            ) {
                Text(if (busy) "Signing in..." else "Sign in")
            }
            Spacer(Modifier.height(AuraSpacing.sm))
            // Sign in from a phone/computer: no password typed on the TV remote.
            Button(
                onClick = { startQuickConnect() },
                enabled = !busy && serverUrl.isNotBlank(),
                modifier = Modifier.mirrorReturnTarget("quick-connect").width(AuraSizes.loginFormWidth)
            ) {
                Text("Sign in with a code")
            }
        }

        // Quick Connect panel — screen root, over the form, holding focus.
        qcPanel?.let { panel ->
            BackHandler { cancelQuickConnect() }
            LaunchedEffect(panel) {
                cancelFocus.requestFocusOnFrame()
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
                        .border(
                            AuraSizes.hairline,
                            com.hans.aura.ui.theme.Border,
                            AuraShapes.dialog
                        )
                        // Trap the cursor inside the panel; DOWN must not fall
                        // back into the login form behind the scrim.
                        .focusProperties { onExit = { cancelFocusChange() } }
                        .focusGroup()
                        .padding(AuraSpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Quick Connect", fontSize = AuraTypography.headline, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(AuraSpacing.sm))
                    Text(
                        "On your phone or computer, open Jellyfin, then Settings \u2192 " +
                            "Quick Connect, and enter this code:",
                        fontSize = AuraTypography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(AuraSpacing.lg))
                    Text(
                        text = panel.code,
                        fontSize = AuraTypography.hero,
                        letterSpacing = 12.sp,
                        color = com.hans.aura.ui.theme.Accent
                    )
                    Spacer(Modifier.height(AuraSpacing.md))
                    Text(
                        panel.serverUrl,
                        fontSize = AuraTypography.label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(AuraSpacing.xs))
                    Text(
                        if (panel.demo) "Demo panel (debug build)" else "Waiting for approval\u2026",
                        fontSize = AuraTypography.label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(AuraSpacing.lg))
                    Button(
                        onClick = { cancelQuickConnect() },
                        modifier = Modifier.focusRequester(cancelFocus)
                    ) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun Modifier.mirrorReturnTarget(key: String): Modifier {
    val runtime = LocalFocusRuntime.current ?: return this
    val scope = LocalFocusScope.current ?: return this
    return coordinatedFocusTarget(runtime, FocusId(scope, RegionId("login"), TargetKey(key))) {
        Edge.DelegateToSystem
    }
}

@Composable
private fun loginImeVisible(): Boolean {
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
private fun LoginTextField(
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
