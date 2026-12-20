package com.hans.aura.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HaVolumeState
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import kotlin.math.roundToInt

/** Which screen-root dialog the Home Assistant section can open. */
internal enum class HaDialogTarget { Credentials, Devices }

/**
 * Settings section for the Home Assistant volume bridge: server + access
 * token, target media_player entity, step size, Jellyfin remote bridging,
 * a live quick test bar and the opt-in extras behind "Advanced".
 *
 * Rows render inside the Settings LazyColumn; the dialogs they open (see
 * [HaDialogTarget]) render at the SCREEN ROOT in SettingsScreen, which also
 * restores focus to the opening row on dismiss — [onOpenDialog] only reports
 * the request.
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
        Text(stringResource(R.string.ha_settings_title), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
        Text(
            stringResource(R.string.ha_settings_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )
        Spacer(Modifier.height(AuraSpacing.sm))

        SettingsToggleRow(
            title = stringResource(R.string.ha_enable_title),
            subtitle = stringResource(R.string.ha_enable_subtitle),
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
            title = stringResource(R.string.ha_server_row),
            subtitle = serverUrl.ifBlank { stringResource(R.string.ha_server_not_configured) },
            modifier = Modifier.settingsTarget("ha_server"),
            onClick = { onOpenDialog(HaDialogTarget.Credentials) }
        ) {
            HaStatusBadge(state)
        }
        Spacer(Modifier.height(AuraSpacing.xs))

        HaActionRow(
            title = stringResource(R.string.ha_device_row),
            subtitle = if (Prefs.haEntityId.isBlank()) {
                stringResource(R.string.ha_device_none)
            } else {
                "${Prefs.haEntityName.ifBlank { Prefs.haEntityId }}  ·  ${Prefs.haEntityId}"
            },
            modifier = Modifier.settingsTarget("ha_device"),
            onClick = { onOpenDialog(HaDialogTarget.Devices) }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.supportsSet) HaTag(stringResource(R.string.ha_tag_set))
                if (state.supportsStep) HaTag(stringResource(R.string.ha_tag_step))
                if (state.supportsMute) HaTag(stringResource(R.string.ha_tag_mute))
            }
        }
        Spacer(Modifier.height(AuraSpacing.xs))

        HaCycleRow(
            title = stringResource(R.string.ha_step_row),
            subtitle = stringResource(R.string.ha_step_subtitle),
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
            title = stringResource(R.string.ha_bridge_row),
            subtitle = stringResource(R.string.ha_bridge_subtitle),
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

        // Live readout + test buttons; the controller touches lastInteractionMs,
        // so the global Volume HUD pill pops while testing from here too.
        if (state.enabled && state.configured) {
            HaQuickTestBar(state, haVolume)
            Spacer(Modifier.height(AuraSpacing.xs))
        }

        HaActionRow(
            title = stringResource(R.string.ha_advanced_row),
            subtitle = stringResource(R.string.ha_advanced_subtitle),
            modifier = Modifier.settingsTarget("ha_advanced"),
            onClick = onToggleAdvanced
        ) {
            Text(
                stringResource(if (advancedOpen) R.string.ha_advanced_hide else R.string.ha_advanced_show),
                fontSize = 14.sp,
                color = TextSecondary
            )
        }
        if (advancedOpen) {
            Spacer(Modifier.height(AuraSpacing.xs))
            SettingsToggleRow(
                title = stringResource(R.string.ha_capture_keys_title),
                subtitle = stringResource(R.string.ha_capture_keys_subtitle),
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
                title = stringResource(R.string.ha_np_volume_title),
                subtitle = stringResource(R.string.ha_np_volume_subtitle),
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
            // Before .clickable, per the app-wide rule — placed after it the
            // flag observes the non-focusable layout child and never flips.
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

/** Focus IDs rendered by [HaQuickTestBar] for the current entity capabilities. */
internal fun haQuickTestFocusIds(state: HaVolumeState): List<String> = buildList {
    val canStep = state.supportsSet || state.supportsStep
    if (canStep) add("ha_test_down")
    if (state.supportsMute) add("ha_test_mute")
    if (canStep) add("ha_test_up")
}

/**
 * Live level/mute readout with Vol − / Mute / Vol + test buttons, gated on the
 * entity's capabilities — an unsupported control is not drawn, and
 * [haQuickTestFocusIds] keeps [SettingsScreen]'s focus graph in lockstep.
 */
@Composable
private fun HaQuickTestBar(state: HaVolumeState, haVolume: HomeAssistantVolumeController) {
    val canStep = state.supportsSet || state.supportsStep
    val canMute = state.supportsMute
    val muted = state.muted == true
    val readout = when {
        muted -> stringResource(R.string.volume_muted)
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
        Text(stringResource(R.string.ha_quick_test), fontSize = 14.sp, color = TextSecondary)
        Spacer(Modifier.width(AuraSpacing.md))
        Text(readout, fontSize = 16.sp, color = if (muted) TextSecondary else TextPrimary)
        Spacer(Modifier.weight(1f))
        if (canStep) {
            androidx.tv.material3.Button(
                onClick = haVolume::volumeDown,
                modifier = Modifier.settingsTarget("ha_test_down")
            ) {
                Text(stringResource(R.string.volume_step_down))
            }
            Spacer(Modifier.width(AuraSpacing.sm))
        }
        if (canMute) {
            androidx.tv.material3.Button(
                onClick = haVolume::toggleMute,
                modifier = Modifier.settingsTarget("ha_test_mute")
            ) {
                Text(if (muted) stringResource(R.string.action_unmute) else stringResource(R.string.action_mute))
            }
            Spacer(Modifier.width(AuraSpacing.sm))
        }
        if (canStep) {
            androidx.tv.material3.Button(
                onClick = haVolume::volumeUp,
                modifier = Modifier.settingsTarget("ha_test_up")
            ) {
                Text(stringResource(R.string.volume_step_up))
            }
        }
    }
}

/** Small rounded capability/status tag ("Set", "Connected", "Step"...). */@Composable
internal fun HaTag(text: String, color: Color = TextSecondary) {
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
        state.connected -> HaTag(stringResource(R.string.ha_status_connected), colors.primary)
        state.lastError != null -> HaTag(stringResource(R.string.ha_status_error), AuraColors.ErrorText)
        else -> HaTag(stringResource(R.string.ha_status_offline))
    }
}