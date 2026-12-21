@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package com.hans.aura.ui.login

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.ServerBackend
import com.hans.aura.di.BackendFactory
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.FocusRecovery
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.Canvas
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    app: AuraApp,
    onSignedIn: () -> Unit,
    initialServerUrl: String? = null,
    initialBackend: ServerBackend = ServerBackend.JELLYFIN,
    /** Debug deep link: render the Quick Connect panel with this fake code. */
    debugDemoCode: String? = null,
    /** Debug deep link: start a real Quick Connect against the filled URL. */
    debugStartQuickConnect: Boolean = false,
    focusSuspended: Boolean = false
) {
    CoordinatedFocusScope("login", ScopeKind.Destination) {
        LoginForm(
            app = app,
            onSignedIn = onSignedIn,
            initialServerUrl = initialServerUrl,
            initialBackend = initialBackend,
            debugDemoCode = debugDemoCode,
            debugStartQuickConnect = debugStartQuickConnect,
            focusSuspended = focusSuspended
        )
    }
}

@Composable
private fun LoginForm(
    app: AuraApp,
    onSignedIn: () -> Unit,
    initialServerUrl: String?,
    initialBackend: ServerBackend,
    debugDemoCode: String?,
    debugStartQuickConnect: Boolean,
    focusSuspended: Boolean
) {
    var selectedBackend by remember { mutableStateOf(initialBackend) }
    var serverUrl by remember { mutableStateOf(initialServerUrl.orEmpty()) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var plexToken by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<UiText?>(null) }
    var busy by remember { mutableStateOf(false) }
    var qcPanel by remember { mutableStateOf<QuickConnectPanel?>(null) }
    var qcJob by remember { mutableStateOf<Job?>(null) }
    val runtime = LocalFocusRuntime.current
    val focusScope = LocalFocusScope.current
    var qcOrigin by remember { mutableStateOf<FocusId?>(null) }
    var restoreCodeOpener by remember { mutableStateOf(false) }
    var lastFocused by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val imeVisible = loginImeVisible()
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler(enabled = imeVisible && qcPanel == null) { keyboard?.hide() }
    var fieldsFocused by remember { mutableStateOf(false) }
    var keepKeyboardOpen by remember { mutableStateOf(false) }
    LaunchedEffect(imeVisible) {
        keepKeyboardOpen = imeVisible && fieldsFocused
    }

    val backendSupported = BackendFactory.isSupported(selectedBackend)
    val savedProfiles = remember(serverUrl, selectedBackend) {
        app.container.auth.profilesForServer(serverUrl, selectedBackend)
    }
    val fieldKeys = if (selectedBackend.usesTokenAuth) {
        listOf(ServerField, TokenField)
    } else {
        listOf(ServerField, UsernameField, PasswordField)
    }
    val hasRequiredInput = if (selectedBackend.usesTokenAuth) {
        serverUrl.isNotBlank() && plexToken.isNotBlank()
    } else {
        serverUrl.isNotBlank() && username.isNotBlank()
    }
    val canSignIn = !busy && backendSupported && hasRequiredInput
    val canUseCode = !busy && backendSupported && selectedBackend.supportsQuickConnect && serverUrl.isNotBlank()
    val graph = LoginFocusGraph(
        backends = ServerBackend.entries.map(::backendFocusKey),
        profiles = savedProfiles.map { "profile:${it.userId}" },
        fieldKeys = fieldKeys,
        canSignIn = canSignIn,
        canUseCode = canUseCode
    )
    if (runtime != null && focusScope != null) {
        val entry = when {
            initialServerUrl.isNullOrBlank() -> ServerField
            selectedBackend.usesTokenAuth -> TokenField
            else -> UsernameField
        }
        val busyFallback = if (selectedBackend.usesTokenAuth) TokenField else PasswordField
        val preferred = lastFocused?.takeIf { it in graph.targets } ?: if (busy) busyFallback else entry
        val candidates = (listOf(preferred) + graph.targets).distinct().map { LoginFocusGraph.id(focusScope, it) }
        FocusRecovery(runtime, focusScope, if (qcPanel == null && !focusSuspended) candidates else emptyList())
        LaunchedEffect(qcPanel, busy, restoreCodeOpener, focusSuspended) {
            if (qcPanel == null && !busy && !focusSuspended && restoreCodeOpener) {
                restoreCodeOpener = false
                val origin = qcOrigin ?: LoginFocusGraph.id(focusScope, SignInWithCode)
                if (origin.key.value in graph.targets) {
                    lastFocused = origin.key.value
                    runtime.enter(origin)
                }
            }
        }
    }

    fun cancelQuickConnect() {
        qcJob?.cancel()
        qcJob = null
        if (qcPanel != null) Log.i("AURA_QC", "cancelled by user")
        qcPanel = null
        restoreCodeOpener = true
    }

    fun startQuickConnect() {
        if (busy || !selectedBackend.supportsQuickConnect || !backendSupported) return
        val server = serverUrl.trim()
        if (server.isBlank()) {
            error = UiText.Res(R.string.login_error_no_server)
            return
        }
        busy = true
        error = null
        qcOrigin = runtime?.actualTarget()?.takeIf { it.scope == focusScope }
        qcJob = scope.launch {
            runQuickConnect(
                app = app,
                server = server,
                onBusyChange = { busy = it },
                onError = { error = it },
                onPanelChange = { qcPanel = it },
                onRestoreOpener = { restoreCodeOpener = true },
                onSignedIn = onSignedIn
            )
        }
    }

    LaunchedEffect(debugDemoCode) {
        if (debugDemoCode != null) {
            qcPanel = QuickConnectPanel(
                code = debugDemoCode,
                serverUrl = serverUrl.ifBlank { ServerBackend.JELLYFIN.defaultUrlPlaceholder },
                secret = null,
                demo = true
            )
            Log.i("AURA_QC", "demo panel code=$debugDemoCode")
        }
    }

    LaunchedEffect(debugStartQuickConnect) {
        if (debugStartQuickConnect) {
            Log.i("AURA_QC", "debug start for server=${serverUrl.trim()}")
            delay(400)
            startQuickConnect()
        }
    }

    fun submitSignIn() {
        if (!canSignIn) return
        busy = true
        error = null
        scope.launch {
            runCatchingCancellable {
                BackendFactory.signIn(
                    backend = selectedBackend,
                    jellyfin = app.container.jellyfin,
                    serverUrl = serverUrl,
                    username = username,
                    password = password,
                    token = plexToken,
                    // Backend-agnostic session store and device id: Plex and
                    // Navidrome sign in against these, not the Jellyfin client.
                    auth = app.container.auth,
                    deviceId = app.container.deviceId
                )
            }
                .onSuccess { onSignedIn() }
                .onFailure { e ->
                    error = when {
                        e.message?.contains("401") == true -> UiText.Res(R.string.login_error_credentials)
                        else -> UiText.Res(R.string.login_error_unreachable, listOf(e.message))
                    }
                }
            busy = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Canvas)
            .background(
                Brush.radialGradient(
                    colors = listOf(Accent.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(960f, 120f),
                    radius = 900f
                )
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AuraSizes.loginHorizontalInset, vertical = AuraSpacing.sm),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Aura",
                style = MaterialTheme.typography.displayLarge.copy(fontSize = 48.sp, lineHeight = 52.sp),
                letterSpacing = 8.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(AuraSpacing.xxs))
            Text(
                text = stringResource(R.string.login_tagline),
                fontSize = AuraTypography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(AuraSpacing.md))

            Column(
                modifier = Modifier
                    .clip(AuraShapes.dialog)
                    .background(Surface)
                    .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                    .padding(horizontal = AuraSpacing.xl, vertical = AuraSpacing.md),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                BackendSelectorRow(
                    backends = ServerBackend.entries,
                    selected = selectedBackend,
                    graph = graph,
                    runtime = runtime,
                    focusScope = focusScope,
                    enabled = qcPanel == null && !busy,
                    onFocusKey = { lastFocused = it },
                    onSelect = { backend ->
                        if (backend != selectedBackend) {
                            selectedBackend = backend
                            error = null
                        }
                    }
                )

                if (savedProfiles.isNotEmpty()) {
                    Spacer(Modifier.height(AuraSpacing.sm))
                    SavedProfileRow(
                        profiles = savedProfiles,
                        graph = graph,
                        runtime = runtime,
                        focusScope = focusScope,
                        enabled = qcPanel == null,
                        onFocusKey = { lastFocused = it },
                        onSelect = { profile ->
                            app.container.auth.save(profile)
                            onSignedIn()
                        }
                    )
                }

                Spacer(Modifier.height(AuraSpacing.sm))

                Column(
                    modifier = Modifier.onFocusChanged {
                        fieldsFocused = it.hasFocus
                        if (!it.hasFocus) keepKeyboardOpen = false
                    }.focusGroup(),
                    verticalArrangement = Arrangement.spacedBy(AuraSpacing.xs)
                ) {
                    LoginTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        placeholder = selectedBackend.defaultUrlPlaceholder,
                        imeAction = ImeAction.Next,
                        keepKeyboardOpen = keepKeyboardOpen,
                        modifier = graph.modifier(runtime, focusScope, ServerField, qcPanel == null, imeVisible) {
                            lastFocused = it
                        }
                    )
                    if (selectedBackend.usesTokenAuth) {
                        LoginTextField(
                            value = plexToken,
                            onValueChange = { plexToken = it },
                            placeholder = stringResource(R.string.login_plex_token),
                            secure = true,
                            imeAction = ImeAction.Done,
                            keepKeyboardOpen = keepKeyboardOpen,
                            modifier = graph.modifier(runtime, focusScope, TokenField, qcPanel == null, imeVisible) {
                                lastFocused = it
                            },
                            onKeyboardAction = { submitSignIn() }
                        )
                        Text(
                            text = stringResource(R.string.login_plex_token_hint),
                            color = TextSecondary,
                            fontSize = AuraTypography.caption,
                            modifier = Modifier.width(AuraSizes.loginFormWidth)
                        )
                    } else {
                        LoginTextField(
                            value = username,
                            onValueChange = { username = it },
                            placeholder = stringResource(R.string.login_username),
                            imeAction = ImeAction.Next,
                            keepKeyboardOpen = keepKeyboardOpen,
                            modifier = graph.modifier(runtime, focusScope, UsernameField, qcPanel == null, imeVisible) {
                                lastFocused = it
                            }
                        )
                        LoginTextField(
                            value = password,
                            onValueChange = { password = it },
                            placeholder = stringResource(R.string.login_password),
                            secure = true,
                            imeAction = ImeAction.Done,
                            keepKeyboardOpen = keepKeyboardOpen,
                            modifier = graph.modifier(runtime, focusScope, PasswordField, qcPanel == null, imeVisible) {
                                lastFocused = it
                            },
                            onKeyboardAction = { submitSignIn() }
                        )
                    }
                }

                Spacer(Modifier.height(AuraSpacing.sm))

                if (!backendSupported) {
                    Text(
                        text = stringResource(R.string.login_backend_coming_soon, selectedBackend.displayName),
                        color = TextSecondary,
                        fontSize = AuraTypography.bodySmall
                    )
                    Spacer(Modifier.height(AuraSpacing.sm))
                }

                error?.let {
                    Text(text = it.resolve(), color = AuraColors.ErrorText, fontSize = AuraTypography.bodySmall)
                    Spacer(Modifier.height(AuraSpacing.sm))
                }

                Button(
                    onClick = { submitSignIn() },
                    enabled = canSignIn && qcPanel == null,
                    modifier = graph.modifier(runtime, focusScope, SignIn, qcPanel == null) {
                        lastFocused = it
                    }.width(AuraSizes.loginFormWidth)
                ) {
                    Text(stringResource(if (busy) R.string.login_signing_in else R.string.login_sign_in))
                }

                if (selectedBackend.supportsQuickConnect) {
                    Spacer(Modifier.height(AuraSpacing.xs))
                    Button(
                        onClick = { startQuickConnect() },
                        enabled = canUseCode && qcPanel == null,
                        modifier = graph.modifier(runtime, focusScope, SignInWithCode, qcPanel == null) {
                            lastFocused = it
                        }.width(AuraSizes.loginFormWidth)
                    ) {
                        Text(stringResource(R.string.login_with_code))
                    }
                }
            }
        }

        qcPanel?.let { panel ->
            CoordinatedFocusScope("quick_connect", ScopeKind.Modal) {
                QuickConnectOverlay(panel, ::cancelQuickConnect, focusSuspended)
            }
        }
    }
}
