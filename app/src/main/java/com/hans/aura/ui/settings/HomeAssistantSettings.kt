@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HaMediaPlayerInfo
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.OverlayFocusScope
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.overlayInputTrap
import com.hans.aura.ui.common.rememberOverlayFocus
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Which screen-root dialog the Home Assistant section can open. */
internal enum class HaDialogTarget { Credentials, Devices }

/**
 * Settings section for the Home Assistant volume bridge: server + access
 * token, target media_player entity, step size, Jellyfin remote bridging,
 * a live quick test bar and the opt-in extras behind "Advanced".
 *
 * The rows render inside the Settings LazyColumn; the two dialogs they open
 * are rendered at the SCREEN ROOT by SettingsScreen — a dialog nested in the
 * scrolling column is measured against that subtree and renders as an
 * invisible sliver. [onOpenDialog] therefore also hands back the origin row's
 * FocusRequester so SettingsScreen can restore focus on dismiss.
 */
@Composable
internal fun HomeAssistantVolumeSection(
    haVolume: HomeAssistantVolumeController,
    configTick: Int = 0,
    advancedOpen: Boolean = false,
    onToggleAdvanced: () -> Unit = {},
    onOpenDialog: (HaDialogTarget) -> Unit
) {
    val state by haVolume.state.collectAsState()
    val serverUrl = remember(configTick, state.configured) { Prefs.effectiveHaServerUrl() }
    var enabled by remember { mutableStateOf(Prefs.haVolumeEnabled) }
    var stepPercent by remember { mutableStateOf(Prefs.haVolumeStepPercent) }
    var bridgeJellyfin by remember { mutableStateOf(Prefs.haBridgeJellyfinVolume) }
    var captureKeys by remember { mutableStateOf(Prefs.haCaptureVolumeKeys) }
    var showNpVolume by remember { mutableStateOf(Prefs.haShowNowPlayingVolume) }

    Column {
        Text("Home Assistant volume", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
        Text(
            "Drive your AVR, soundbar, or TV via Home Assistant while keeping " +
                "Atmos passthrough at 100%.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
        Spacer(Modifier.height(AuraSpacing.sm))

        SettingsToggleRow(
            title = "Enable Home Assistant volume",
            subtitle = "Volume changes route through the Home Assistant entity selected below.",
            checked = enabled,
            focusKey = "ha_enabled",
            onToggle = {
                enabled = !enabled
                Prefs.haVolumeEnabled = enabled
                haVolume.refreshConfig()
                android.util.Log.i("AURA_HA_VOL", "settings enabled=$enabled")
            }
        )
        Spacer(Modifier.height(AuraSpacing.xs))

        HaActionRow(
            title = "Server & token",
            subtitle = serverUrl.ifBlank { "Not configured" },
            modifier = Modifier.settingsTarget("ha_server"),
            onClick = { onOpenDialog(HaDialogTarget.Credentials) }
        ) {
            HaStatusBadge(state)
        }
        Spacer(Modifier.height(AuraSpacing.xs))

        HaActionRow(
            title = "Target device",
            subtitle = if (Prefs.haEntityId.isBlank()) {
                "None — pick a volume-capable media player"
            } else {
                "${Prefs.haEntityName.ifBlank { Prefs.haEntityId }}  ·  ${Prefs.haEntityId}"
            },
            modifier = Modifier.settingsTarget("ha_device"),
            onClick = { onOpenDialog(HaDialogTarget.Devices) }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.supportsSet) HaTag("Set")
                if (state.supportsStep) HaTag("Step")
                if (state.supportsMute) HaTag("Mute")
            }
        }
        Spacer(Modifier.height(AuraSpacing.xs))

        HaCycleRow(
            title = "Volume step",
            subtitle = "Per-press change for entities with absolute volume control. Press OK to cycle.",
            value = "$stepPercent%",
            focusKey = "ha_step",
            onClick = {
                val next = when (stepPercent) {
                    2 -> 5
                    5 -> 10
                    else -> 2
                }
                stepPercent = next
                Prefs.haVolumeStepPercent = next
                haVolume.refreshConfig()
                android.util.Log.i("AURA_HA_VOL", "step=$next%")
            }
        )
        Spacer(Modifier.height(AuraSpacing.xs))

        SettingsToggleRow(
            title = "Bridge Jellyfin remote volume",
            subtitle = "Forward Jellyfin remote SetVolume / VolumeUp / VolumeDown / Mute " +
                "commands to Home Assistant.",
            checked = bridgeJellyfin,
            focusKey = "ha_bridge_jellyfin",
            onToggle = {
                bridgeJellyfin = !bridgeJellyfin
                Prefs.haBridgeJellyfinVolume = bridgeJellyfin
                haVolume.refreshConfig()
                android.util.Log.i("AURA_HA_VOL", "bridge jellyfin=$bridgeJellyfin")
            }
        )
        Spacer(Modifier.height(AuraSpacing.xs))

        // Live readout plus test buttons once the bridge is on and configured.
        // The controller touches lastInteractionMs, so the global Volume HUD
        // pill pops while testing from here too.
        if (state.enabled && state.configured) {
            HaQuickTestBar(state, haVolume)
            Spacer(Modifier.height(AuraSpacing.xs))
        }

        HaActionRow(
            title = "Advanced",
            subtitle = "TV remote key capture and the Now Playing volume button.",
            modifier = Modifier.settingsTarget("ha_advanced"),
            onClick = onToggleAdvanced
        ) {
            Text(
                if (advancedOpen) "Hide" else "Show",
                fontSize = 14.sp,
                color = TextSecondary
            )
        }
        if (advancedOpen) {
            Spacer(Modifier.height(AuraSpacing.xs))
            SettingsToggleRow(
                title = "Capture TV remote volume keys",
                subtitle = "Off by default so your TV remote keeps direct HDMI-CEC control. " +
                    "Turn on to route hardware volume keys through Home Assistant.",
                checked = captureKeys,
                focusKey = "ha_capture_keys",
                onToggle = {
                    captureKeys = !captureKeys
                    Prefs.haCaptureVolumeKeys = captureKeys
                    haVolume.refreshConfig()
                    android.util.Log.i("AURA_HA_VOL", "capture keys=$captureKeys")
                }
            )
            Spacer(Modifier.height(AuraSpacing.xs))
            SettingsToggleRow(
                title = "Show volume button on Now Playing",
                subtitle = "Adds a volume control button to the Now Playing transport bar.",
                checked = showNpVolume,
                focusKey = "ha_show_np_volume",
                onToggle = {
                    showNpVolume = !showNpVolume
                    Prefs.haShowNowPlayingVolume = showNpVolume
                    haVolume.refreshConfig()
                    android.util.Log.i("AURA_HA_VOL", "now playing button=$showNpVolume")
                }
            )
        }
    }
}

