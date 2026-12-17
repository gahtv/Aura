package com.hans.aura.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.Prefs
import com.hans.aura.data.ScreensaverContent
import com.hans.aura.data.VisualizerStyle
import com.hans.aura.model.VolumeNormalization
import com.hans.aura.ui.common.ConfirmDialog
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.common.toUiText
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.library.SortPill
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.FocusOutline
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.runCatchingCancellable
import com.hans.aura.ui.common.textLocale

/**
 * Settings: server/session info and the three ways out of a session (sign in
 * again on this server, change server, sign out), manual library refresh, and
 * which Jellyfin libraries Aura shows.
 *
 * LazyColumn, not a Column: the library list makes the page taller than the
 * screen and a plain scrollable Column does not follow D-pad focus. The confirm
 * overlays are drawn at the SCREEN ROOT (see the Box below) — a dialog nested in
 * the scrolling column is measured against that subtree and renders as an
 * invisible sliver.
 */
@Composable
fun SettingsScreen(
    app: AuraApp,
    onRefreshLibrary: () -> Unit,
    onSignInAgain: () -> Unit,
    onChangeServer: () -> Unit,
    onSignOut: () -> Unit,
    onLibrariesChanged: () -> Unit = {},
    onSwitchProfile: (com.hans.aura.data.Session) -> Unit = {},
    // Optional so the existing call site keeps compiling; AppRoot wires it.
    // Without a player the Playback section still shows the autoplay toggle
    // (a plain preference) and hides the sleep-timer row.
    player: com.hans.aura.ui.player.PlayerConnection? = null
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    // Stamps live in LibraryCache (plain fields), so bump a local counter after
    // a manual refresh or the labels would keep showing the pre-refresh values.
    var refreshTick by remember { mutableStateOf(0) }

    // Session-ending actions are confirmed: a failed login on a TV has no
    // recovery path without adb, so a single mistaken OK must not be enough.
    var confirm by remember { mutableStateOf<String?>(null) }
    val runtime = LocalFocusRuntime.current
    val focusScope = LocalFocusScope.current
    val active = LocalDestinationActive.current
    val windowActive = runtime?.isWindowActive == true
    LaunchedEffect(runtime, focusScope, active, windowActive) {
        if (runtime != null && focusScope != null && active && windowActive) {
            androidx.compose.runtime.withFrameNanos { }
            runtime.enterDestinationIfUnfocused(settingsId(focusScope, "again"))
        }
    }
    fun dismissConfirm() {
        confirm = null
    }

    // ---- Libraries shown in Aura -------------------------------------------
    var libraries by remember { mutableStateOf<List<LibraryRef>?>(null) }
    var libsLoading by remember { mutableStateOf(true) }
    var libsError by remember { mutableStateOf<UiText?>(null) }
    var hidden by remember { mutableStateOf(Prefs.hiddenLibraries) }
    var libsTick by remember { mutableStateOf(0) }

    LaunchedEffect(libsTick) {
        libsLoading = true
        libsError = null
        runCatchingCancellable {
            app.container.media.refreshLibraryList()
        }.onSuccess {
            libraries = it
            hidden = Prefs.hiddenLibraries
        }.onFailure { e ->
            libraries = Prefs.knownLibraries.ifEmpty { null }
            libsError = e.toUiText(R.string.settings_libraries_error_unknown)
        }
        libsLoading = false
    }

    fun toggleLibrary(lib: LibraryRef) {
        val next = Prefs.hiddenLibraries.toMutableSet()
        if (!next.add(lib.id)) next.remove(lib.id)
        Prefs.hiddenLibraries = next
        hidden = next
        // Nothing visible-library related may survive a selection change: the
        // 24h TTL cache, the paged lists and the Atmos scan all hold items that
        // belong to libraries the user may have just switched off.
        app.container.media.clearCaches()
        android.util.Log.i(
            "AURA_LIBS",
            "toggled \"${lib.name}\" (${lib.id}) -> ${if (lib.id in next) "hidden" else "shown"}"
        )
        LibraryFilter.logState()
        onLibrariesChanged()
    }

    val layout by HomeLayouts.current.collectAsState()
    val profiles = remember(session.serverUrl, session.userId) {
        app.jellyfin.auth.profilesForServer(session.serverUrl)
    }
    val libraryRows = when {
        libsLoading && libraries == null -> listOf(emptyList<List<String>>())
        libsError != null && libraries == null -> listOf(listOf(listOf("retry_libraries")))
        libraries.isNullOrEmpty() -> listOf(emptyList<List<String>>())
        else -> libraries.orEmpty().map { listOf(listOf("library:${it.id}")) } + listOf(emptyList())
    }
    val rows = buildList {
        add(listOf(listOf("again", "server"), listOf("refresh")) +
            if (app.container.source.id == "jellyfin") listOf(listOf("library_index")) else emptyList())
        addAll(libraryRows)
        add(layout.order.map { listOf("home_layout:${it.key}") } + listOf(listOf("reset_home")))
        add(listOf(NavSpec.startScreens.map { "start:${NavSpec.key(it)}" }))
        add(buildList {
            add(listOf("atmos"))
            add(listOf("autoplay"))
            add(listOf("ambient"))
            add(VolumeNormalization.entries.map { "normalization:${it.name}" })
            if (player != null) add(listOf("sleep"))
        })
        add(listOf(VisualizerStyle.entries.map { "visualizer:${it.name}" }))
        add(listOf(ScreensaverContent.entries.map { "screensaver:${it.name}" }, listOf("screensaver_in_app")))
        add(listOf(listOf("web_lyrics"), listOf("lyrics_timing")))
        add(listOf(profiles.map { "profile:${it.userId}" } + "add"))
        add(listOf(listOf("signout")))
    }
    val listState = rememberLazyListState()
    if (runtime != null && focusScope != null) {
        FocusMaterializer(runtime, focusScope, SettingsRegion) { target ->
            val item = rows.indexOfFirst { group -> group.any { target.value in it } }
            if (item >= 0) listState.scrollToItem(item)
        }
    }
    CompositionLocalProvider(LocalSettingsRows provides rows) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 56.dp, vertical = 8.dp),
            state = listState
        ) {
            item {
                androidx.tv.material3.Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(24.dp))

                androidx.tv.material3.Text(stringResource(R.string.settings_server), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.tv.material3.Text(session.serverUrl, fontSize = 14.sp, color = TextSecondary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
                androidx.tv.material3.Text(
                    stringResource(R.string.settings_signed_in_as, session.userName),
                    fontSize = 14.sp, color = TextSecondary
                )
                androidx.tv.material3.Text(
                    "${appName()} ${com.hans.aura.BuildConfig.VERSION_NAME}",
                    fontSize = 13.sp, color = TextSecondary
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
                Row {
                    // Same server, new token: keeps the URL on the login screen.
                    androidx.tv.material3.Button(
                        onClick = { confirm = "again" },
                        modifier = Modifier.settingsTarget("again")
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.settings_sign_in_again))
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.width(16.dp))
                    // Different server: forgets the address too.
                    androidx.tv.material3.Button(
                        onClick = { confirm = "server" },
                        modifier = Modifier.settingsTarget("server")
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.settings_change_server))
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
                androidx.tv.material3.Text(
                    stringResource(R.string.settings_server_note),
                    fontSize = 13.sp, color = TextSecondary
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))

                androidx.tv.material3.Text(stringResource(R.string.settings_library), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.tv.material3.Text(
                    stringResource(R.string.settings_library_note),
                    fontSize = 13.sp, color = TextSecondary
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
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
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                Row {
                    androidx.tv.material3.Button(
                        modifier = Modifier.settingsTarget("refresh"),
                        onClick = {
                            onRefreshLibrary()
                            refreshTick++
                        }
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.settings_refresh_now))
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.width(16.dp))
                }
                LibraryIndexSetting(app)
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))

                androidx.tv.material3.Text(stringResource(R.string.settings_libraries), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.tv.material3.Text(
                    stringResource(R.string.settings_libraries_note),
                    fontSize = 13.sp, color = TextSecondary
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
            }

            when {
                libsLoading && libraries == null -> item {
                    androidx.tv.material3.Text(
                        stringResource(R.string.settings_libraries_loading), fontSize = 14.sp, color = TextSecondary
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
                }
                libsError != null && libraries == null -> item {
                    androidx.tv.material3.Text(
                        stringResource(R.string.settings_libraries_failed, libsError?.resolve().orEmpty()),
                        fontSize = 14.sp, color = TextPrimary
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                    androidx.tv.material3.Button(
                        onClick = { libsTick++ },
                        modifier = Modifier.settingsTarget("retry_libraries")
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.action_retry))
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
                }
                libraries.isNullOrEmpty() -> item {
                    androidx.tv.material3.Text(
                        stringResource(R.string.settings_libraries_empty), fontSize = 14.sp, color = TextSecondary
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
                }
                else -> {
                    val libs = libraries.orEmpty()
                    items(libs.size, key = { libs[it].id }) { i ->
                        val lib = libs[i]
                        val shown = lib.id !in hidden
                        SettingsToggleRow(
                            title = lib.name,
                            subtitle = lib.collectionType,
                            checked = shown,
                            focusKey = "library:${lib.id}",
                            titleColor = if (shown) TextPrimary else TextSecondary,
                            subtitleStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                            onToggle = { toggleLibrary(lib) }
                        )
                    }
                    item {
                        val shownCount = libs.size - hidden.count { id -> libs.any { it.id == id } }
                        libsError?.let { error ->
                            androidx.tv.material3.Text(
                                stringResource(R.string.settings_libraries_stale, error.resolve()),
                                fontSize = 12.sp, color = TextSecondary
                            )
                        }
                        androidx.tv.material3.Text(
                            pluralStringResource(
                                R.plurals.settings_libraries_shown,
                                shownCount,
                                shownCount,
                                libs.size
                            ),
                            fontSize = 12.sp, color = TextSecondary
                        )
                        androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
                    }
                }
            }

            item { HomeLayoutSettings(layout) }

            item {
                StartScreenSection()
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
            }

            item {
                androidx.tv.material3.Text(stringResource(R.string.settings_playback), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
                var atmosOnly by remember { mutableStateOf(Prefs.atmosOnly) }
                SettingsToggleRow(
                    title = stringResource(R.string.settings_atmos_only_title),
                    subtitle = stringResource(R.string.settings_atmos_only_note),
                    checked = atmosOnly,
                    focusKey = "atmos",
                    onToggle = {
                        atmosOnly = !atmosOnly
                        com.hans.aura.data.AtmosFilter.setEnabled(atmosOnly)
                    }
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                var autoplay by remember { mutableStateOf(Prefs.autoplayMusic) }
                SettingsToggleRow(
                    title = stringResource(R.string.settings_autoplay_title),
                    subtitle = stringResource(R.string.settings_autoplay_note),
                    checked = autoplay,
                    focusKey = "autoplay",
                    onToggle = {
                        autoplay = !autoplay
                        Prefs.autoplayMusic = autoplay
                        android.util.Log.i("AURA_AUTOPLAY", "pref=${autoplay}")
                    }
                )
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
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
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                VolumeNormalizationSetting()
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                player?.let { p -> SleepTimerRow(p) }
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
            }

            item { VisualizerSettings() }

            item { ScreensaverSettings() }

            item {
                androidx.tv.material3.Text(stringResource(R.string.settings_lyrics), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(10.dp))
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
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                LyricsTimingRow()
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
            }

            item {
                androidx.tv.material3.Text(stringResource(R.string.settings_profiles), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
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
                        onClick = { confirm = "add" },
                        modifier = Modifier.settingsTarget("add")
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.settings_add_account))
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.height(32.dp))
            }

            item {
                androidx.tv.material3.Text(stringResource(R.string.settings_session), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                // AppRoot owns the teardown + auth clearing for every exit path.
                androidx.tv.material3.Button(
                    onClick = { confirm = "signout" },
                    modifier = Modifier.settingsTarget("signout")
                ) {
                    androidx.tv.material3.Text(stringResource(R.string.settings_sign_out))
                }

                androidx.compose.foundation.layout.Spacer(Modifier.height(120.dp))
            }
        }

        val confirmationOrigin = focusScope?.let { scope -> confirm?.let { settingsId(scope, it) } }
        when (confirm) {
            "again" -> ConfirmDialog(
                title = stringResource(R.string.settings_sign_in_again_title),
                message = stringResource(R.string.settings_sign_in_again_message, session.serverUrl),
                confirmLabel = stringResource(R.string.settings_sign_in_again),
                onConfirm = {
                    confirm = null
                    onSignInAgain()
                },
                onDismiss = ::dismissConfirm,
                origin = confirmationOrigin
            )

            "add" -> ConfirmDialog(
                title = stringResource(R.string.settings_add_account_title),
                message = stringResource(R.string.settings_add_account_message, session.serverUrl),
                confirmLabel = stringResource(R.string.settings_add_account),
                onConfirm = {
                    confirm = null
                    onSignInAgain()
                },
                onDismiss = ::dismissConfirm,
                origin = confirmationOrigin
            )

            "server" -> ConfirmDialog(
                title = stringResource(R.string.settings_change_server_title),
                message = stringResource(R.string.settings_change_server_message),
                confirmLabel = stringResource(R.string.settings_change_server),
                onConfirm = {
                    confirm = null
                    onChangeServer()
                },
                onDismiss = ::dismissConfirm,
                origin = confirmationOrigin
            )

            "signout" -> ConfirmDialog(
                title = stringResource(R.string.settings_sign_out_title),
                message = stringResource(R.string.settings_sign_out_message, session.serverUrl),
                confirmLabel = stringResource(R.string.settings_sign_out),
                onConfirm = {
                    confirm = null
                    onSignOut()
                },
                onDismiss = ::dismissConfirm,
                origin = confirmationOrigin
            )
        }
    }
    }
}

