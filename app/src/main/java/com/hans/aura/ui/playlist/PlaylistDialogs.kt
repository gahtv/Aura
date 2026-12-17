@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
package com.hans.aura.ui.playlist

import android.content.res.Resources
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hans.aura.AuraApp
import com.hans.aura.R
import com.hans.aura.model.Playlist
import com.hans.aura.model.Track
import com.hans.aura.ui.common.UiText
import com.hans.aura.ui.common.resolve
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.OverlayFocusScope
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.overlayInputTrap
import com.hans.aura.ui.common.rememberOverlayFocus
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.hans.aura.data.SourceQueries

internal sealed interface PlaylistPickerLoadState {
    data object Loading : PlaylistPickerLoadState
    data class Loaded(val playlists: List<Playlist>) : PlaylistPickerLoadState
    /** [message] is the failure's own text, null when it had none. */
    data class Error(val message: String?) : PlaylistPickerLoadState
}

internal suspend fun loadPickerPlaylists(
    fetch: suspend () -> List<Playlist> = { SourceQueries.playlists(limit = 100).items }
): PlaylistPickerLoadState = try {
    PlaylistPickerLoadState.Loaded(fetch())
} catch (c: CancellationException) {
    throw c
} catch (e: Exception) {
    android.util.Log.w("AURA_MENU", "load playlists failed: ${e.message}")
    PlaylistPickerLoadState.Error(e.message)
}

/**
 * Pick an existing playlist (or type a name for a new one) to add tracks to.
 * Used for "Add current track to playlist" and "Save queue as playlist".
 */
@Composable
fun PlaylistPickerDialog(
    app: AuraApp,
    tracksToAdd: List<Track>,
    onDismiss: () -> Unit
) = OverlayFocusScope(Unit) {
    PlaylistPickerContent(app, tracksToAdd, onDismiss)
}