/** Clickable settings row with the same focus language as [SettingsToggleRow]. */
@Composable
private fun HaActionRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(if (focused) SurfaceHigh else Color.Transparent, shape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) FocusOutline else Border,
                shape = shape
            )
            // Before .clickable, per the app-wide rule — after it the flag
            // observes the non-focusable layout child and never flips.
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, fontSize = 16.sp, color = TextPrimary)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
        trailing()
    }
}

/** Cycle row (Off -> 15 -> ... style, cf. SleepTimerRow) with a trailing value pill. */
@Composable
private fun HaCycleRow(
    title: String,
    subtitle: String,
    value: String,
    focusKey: String,
    onClick: () -> Unit
) {
    HaActionRow(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.settingsTarget(focusKey),
        onClick = onClick
    ) {
        Text(
            value,
            fontSize = 15.sp,
            color = Accent,
            modifier = Modifier
                .background(AuraColors.PillBackgroundRaised, AuraShapes.pill)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        )
    }
}

/** Live level/mute readout with Vol − / Mute / Vol + test buttons. */
@Composable
private fun HaQuickTestBar(state: HaVolumeState, haVolume: HomeAssistantVolumeController) {
    val muted = state.muted == true
    val readout = when {
        muted -> "Muted"
        state.level != null -> "${(state.level * 100).roundToInt()}%"
        else -> "—"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Surface, AuraShapes.control)
            .border(AuraSizes.hairline, Border, AuraShapes.control)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Quick test", fontSize = 14.sp, color = TextSecondary)
        Spacer(Modifier.width(AuraSpacing.md))
        Text(readout, fontSize = 16.sp, color = if (muted) TextSecondary else TextPrimary)
        Spacer(Modifier.weight(1f))
        androidx.tv.material3.Button(
            onClick = haVolume::volumeDown,
            modifier = Modifier.settingsTarget("ha_test_down")
        ) {
            Text("Vol \u2212")
        }
        Spacer(Modifier.width(AuraSpacing.sm))
        androidx.tv.material3.Button(
            onClick = haVolume::toggleMute,
            modifier = Modifier.settingsTarget("ha_test_mute")
        ) {
            Text(if (muted) "Unmute" else "Mute")
        }
        Spacer(Modifier.width(AuraSpacing.sm))
        androidx.tv.material3.Button(
            onClick = haVolume::volumeUp,
            modifier = Modifier.settingsTarget("ha_test_up")
        ) {
            Text("Vol +")
        }
    }
}

