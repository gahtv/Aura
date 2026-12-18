package com.hans.aura.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.LocalTextStyle
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.LibraryRef
import com.hans.aura.data.Prefs
import com.hans.aura.data.ScreensaverContent
import com.hans.aura.data.VisualizerStyle
import com.hans.aura.model.VolumeNormalization
import com.hans.aura.ui.common.FocusMaterializer
import com.hans.aura.ui.common.LocalDestinationActive
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.LocalFocusScope
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.common.toUiText
import com.hans.aura.ui.nav.NavSpec
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.runCatchingCancellable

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
    player: com.hans.aura.ui.player.PlayerConnection? = null
) {
    val session = com.hans.aura.data.SourceQueries.session() ?: return
    var refreshTick by remember { mutableIntStateOf(0) }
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

    // Home Assistant volume dialogs render at the SCREEN ROOT (see the Box
    // below — a dialog nested in the LazyColumn is measured against that
    // subtree and renders as an invisible sliver).
    val haState by app.container.haVolumeController.state.collectAsState()
    var haDialog by remember { mutableStateOf<HaDialogTarget?>(null) }
    var haConfigTick by remember { mutableIntStateOf(0) }
    var haAdvancedOpen by remember { mutableStateOf(false) }
    val closeHaDialog: () -> Unit = {
        haDialog = null
        haConfigTick++
    }
    var libraries by remember { mutableStateOf<List<LibraryRef>?>(null) }
    var libsLoading by remember { mutableStateOf(true) }
    var libsError by remember { mutableStateOf<UiText?>(null) }
    var hidden by remember { mutableStateOf(Prefs.hiddenLibraries) }
    var libsTick by remember { mutableIntStateOf(0) }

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
        add(
            listOf(listOf("again", "server"), listOf("refresh")) +
                if (app.container.source.id == "jellyfin") listOf(listOf("library_index")) else emptyList()
        )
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
        add(buildList {
            add(listOf("ha_enabled"))
            add(listOf("ha_server"))
            add(listOf("ha_device"))
            add(listOf("ha_step"))
            add(listOf("ha_bridge_jellyfin"))
            if (haState.enabled && haState.configured) {
                add(listOf("ha_test_down", "ha_test_mute", "ha_test_up"))
            }
            add(listOf("ha_advanced"))
            if (haAdvancedOpen) {
                add(listOf("ha_capture_keys"))
                add(listOf("ha_show_np_volume"))
            }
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
                    SettingsServerAndLibraryHeader(
                        app = app,
                        session = session,
                        refreshTick = refreshTick,
                        onConfirm = { confirm = it },
                        onRefreshLibrary = {
                            onRefreshLibrary()
                            refreshTick++
                        }
                    )
                }

                when {
                    libsLoading && libraries == null -> item {
                        androidx.tv.material3.Text(
                            stringResource(R.string.settings_libraries_loading), fontSize = 14.sp, color = TextSecondary
                        )
                        Spacer(Modifier.height(16.dp))
                    }
                    libsError != null && libraries == null -> item {
                        androidx.tv.material3.Text(
                            stringResource(R.string.settings_libraries_failed, libsError?.resolve().orEmpty()),
                            fontSize = 14.sp, color = TextPrimary
                        )
                        Spacer(Modifier.height(8.dp))
                        androidx.tv.material3.Button(
                            onClick = { libsTick++ },
                            modifier = Modifier.settingsTarget("retry_libraries")
                        ) {
                            androidx.tv.material3.Text(stringResource(R.string.action_retry))
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    libraries.isNullOrEmpty() -> item {
                        androidx.tv.material3.Text(
                            stringResource(R.string.settings_libraries_empty), fontSize = 14.sp, color = TextSecondary
                        )
                        Spacer(Modifier.height(16.dp))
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
                            Spacer(Modifier.height(32.dp))
                        }
                    }
                }

                item { HomeLayoutSettings(layout) }

                item {
                    StartScreenSection()
                    Spacer(Modifier.height(32.dp))
                }

                item { SettingsPlaybackSection(player) }
                item {
                    HomeAssistantVolumeSection(
                        haVolume = app.container.haVolumeController,
                        configTick = haConfigTick,
                        advancedOpen = haAdvancedOpen,
                        onToggleAdvanced = { haAdvancedOpen = !haAdvancedOpen },
                        onOpenDialog = { target -> haDialog = target }
                    )
                    Spacer(Modifier.height(32.dp))
                }
                item { VisualizerSettings() }
                item { ScreensaverSettings() }
                item { SettingsLyricsSection() }
                item {
                    SettingsProfilesSection(
                        session = session,
                        profiles = profiles,
                        onSwitchProfile = onSwitchProfile,
                        onAddAccount = { confirm = "add" }
                    )
                }
                item { SettingsSessionSection(onSignOut = { confirm = "signout" }) }
            }

            val confirmationOrigin = focusScope?.let { scope -> confirm?.let { settingsId(scope, it) } }
            SettingsConfirmDialogs(
                confirm = confirm,
                session = session,
                confirmationOrigin = confirmationOrigin,
                onDismiss = { confirm = null },
                onSignInAgain = onSignInAgain,
                onChangeServer = onChangeServer,
                onSignOut = onSignOut
            )

            // Screen-root Home Assistant volume dialogs, above the whole list.
            val haDialogOrigin = focusScope?.let { scope ->
                haDialog?.let { target ->
                    settingsId(
                        scope,
                        when (target) {
                            HaDialogTarget.Credentials -> "ha_server"
                            HaDialogTarget.Devices -> "ha_device"
                        }
                    )
                }
            }
            when (haDialog) {
                HaDialogTarget.Credentials ->
                    HaCredentialsDialog(
                        haVolume = app.container.haVolumeController,
                        origin = haDialogOrigin,
                        onDismiss = closeHaDialog
                    )
                HaDialogTarget.Devices ->
                    HaEntityPickerDialog(
                        haVolume = app.container.haVolumeController,
                        origin = haDialogOrigin,
                        onDismiss = closeHaDialog
                    )
                null -> Unit
            }
        }
    }
}