@Composable
internal fun PlaylistPickerContent(
    app: AuraApp,
    tracksToAdd: List<Track>,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    // Every mutation below needs a user id; without a session there is nothing
    // to add to, so the dialog simply does not render (it can only be opened
    // while signed in).
    val userId = SourceQueries.session()?.userId
    if (userId == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val focus = rememberOverlayFocus("playlist_picker")
    var loadState by remember { mutableStateOf<PlaylistPickerLoadState>(PlaylistPickerLoadState.Loading) }
    var loadTrigger by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<UiText?>(null) }

    var creating by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    fun closeEditor() {
        if (creating) return
        editing = false
        newName = ""
        status = null
        focus.move("new")
    }
    androidx.activity.compose.BackHandler { onDismiss() }
    val submitNew: () -> Unit = {
        val name = newName.trim()
        if (name.isNotBlank() && !creating && !adding) {
            focus.move("create")
            creating = true
            scope.launch {
                runCatchingCancellable {
                    app.container.media.createPlaylist(userId, name, tracksToAdd.map { it.id })
                }.onSuccess { created ->
                    android.util.Log.d(
                        "AURA_MENU",
                        "picker created playlist \"$name\" (${created.id}) with ${tracksToAdd.size} track(s)"
                    )
                    onDismiss()
                }.onFailure { e ->
                    // Surface it in the dialog: closing on failure looked like
                    // success (Retrofit bodies throw, but the dialog vanished
                    // before anyone could read the log).
                    android.util.Log.w("AURA_MENU", "create playlist failed: ${e.message}")
                    status = e.message?.let { UiText.Res(R.string.picker_create_failed, listOf(it)) }
                        ?: UiText.Res(R.string.picker_create_rejected)
                    creating = false
                }
            }
        }
    }
    focus.Entry(if (editing) "name" else "new")

    LaunchedEffect(loadTrigger) {
        loadState = PlaylistPickerLoadState.Loading
        loadState = loadPickerPlaylists()
    }

    val loaded = (loadState as? PlaylistPickerLoadState.Loaded)?.playlists
    val firstResult = when (loadState) {
        is PlaylistPickerLoadState.Error -> "retry"
        else -> loaded?.firstOrNull()?.let { "playlist:${it.id}" } ?: "close"
    }
    val editorEntry = if (creating) "create" else "name"
    val createEnabled = newName.isNotBlank() && !adding
    val editorActions = if (createEnabled) "create" else "cancel"
    val beforeResults = when {
        creating -> "create"
        editing -> "cancel"
        else -> "new"
    }
    val lastResult = when (loadState) {
        is PlaylistPickerLoadState.Error -> "retry"
        else -> loaded?.lastOrNull()?.let { "playlist:${it.id}" } ?: beforeResults
    }
    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("playlist_picker")
            .padding(AuraSpacing.xxl),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = if (loaded.isNullOrEmpty()) 400.dp else 720.dp)
                .fillMaxWidth()
                .clip(AuraShapes.dialog)
                .background(Surface)
                .overlayInputTrap()
                .padding(AuraSpacing.xl)
        ) {
            androidx.tv.material3.Text(
                if (tracksToAdd.size == 1) stringResource(R.string.menu_add_to_playlist)
                else pluralStringResource(R.plurals.picker_save_tracks, tracksToAdd.size, tracksToAdd.size),
                fontSize = 24.sp, color = TextPrimary
            )
            Spacer(Modifier.height(20.dp))

            // Create-new row (inline for "save queue as" flow too)
            androidx.tv.material3.Button(
                onClick = { if (!editing) editing = true else focus.move(editorEntry) },
                modifier = focus.target("new", down = if (editing) editorEntry else firstResult)
            ) {
                androidx.tv.material3.Text(stringResource(R.string.picker_new_playlist))
            }
            Spacer(Modifier.height(16.dp))

            if (editing) {
                androidx.compose.material3.TextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { androidx.compose.material3.Text(stringResource(R.string.picker_name_hint)) },
                    singleLine = true,
                    enabled = !creating,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    // OK on the remote submits even while the field owns focus.
                    keyboardActions = KeyboardActions(onDone = { submitNew() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(focus.target("name", enabled = !creating, up = "new", down = editorActions,
                            delegate = setOf(Dpad.Left, Dpad.Right)))
                        .onPreviewKeyEvent { e ->
                            when (e.key) {
                                Key.DirectionUp -> {
                                    if (e.type == KeyEventType.KeyDown) focus.move("new")
                                    true
                                }
                                Key.DirectionDown -> {
                                    if (e.type == KeyEventType.KeyDown) focus.move(editorActions)
                                    true
                                }
                                Key.DirectionCenter, Key.Enter -> {
                                    if (e.type == KeyEventType.KeyUp) submitNew()
                                    true
                                }
                                else -> false
                            }
                        }
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    androidx.tv.material3.Button(
                        enabled = createEnabled,
                        onClick = submitNew,
                        modifier = focus.target("create", enabled = createEnabled, up = if (creating) "new" else "name",
                            down = firstResult, right = "cancel".takeUnless { creating })
                    ) { androidx.tv.material3.Text(stringResource(if (creating) R.string.picker_creating else R.string.picker_create)) }
                    androidx.tv.material3.Button(
                        enabled = !creating,
                        onClick = ::closeEditor,
                        modifier = focus.target("cancel", enabled = !creating, up = "name",
                            down = firstResult, left = "create".takeIf { createEnabled })
                    ) {
                        androidx.tv.material3.Text(stringResource(R.string.action_cancel))
                    }
                }
                Spacer(Modifier.height(20.dp))
            }

            status?.let {
                androidx.tv.material3.Text(it.resolve(), color = TextSecondary, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
            }

            when (val current = loadState) {
                is PlaylistPickerLoadState.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(AuraSpacing.sm)) {
                        androidx.tv.material3.Text(
                            current.message?.let { stringResource(R.string.picker_load_failed_detail, it) }
                                ?: stringResource(R.string.picker_load_failed),
                            color = AuraColors.ErrorText,
                            fontSize = AuraTypography.bodySmall
                        )
                        androidx.tv.material3.Button(
                            onClick = { focus.move(beforeResults); loadTrigger++ },
                            modifier = focus.target("retry", up = beforeResults, down = "close")
                        ) {
                            androidx.tv.material3.Text(stringResource(R.string.action_retry))
                        }
                    }
                }
                PlaylistPickerLoadState.Loading ->
                    androidx.tv.material3.Text(stringResource(R.string.picker_loading), color = TextSecondary)
                is PlaylistPickerLoadState.Loaded -> if (current.playlists.isEmpty()) {
                    if (!editing) {
                        androidx.tv.material3.Text(
                            stringResource(R.string.picker_empty),
                            color = TextSecondary
                        )
                    }
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .background(Border.copy(alpha = 0.3f), AuraShapes.card)
                            .focusGroup()
                            .verticalScroll(rememberScrollState())
                    ) {
                        current.playlists.forEachIndexed { index, pl ->
                            var rowFocused by remember(pl.id) { mutableStateOf(false) }
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (rowFocused) Color(0xFF3E362D) else Color.Transparent,
                                        AuraShapes.control
                                    )
                                    .border(
                                        width = if (rowFocused) 2.dp else 0.dp,
                                        color = if (rowFocused) Color(0xFFD6CCBE)
                                        else Color.Transparent,
                                        shape = AuraShapes.control
                                    )
                                    // Must precede the focus target.
                                    .onFocusChanged { rowFocused = it.isFocused }
                                    .then(focus.target("playlist:${pl.id}",
                                        up = current.playlists.getOrNull(index - 1)?.let { "playlist:${it.id}" }
                                            ?: beforeResults,
                                        down = current.playlists.getOrNull(index + 1)?.let { "playlist:${it.id}" }
                                            ?: "close"))
                                    .clickable {
                                        if (adding || creating) return@clickable
                                        adding = true
                                        scope.launch {
                                            runCatchingCancellable {
                                                app.container.media.addToPlaylist(pl.id, tracksToAdd.map { it.id })
                                            }.onSuccess {
                                                android.util.Log.d(
                                                    "AURA_MENU",
                                                    "picker added ${tracksToAdd.size} track(s) to \"${pl.name}\" (${pl.id})"
                                                )
                                                onDismiss()
                                            }.onFailure { e ->
                                                android.util.Log.w(
                                                    "AURA_MENU",
                                                    "add to \"${pl.name}\" failed: ${e.message}"
                                                )
                                                status = UiText.Res(R.string.picker_add_failed, listOf(e.message))
                                                adding = false
                                            }
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 14.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    androidx.tv.material3.Text(
                                        pl.name,
                                        color = TextPrimary,
                                        fontSize = 17.sp,
                                        fontWeight = if (rowFocused) FontWeight.SemiBold
                                        else FontWeight.Normal
                                    )
                                    playlistCountLabel(LocalResources.current, pl.childCount)?.let { label ->
                                        Spacer(Modifier.width(12.dp))
                                        androidx.tv.material3.Text(
                                            label,
                                            color = TextSecondary, fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            androidx.tv.material3.Button(onClick = onDismiss, modifier = focus.target("close", up = lastResult)) {
                androidx.tv.material3.Text(stringResource(R.string.action_close))
            }
        }
    }
}

internal fun playlistCountLabel(resources: Resources, childCount: Int?): String? =
    childCount?.let { resources.getQuantityString(R.plurals.track_count, it, it) }