/** Small rounded capability/status tag ("Set", "Connected", "Step"...). */
@Composable
private fun HaTag(text: String, color: Color = TextSecondary) {
    Text(
        text,
        fontSize = 11.sp,
        color = color,
        modifier = Modifier
            .background(AuraColors.PillBackground, AuraShapes.badge)
            .border(AuraSizes.hairline, Border, AuraShapes.badge)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

/** Live connection status for the Server & token row. */
@Composable
private fun HaStatusBadge(state: HaVolumeState) {
    val colors = MaterialTheme.colorScheme
    when {
        !state.configured -> Unit
        state.connected -> HaTag("Connected", colors.primary)
        state.lastError != null -> HaTag("Error", AuraColors.ErrorText)
        else -> HaTag("Offline")
    }
}

/**
 * Server URL + access token dialog. Save & Test runs the real HA probe
 * first: only a successful test saves the credentials (a TV has no other
 * recovery path for a wrong token), and a failure is surfaced inline.
 *
 * Rendered at the SCREEN ROOT by SettingsScreen, focus-trapped, BACK dismisses.
 */
@Composable
internal fun HaCredentialsDialog(
    haVolume: HomeAssistantVolumeController,
    origin: FocusId? = null,
    onDismiss: () -> Unit
) = OverlayFocusScope(Unit, origin = origin) {
    BackHandler { onDismiss() }
    val scope = rememberCoroutineScope()
    val focus = rememberOverlayFocus("ha_credentials")
    var serverUrl by remember { mutableStateOf(Prefs.effectiveHaServerUrl()) }
    var token by remember { mutableStateOf(Prefs.effectiveHaAccessToken()) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val saveEnabled = !busy && serverUrl.isNotBlank() && token.isNotBlank()
    val belowToken = if (saveEnabled) "save" else "cancel"

    focus.Entry("url")

    val saveAndTest: (Boolean) -> Unit = saveAndTest@{ moveFocusToCancel ->
        val url = serverUrl.trim()
        val tok = token.trim()
        if (busy || url.isBlank() || tok.isBlank()) return@saveAndTest
        busy = true
        feedback = null
        if (moveFocusToCancel) {
            // Move focus off Save before disabling it so FocusRuntime keeps an
            // active modal target while testing and after a failed test.
            focus.move("cancel")
        }
        scope.launch {
            haVolume.testConnection(url, tok)
                .onSuccess {
                    // Retarget guard: a saved server change means the remembered
                    // entity belongs to a DIFFERENT Home Assistant installation.
                    // Clear it BEFORE refreshConfig so volume commands can never
                    // land on a same-named media_player elsewhere. Token rotation
                    // on the same server (normalized base unchanged) keeps it.
                    val previousBase =
                        HomeAssistantClient.normalizeBaseUrl(Prefs.effectiveHaServerUrl())
                    val newBase = HomeAssistantClient.normalizeBaseUrl(url)
                    if (previousBase.isNotBlank() && !previousBase.equals(newBase, ignoreCase = true)) {
                        Prefs.haEntityId = ""
                        Prefs.haEntityName = ""
                        android.util.Log.i(
                            "AURA_HA_VOL", "server changed: cleared volume target"
                        )
                    }
                    Prefs.haServerUrl = url
                    Prefs.haAccessToken = tok
                    haVolume.refreshConfig()
                    android.util.Log.i("AURA_HA_VOL", "credentials saved, test ok url=$url")
                    feedback = "Connected — credentials saved." to false
                    delay(900)
                    onDismiss()
                }
                .onFailure { e ->
                    android.util.Log.w("AURA_HA_VOL", "test connection failed: ${e.message}")
                    feedback =
                        "Could not reach Home Assistant: ${e.message ?: "connection failed"}" to true
                    busy = false
                }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("ha_credentials")
            .background(AuraColors.DialogScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = AuraSizes.dialogWidth)
                .clip(AuraShapes.dialog)
                .background(Surface)
                .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                // Trap the cursor: without this DOWN escapes to the settings
                // list behind the scrim.
                .overlayInputTrap()
                .padding(AuraSpacing.xl)
        ) {
            Text("Home Assistant server", fontSize = AuraTypography.title, color = TextPrimary)
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                "Create a long-lived access token under Home Assistant \u2192 your " +
                    "profile \u2192 Security.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(Modifier.height(AuraSpacing.lg))

            AuraTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                placeholder = "http://homeassistant.local:8123",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(focus.target("url", down = "token", delegate = setOf(Dpad.Left, Dpad.Right)))
                    // A material3 TextField consumes direction keys for caret
                    // movement before focus search runs — route them in the
                    // preview pass (same pattern as the playlist dialogs).
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionDown, Key.DirectionCenter, Key.Enter -> {
                                focus.move("token")
                                true
                            }
                            else -> false
                        }
                    }
            )
            Spacer(Modifier.height(AuraSpacing.md))
            AuraTextField(
                value = token,
                onValueChange = { token = it },
                placeholder = "Access token",
                secure = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { saveAndTest(false) },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(focus.target("token", up = "url", down = belowToken, delegate = setOf(Dpad.Left, Dpad.Right)))
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionUp -> {
                                focus.move("url")
                                true
                            }
                            Key.DirectionDown -> {
                                focus.move(belowToken)
                                true
                            }
                            Key.DirectionCenter, Key.Enter -> {
                                saveAndTest(false)
                                true
                            }
                            else -> false
                        }
                    }
            )
            feedback?.let { (text, isError) ->
                Spacer(Modifier.height(AuraSpacing.sm))
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) AuraColors.ErrorText else TextPrimary
                )
            }
            Spacer(Modifier.height(AuraSpacing.lg))
            Row(horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)) {
                androidx.tv.material3.Button(
                    onClick = { saveAndTest(true) },
                    enabled = saveEnabled,
                    modifier = focus.target("save", enabled = saveEnabled, up = "token", right = "cancel")
                ) {
                    Text(if (busy) "Testing\u2026" else "Save & test")
                }
                androidx.tv.material3.Button(
                    onClick = onDismiss,
                    modifier = focus.target("cancel", up = "token", left = "save".takeIf { saveEnabled })
                ) {
                    Text("Cancel")
                }
            }
        }
    }
}

