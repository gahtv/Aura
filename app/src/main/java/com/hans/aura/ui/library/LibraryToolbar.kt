package com.hans.aura.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.ui.common.filterPillShape
import com.hans.aura.ui.nav.Screen
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraMotion
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.TextPrimary

/** Focus key of the "New smart playlist" pill in the toolbar row. */
internal const val NewSmart = "smart:new"

/** Category tabs: the untranslated name keys focus and selection, the resource is the label. */
internal val LibraryCategories = listOf(
    Triple("Albums", R.string.kinds_albums, Screen.Albums),
    Triple("Artists", R.string.kinds_artists, Screen.Artists),
    Triple("Tracks", R.string.kinds_tracks, Screen.Tracks),
    Triple("Playlists", R.string.kinds_playlists, Screen.Playlists)
)
internal const val AzToggle = "az"
internal fun tabKey(label: String) = "tab:$label"
internal fun sortKey(mode: SortMode) = "sort:${mode.name}"
internal fun letterKey(letter: String) = "letter:$letter"

internal data class ViewportFocus(
    val viewport: Pair<Int, String>,
    val anchor: String,
    val epoch: Long?,
    val fromLetters: Boolean
) {
    fun isFinished(current: Pair<Int, String>, inputEpoch: Long?, loading: Boolean, first: String?) =
        viewport != current || epoch != inputEpoch || (!loading && first == null)
}

@Composable
internal fun LibraryHeader(
    likedOnly: Boolean,
    kind: String,
    categories: List<Triple<String, Int, Screen>>,
    focus: BrowseFocus,
    onSwitchCategory: (Screen) -> Unit
) {
    if (likedOnly) {
        androidx.tv.material3.Text(
            stringResource(R.string.library_liked_title),
            modifier = Modifier.padding(start = 32.dp, top = 24.dp, bottom = 8.dp),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary
        )
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            categories.forEach { (category, label, screen) ->
                SortPill(
                    label = stringResource(label),
                    selected = kind == category,
                    modifier = focus.target(tabKey(category)),
                    onClick = { onSwitchCategory(screen) }
                )
            }
        }
    }
}

@Composable
internal fun LibrarySortBar(
    state: LibraryUiState,
    showAtmos: Boolean,
    sorts: List<SortMode>,
    smartCapable: Boolean,
    azOpen: Boolean,
    focus: BrowseFocus,
    onToggleAtmos: () -> Unit,
    onSortClick: (SortMode) -> Unit,
    onEditSmartPlaylist: (String) -> Unit,
    onToggleAz: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, top = 4.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showAtmos) {
            com.hans.aura.ui.common.AtmosFilterPill(
                selected = state.atmosView,
                modifier = focus.target("atmos"),
                onClick = onToggleAtmos
            )
            Spacer(Modifier.width(12.dp))
        }
        sorts.forEach { mode ->
            val active = mode == state.sort
            SortPill(
                label = stringResource(mode.label),
                trailingIcon = if (active && mode != SortMode.RANDOM) {
                    if (state.desc) R.drawable.ic_arrow_drop_down
                    else R.drawable.ic_arrow_drop_up
                } else null,
                selected = active,
                modifier = focus.target(sortKey(mode)),
                onClick = { onSortClick(mode) }
            )
        }
        if (smartCapable) {
            SortPill(
                label = stringResource(R.string.smart_new),
                selected = false,
                modifier = focus.target(NewSmart),
                leadingIcon = R.drawable.ic_playlist_add,
                onClick = { onEditSmartPlaylist("") }
            )
        }
        if (state.azCapable) {
            SortPill(
                label = state.letter?.let { "A\u2013Z \u00B7 $it" } ?: "A\u2013Z",
                selected = azOpen || state.letter != null,
                modifier = focus.target(AzToggle),
                onClick = onToggleAz
            )
        }
    }
}

@Composable
internal fun LibraryLetterRail(
    selectedLetter: String?,
    focus: BrowseFocus,
    onClearLetter: () -> Unit,
    onSelectLetter: (String) -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, bottom = 6.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LetterChip(
            label = stringResource(R.string.library_all_letters),
            selected = selectedLetter == null,
            modifier = focus.target(letterKey("All")),
            onClick = onClearLetter
        )
        AZ_LETTERS.forEach { candidate ->
            LetterChip(
                label = candidate,
                selected = candidate == selectedLetter,
                modifier = focus.target(letterKey(candidate)),
                onClick = { onSelectLetter(candidate) }
            )
        }
    }
    LaunchedEffect(Unit) { focus.enter(letterKey("All")) }
}

/** Sort pill: active = filled amber, focused = thick outline. Clicking the
 *  active pill (see call site) flips its direction. */
@Composable
internal fun SortPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: Int? = null,
    trailingIcon: Int? = null
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val shape = filterPillShape(selected, focused)
    val fill by animateColorAsState(
        if (focused) AuraColors.FocusedFillSubtle else Color.Transparent,
        animationSpec = AuraMotion.scheme.fastEffectsSpec(),
        label = "sortPillFill"
    )
    Box(
        modifier
            .semantics { this.selected = selected }
            .clip(shape)
            .background(if (selected) colors.primary else fill)
            .border(
                width = AuraSizes.focusBorderLoud,
                color = if (focused) AuraColors.CursorRing else Color.Transparent,
                shape = shape
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        val content = if (selected) colors.onPrimary else colors.onSurface
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leadingIcon != null) {
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(leadingIcon),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            androidx.tv.material3.Text(label, fontSize = 13.sp, color = content)
            if (trailingIcon != null) {
                Spacer(Modifier.width(2.dp))
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(trailingIcon),
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

/**
 * One letter chip on the A-Z rail. Selected = filled amber (the jump in
 * effect), focused = bright 3dp ring, so the D-pad cursor is never ambiguous.
 * onFocusChanged comes BEFORE clickable or the flag never flips.
 */
@Composable
private fun LetterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.control
    Box(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .clip(shape)
            .background(
                when {
                    selected && focused -> Color(0x99E8A44C)
                    selected -> Color(0xFFE8A44C)
                    focused -> Color(0xFF3A322A)
                    else -> Color(0xFF1F1A16)
                }
            )
            .border(
                width = if (focused) 3.dp else 0.dp,
                color = if (focused) Color(0xFFF2EDE6) else Color.Transparent,
                shape = shape
            )
            .padding(horizontal = 13.dp, vertical = 8.dp)
    ) {
        androidx.tv.material3.Text(
            label,
            fontSize = 14.sp,
            color = if (selected) Color(0xFF191410) else TextPrimary
        )
    }
}
