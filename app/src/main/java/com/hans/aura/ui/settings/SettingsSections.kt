package com.hans.aura.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.data.SourceSessionSnapshot
import com.hans.aura.ui.common.ConfirmDialog
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.rememberAppContainer
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

@Composable
internal fun SettingsServerAndLibraryHeader(
    app: AuraApp,
    session: SourceSessionSnapshot,
    refreshTick: Int,
    onConfirm: (String) -> Unit,
    onRefreshLibrary: () -> Unit
) {
    androidx.tv.material3.Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
    Spacer(Modifier.height(24.dp))

    androidx.tv.material3.Text(stringResource(R.string.settings_server), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    androidx.tv.material3.Text(
        "${com.hans.aura.data.ServerBackend.fromId(session.backend).displayName} · ${session.serverUrl}",
        fontSize = 14.sp,
        color = TextSecondary
    )
    Spacer(Modifier.height(6.dp))
    androidx.tv.material3.Text(
        stringResource(R.string.settings_signed_in_as, session.userName),
        fontSize = 14.sp, color = TextSecondary
    )
    androidx.tv.material3.Text(
        "${appName()} ${com.hans.aura.BuildConfig.VERSION_NAME}",
        fontSize = 13.sp, color = TextSecondary
    )
    Spacer(Modifier.height(16.dp))
    Row {
        androidx.tv.material3.Button(
            onClick = { onConfirm("again") },
            modifier = Modifier.settingsTarget("again")
        ) {
            androidx.tv.material3.Text(stringResource(R.string.settings_sign_in_again))
        }
        Spacer(Modifier.width(16.dp))
        androidx.tv.material3.Button(
            onClick = { onConfirm("server") },
            modifier = Modifier.settingsTarget("server")
        ) {
            androidx.tv.material3.Text(stringResource(R.string.settings_change_server))
        }
    }
    Spacer(Modifier.height(10.dp))
    androidx.tv.material3.Text(
        stringResource(R.string.settings_server_note),
        fontSize = 13.sp, color = TextSecondary
    )
    Spacer(Modifier.height(32.dp))

    androidx.tv.material3.Text(stringResource(R.string.settings_library), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    androidx.tv.material3.Text(
        stringResource(R.string.settings_library_note),
        fontSize = 13.sp, color = TextSecondary
    )
    Spacer(Modifier.height(8.dp))
    val lastManual = remember(refreshTick) { app.container.session.libraryCache.lastManualRefreshAtMs }
    val lastLoaded = remember(refreshTick) { app.container.session.libraryCache.lastLoadedAtMs }
    androidx.tv.material3.Text(
        stringResource(
            R.string.settings_last_refresh,
            com.hans.aura.ui.common.relativeTime(LocalResources.current, lastManual)
        ),
        fontSize = 14.sp, color = TextPrimary
    )
    androidx.tv.material3.Text(
        stringResource(
            R.string.settings_data_loaded,
            com.hans.aura.ui.common.relativeTime(LocalResources.current, lastLoaded)
        ),
        fontSize = 14.sp, color = TextSecondary
    )
    Spacer(Modifier.height(12.dp))
    Row {
        androidx.tv.material3.Button(
            modifier = Modifier.settingsTarget("refresh"),
            onClick = onRefreshLibrary
        ) {
            androidx.tv.material3.Text(stringResource(R.string.settings_refresh_now))
        }
        Spacer(Modifier.width(16.dp))
    }
    LibraryIndexSetting(app)
    Spacer(Modifier.height(32.dp))

    androidx.tv.material3.Text(stringResource(R.string.settings_libraries), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    androidx.tv.material3.Text(
        stringResource(R.string.settings_libraries_note),
        fontSize = 13.sp, color = TextSecondary
    )
    Spacer(Modifier.height(10.dp))
}

@Composable
internal fun SettingsPlaybackSection(player: PlayerConnection?) {
    androidx.tv.material3.Text(stringResource(R.string.settings_playback), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    Spacer(Modifier.height(10.dp))
    val atmosFilter = rememberAppContainer().atmosFilter
    var atmosOnly by remember { mutableStateOf(Prefs.atmosOnly) }
    SettingsToggleRow(
        title = stringResource(R.string.settings_atmos_only_title),
        subtitle = stringResource(R.string.settings_atmos_only_note),
        checked = atmosOnly,
        focusKey = "atmos",
        onToggle = {
            atmosOnly = !atmosOnly
            atmosFilter.setEnabled(atmosOnly)
        }
    )
    Spacer(Modifier.height(8.dp))
    var autoplay by remember { mutableStateOf(Prefs.autoplayMusic) }
    SettingsToggleRow(
        title = stringResource(R.string.settings_autoplay_title),
        subtitle = stringResource(R.string.settings_autoplay_note),
        checked = autoplay,
        focusKey = "autoplay",
        onToggle = {
            autoplay = !autoplay
            Prefs.autoplayMusic = autoplay
            android.util.Log.i("AURA_AUTOPLAY", "pref=$autoplay")
        }
    )
    Spacer(Modifier.height(8.dp))
    var ambientNp by remember { mutableStateOf(Prefs.ambientNowPlaying) }
    SettingsToggleRow(
        title = stringResource(R.string.settings_ambient_title),
        subtitle = stringResource(R.string.settings_ambient_note),
        checked = ambientNp,
        focusKey = "ambient",
        onToggle = {
            ambientNp = !ambientNp
            Prefs.ambientNowPlaying = ambientNp
        }
    )
    Spacer(Modifier.height(8.dp))
    VolumeNormalizationSetting()
    Spacer(Modifier.height(8.dp))
    player?.let { p -> SleepTimerRow(p) }
    Spacer(Modifier.height(32.dp))
}

@Composable
internal fun SettingsLyricsSection() {
    androidx.tv.material3.Text(stringResource(R.string.settings_lyrics), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    Spacer(Modifier.height(10.dp))
    var webLyrics by remember { mutableStateOf(Prefs.lyricsWebFallback) }
    SettingsToggleRow(
        title = stringResource(R.string.settings_web_lyrics_title),
        subtitle = stringResource(R.string.settings_web_lyrics_note, appName()),
        checked = webLyrics,
        focusKey = "web_lyrics",
        onToggle = {
            webLyrics = !webLyrics
            Prefs.lyricsWebFallback = webLyrics
            android.util.Log.i("AURA_LYRICS", "web fallback=$webLyrics")
        }
    )
    Spacer(Modifier.height(8.dp))
    LyricsTimingRow()
    Spacer(Modifier.height(32.dp))
}

@Composable
internal fun SettingsProfilesSection(
    session: SourceSessionSnapshot,
    profiles: List<Session>,
    onSwitchProfile: (Session) -> Unit,
    onAddAccount: () -> Unit
) {
    androidx.tv.material3.Text(stringResource(R.string.settings_profiles), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    Spacer(Modifier.height(8.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        profiles.forEach { profile ->
            val active = profile.userId == session.userId
            androidx.tv.material3.Button(
                modifier = Modifier.settingsTarget("profile:${profile.userId}"),
                onClick = { if (!active) onSwitchProfile(profile) }
            ) {
                androidx.tv.material3.Text(
                    if (active) "\u2713 ${profile.userName}" else profile.userName
                )
            }
        }
        androidx.tv.material3.Button(
            onClick = onAddAccount,
            modifier = Modifier.settingsTarget("add")
        ) {
            androidx.tv.material3.Text(stringResource(R.string.settings_add_account))
        }
    }
    Spacer(Modifier.height(32.dp))
}

@Composable
internal fun SettingsSessionSection(onSignOut: () -> Unit) {
    androidx.tv.material3.Text(stringResource(R.string.settings_session), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    Spacer(Modifier.height(12.dp))
    // AppRoot owns the teardown + auth clearing for every exit path.
    androidx.tv.material3.Button(
        onClick = onSignOut,
        modifier = Modifier.settingsTarget("signout")
    ) {
        androidx.tv.material3.Text(stringResource(R.string.settings_sign_out))
    }
    Spacer(Modifier.height(120.dp))
}

@Composable
internal fun SettingsConfirmDialogs(
    confirm: String?,
    session: SourceSessionSnapshot,
    confirmationOrigin: FocusId?,
    onDismiss: () -> Unit,
    onSignInAgain: () -> Unit,
    onChangeServer: () -> Unit,
    onSignOut: () -> Unit
) {
    when (confirm) {
        "again" -> ConfirmDialog(
            title = stringResource(R.string.settings_sign_in_again_title),
            message = stringResource(R.string.settings_sign_in_again_message, session.serverUrl),
            confirmLabel = stringResource(R.string.settings_sign_in_again),
            onConfirm = { onDismiss(); onSignInAgain() },
            onDismiss = onDismiss,
            origin = confirmationOrigin
        )

        "add" -> ConfirmDialog(
            title = stringResource(R.string.settings_add_account_title),
            message = stringResource(R.string.settings_add_account_message, session.serverUrl),
            confirmLabel = stringResource(R.string.settings_add_account),
            onConfirm = { onDismiss(); onSignInAgain() },
            onDismiss = onDismiss,
            origin = confirmationOrigin
        )

        "server" -> ConfirmDialog(
            title = stringResource(R.string.settings_change_server_title),
            message = stringResource(R.string.settings_change_server_message),
            confirmLabel = stringResource(R.string.settings_change_server),
            onConfirm = { onDismiss(); onChangeServer() },
            onDismiss = onDismiss,
            origin = confirmationOrigin
        )

        "signout" -> ConfirmDialog(
            title = stringResource(R.string.settings_sign_out_title),
            message = stringResource(R.string.settings_sign_out_message, session.serverUrl),
            confirmLabel = stringResource(R.string.settings_sign_out),
            onConfirm = { onDismiss(); onSignOut() },
            onDismiss = onDismiss,
            origin = confirmationOrigin
        )
    }
}
