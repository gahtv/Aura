package com.hans.aura.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.ui.common.textLocale
import com.hans.aura.ui.library.SortPill
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

/** Which screen a fresh launch opens on; the active choice is the filled pill. */
@Composable
internal fun StartScreenSection() {
    var selected by remember { mutableStateOf(NavSpec.startScreen(Prefs.startScreen)) }
    androidx.tv.material3.Text(stringResource(R.string.settings_start_screen), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    androidx.tv.material3.Text(
        stringResource(R.string.settings_start_screen_help),
        style = MaterialTheme.typography.bodySmall, color = TextSecondary
    )
    Spacer(Modifier.height(AuraSpacing.sm))
    Row(horizontalArrangement = Arrangement.spacedBy(AuraSpacing.xs)) {
        NavSpec.startScreens.forEach { screen ->
            SortPill(
                label = startScreenLabel(screen),
                selected = screen == selected,
                modifier = Modifier.settingsTarget("start:${NavSpec.key(screen)}"),
                onClick = {
                    selected = screen
                    Prefs.startScreen = NavSpec.key(screen)
                }
            )
        }
    }
}

@Composable
private fun startScreenLabel(screen: Screen): String = stringResource(
    when (screen) {
        Screen.Playlists -> R.string.kinds_playlists
        Screen.Albums -> R.string.kinds_albums
        Screen.Artists -> R.string.kinds_artists
        Screen.Tracks -> R.string.kinds_tracks
        else -> RailDestination.forStack(listOf(screen)).label
    }
)

/**
 * Generic on/off row. Focus flag wired BEFORE
 * .clickable (the app-wide rule) so the focused border actually renders.
 */
@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    titleColor: Color = TextPrimary,
    subtitleStyle: TextStyle = MaterialTheme.typography.bodySmall,
    focusKey: String = title,
    onToggle: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Row(
        modifier
            .settingsTarget(focusKey)
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(if (focused) SurfaceHigh else Color.Transparent, shape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) FocusOutline else Border,
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onToggle() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            androidx.tv.material3.Text(title, fontSize = 16.sp, color = titleColor)
            if (subtitle != null) {
                androidx.tv.material3.Text(subtitle, style = subtitleStyle, color = TextSecondary)
            }
        }
        // The row owns the click; the switch is a pure indicator.
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF191410),
                checkedTrackColor = Accent,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = SurfaceHigh
            )
        )
    }
}

/**
 * Sleep-timer row for Settings: the same Off -> 15 -> 30 -> 45 -> 60 cycle as
 * the Now Playing chip, showing the time left. The timer pauses playback and
 * leaves the queue intact.
 */
@Composable
internal fun SleepTimerRow(player: PlayerConnection) {
    val remaining by player.sleepRemaining.collectAsState()
    var step by remember { mutableIntStateOf(0) }
    val presets = listOf(15, 30, 45, 60)
    LaunchedEffect(remaining != null) { if (remaining == null) step = 0 }
    val leftMs = remaining
    val note = when {
        leftMs != null ->
            stringResource(R.string.settings_sleep_note_left, com.hans.aura.ui.common.formatDuration(leftMs))
        step in 1..4 -> stringResource(R.string.settings_sleep_note_minutes, presets[step - 1])
        else -> stringResource(R.string.settings_sleep_note_off)
    }
    SettingsToggleRow(
        title = stringResource(R.string.settings_sleep_title),
        subtitle = note,
        checked = remaining != null,
        focusKey = "sleep",
        onToggle = {
            step = (step + 1) % (presets.size + 1)
            if (step == 0) player.cancelSleepTimer()
            else player.startSleepTimer(presets[step - 1] * 60)
        }
    )
}

/**
 * One timing correction for the lyrics of every track. LEFT and RIGHT change it in
 * small steps, OK puts it back to zero. A positive value shows the lyrics earlier.
 */
@Composable
internal fun LyricsTimingRow() {
    var offsetMs by remember { mutableLongStateOf(Prefs.lyricsGlobalOffsetMs) }
    fun set(value: Long) {
        Prefs.lyricsGlobalOffsetMs = value
        offsetMs = Prefs.lyricsGlobalOffsetMs
        android.util.Log.i("AURA_LYRICS", "global offset ms=$offsetMs")
    }
    val locale = LocalResources.current.textLocale()
    val value = when {
        offsetMs == 0L -> stringResource(R.string.settings_lyrics_timing_in_sync)
        offsetMs > 0 -> stringResource(
            R.string.settings_lyrics_timing_earlier, String.format(locale, "%.2f", offsetMs / 1000.0)
        )
        else -> stringResource(
            R.string.settings_lyrics_timing_later, String.format(locale, "%.2f", -offsetMs / 1000.0)
        )
    }
    Box(
        Modifier.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val step = Prefs.LYRICS_GLOBAL_OFFSET_STEP_MS
            when (event.key) {
                Key.DirectionRight -> { set(offsetMs + step); true }
                Key.DirectionLeft -> { set(offsetMs - step); true }
                else -> false
            }
        }
    ) {
        SettingsValueRow(
            title = stringResource(R.string.settings_lyrics_timing, value),
            subtitle = stringResource(R.string.settings_lyrics_timing_help),
            onClick = { set(0L) }
        )
    }
}

/** A row that shows its value in the title and has no switch. */
@Composable
private fun SettingsValueRow(title: String, subtitle: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Column(
        Modifier
            .settingsTarget("lyrics_timing", adjustsValue = true)
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(if (focused) SurfaceHigh else Color.Transparent, shape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) FocusOutline else Border,
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        androidx.tv.material3.Text(title, fontSize = 16.sp, color = TextPrimary)
        androidx.tv.material3.Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
}

/**
 * The installed flavour's name — "Aura" for the Jellyfin build, or the
 * secondary build's app name.
 */
@Composable
internal fun appName(): String = stringResource(R.string.app_name)
