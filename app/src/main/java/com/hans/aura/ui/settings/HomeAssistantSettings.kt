package com.hans.aura.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag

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
                AuraLog.i(AuraTag.HA, "settings enabled=$enabled")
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
                AuraLog.i(AuraTag.HA, "step=$next%")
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
                AuraLog.i(AuraTag.HA, "bridge jellyfin=$bridgeJellyfin")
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
                    AuraLog.i(AuraTag.HA, "capture keys=$captureKeys")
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
                    AuraLog.i(AuraTag.HA, "now playing button=$showNpVolume")
                }
            )
        }
    }
}
