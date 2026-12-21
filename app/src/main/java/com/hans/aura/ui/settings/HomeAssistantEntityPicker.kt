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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HaMediaPlayerInfo
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.OverlayFocusScope
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.overlayInputTrap
import com.hans.aura.ui.common.rememberOverlayFocus
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag

/**
 * Entity picker over `haVolume.discoverDevices(...)`: every volume-capable
 * `media_player` with friendly name, entity_id, state and capability badges.
 * Selecting one saves the entity prefs, refreshes the controller and closes.
 * Rendered at the SCREEN ROOT by SettingsScreen. Discovery failures show a
 * clean message with a Retry button; the raw error stays in logcat.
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
    var failed by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf<List<HaMediaPlayerInfo>>(emptyList()) }
    var attempt by remember { mutableIntStateOf(0) }
    val url = Prefs.effectiveHaServerUrl()
    val token = Prefs.effectiveHaAccessToken()
    val configured = url.isNotBlank() && token.isNotBlank()

    LaunchedEffect(configured, attempt) {
        if (!configured) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        failed = false
        haVolume.discoverDevices(url, token)
            .onSuccess { found ->
                // listVolumeMediaPlayers already orders by power/availability,
                // then name — do not re-sort alphabetically on top of that.
                devices = found
                AuraLog.i(
                    AuraTag.HA, "discovered ${found.size} volume media player(s)"
                )
            }
            .onFailure {
                failed = true
                // Snippet is class + sanitized reason, never a raw body dump.
                AuraLog.w(AuraTag.HA, "discovery failed: ${sanitizeLogDetail(it)}")
            }
        loading = false
    }
    focus.Entry(
        when {
            devices.isNotEmpty() -> "device:0"
            failed -> "retry"
            else -> "close"
        },
        token = attempt to devices
    )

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
            Text(
                stringResource(R.string.ha_picker_title),
                fontSize = AuraTypography.title,
                color = TextPrimary
            )
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                stringResource(R.string.ha_picker_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(Modifier.height(AuraSpacing.md))
            when {
                !configured -> Text(
                    stringResource(R.string.ha_picker_not_configured),
                    fontSize = AuraTypography.body,
                    color = TextPrimary
                )
                loading -> Text(
                    stringResource(R.string.ha_picker_loading),
                    fontSize = AuraTypography.body,
                    color = TextSecondary
                )
                failed -> {
                    Text(
                        stringResource(R.string.ha_picker_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = AuraColors.ErrorText
                    )
                    Spacer(Modifier.height(AuraSpacing.sm))
                    androidx.tv.material3.Button(
                        onClick = { attempt++ },
                        modifier = focus.target("retry", down = "close")
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
                devices.isEmpty() -> Text(
                    stringResource(R.string.ha_picker_empty),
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
                            AuraLog.i(
                                AuraTag.HA,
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
                        up = when {
                            devices.isNotEmpty() -> "device:${devices.lastIndex}"
                            failed -> "retry"
                            else -> null
                        }
                    )
                ) {
                    Text(stringResource(R.string.action_close))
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
                if (device.supportsSet) HaTag(stringResource(R.string.ha_tag_set))
                if (device.supportsStep) HaTag(stringResource(R.string.ha_tag_step))
                if (device.supportsMute) HaTag(stringResource(R.string.ha_tag_mute))
            }
        }
    }
}