/**
 * Entity picker over `haVolume.discoverDevices(...)`: every volume-capable
 * `media_player` with friendly name, entity_id, state and capability badges.
 * Selecting one saves the entity prefs, refreshes the controller and closes.
 * Rendered at the SCREEN ROOT by SettingsScreen.
 */
@Composable
internal fun HaEntityPickerDialog(
    haVolume: HomeAssistantVolumeController,
    origin: FocusId? = null,
    onDismiss: () -> Unit
) = OverlayFocusScope(Unit, origin = origin) {
    BackHandler { onDismiss() }
    val focus = rememberOverlayFocus("ha_devices")
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var devices by remember { mutableStateOf<List<HaMediaPlayerInfo>>(emptyList()) }
    val url = Prefs.effectiveHaServerUrl()
    val token = Prefs.effectiveHaAccessToken()
    val configured = url.isNotBlank() && token.isNotBlank()

    LaunchedEffect(configured) {
        if (!configured) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        haVolume.discoverDevices(url, token)
            .onSuccess { found ->
                devices = found.sortedBy { it.friendlyName.lowercase() }
                android.util.Log.i(
                    "AURA_HA_VOL", "discovered ${found.size} volume media player(s)"
                )
            }
            .onFailure {
                error = it.message ?: "discovery failed"
                android.util.Log.w("AURA_HA_VOL", "discovery failed: ${it.message}")
            }
        loading = false
    }
    focus.Entry(if (devices.isNotEmpty()) "device:0" else "close", token = devices)

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("ha_devices")
            .background(AuraColors.DialogScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .clip(AuraShapes.dialog)
                .background(Surface)
                .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                .overlayInputTrap()
                .padding(AuraSpacing.xl)
        ) {
            Text("Choose a device", fontSize = AuraTypography.title, color = TextPrimary)
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                "Volume-capable media_player entities on this Home Assistant server.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(Modifier.height(AuraSpacing.md))
            when {
                !configured -> Text(
                    "Configure the server URL and access token first.",
                    fontSize = AuraTypography.body,
                    color = TextPrimary
                )
                loading -> Text(
                    "Loading devices\u2026",
                    fontSize = AuraTypography.body,
                    color = TextSecondary
                )
                error != null -> Text(
                    "Could not load devices: $error",
                    style = MaterialTheme.typography.bodySmall,
                    color = AuraColors.ErrorText
                )
                devices.isEmpty() -> Text(
                    "No volume-capable media players found.",
                    fontSize = AuraTypography.body,
                    color = TextSecondary
                )
                else -> Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .background(Border.copy(alpha = 0.3f), AuraShapes.card)
                        .focusGroup()
                        .verticalScroll(rememberScrollState())
                ) {
                    devices.forEachIndexed { index, device ->
                        HaDeviceRow(
                            device = device,
                            modifier = focus.target(
                                key = "device:$index",
                                up = if (index > 0) "device:${index - 1}" else null,
                                down = if (index + 1 < devices.size) "device:${index + 1}" else "close"
                            )
                        ) {
                            Prefs.haEntityId = device.entityId
                            Prefs.haEntityName = device.friendlyName
                            haVolume.refreshConfig()
                            android.util.Log.i(
                                "AURA_HA_VOL",
                                "selected ${device.entityId} \"${device.friendlyName}\""
                            )
                            onDismiss()
                        }
                    }
                }
            }
            Spacer(Modifier.height(AuraSpacing.lg))
            Row(horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)) {
                androidx.tv.material3.Button(
                    onClick = onDismiss,
                    modifier = focus.target(
                        key = "close",
                        up = if (devices.isNotEmpty()) "device:${devices.lastIndex}" else null
                    )
                ) {
                    Text("Close")
                }
            }
        }
    }
}

/** One media_player row: name, entity id, state and volume capability tags. */
@Composable
private fun HaDeviceRow(
    device: HaMediaPlayerInfo,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .background(
                if (focused) AuraColors.FocusedFill else Color.Transparent,
                AuraShapes.control
            )
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) AuraColors.CursorRing else Color.Transparent,
                shape = AuraShapes.control
            )
            // Before the focus target, as everywhere else in the app.
            .onFocusChanged { focused = it.isFocused }
            .clickable { onSelect() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(
                    device.friendlyName,
                    fontSize = 16.sp,
                    color = TextPrimary,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal
                )
                Text(device.entityId, fontSize = 12.sp, color = TextSecondary)
            }
            Text(device.state, fontSize = 12.sp, color = TextSecondary)
            Spacer(Modifier.width(AuraSpacing.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (device.supportsSet) HaTag("Set")
                if (device.supportsStep) HaTag("Step")
                if (device.supportsMute) HaTag("Mute")
            }
        }
    }
}