/** Which screen a fresh launch opens on; the active choice is the filled pill. */
@Composable
internal fun StartScreenSection() {
    var selected by remember { mutableStateOf(NavSpec.startScreen(Prefs.startScreen)) }
    androidx.tv.material3.Text(stringResource(R.string.settings_start_screen), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
    androidx.tv.material3.Text(
        stringResource(R.string.settings_start_screen_help),
        style = MaterialTheme.typography.bodySmall, color = TextSecondary
    )
    androidx.compose.foundation.layout.Spacer(Modifier.height(AuraSpacing.sm))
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
        // weight(1f): without it a long two-line subtitle measures at the full
        // row width and pushes the Switch past the card's right border.
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            androidx.tv.material3.Text(title, fontSize = 16.sp, color = titleColor)
            // bodySmall (12sp / 16sp line height): with only fontSize set, the
            // wrapped lines inherited the default 24sp line height — a 24dp
            // pitch that read as a blank band between the description lines.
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
private fun SleepTimerRow(player: com.hans.aura.ui.player.PlayerConnection) {
    val remaining by player.sleepRemaining.collectAsState()
    var step by remember { mutableStateOf(0) }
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
private fun LyricsTimingRow() {
    var offsetMs by remember { mutableStateOf(Prefs.lyricsGlobalOffsetMs) }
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
 * secondary build's app name. Flavours share this screen, and a privacy note that names the
 * wrong app is exactly the confusion the flavour banners exist to prevent.
 */
@Composable
private fun appName(): String =
    stringResource(R.string.app_name)
