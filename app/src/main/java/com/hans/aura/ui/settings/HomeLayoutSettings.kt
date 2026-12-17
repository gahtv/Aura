package com.hans.aura.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import com.hans.aura.R
import com.hans.aura.data.HomeLayouts
import com.hans.aura.data.HomeLayout
import com.hans.aura.data.HomeSection
import com.hans.aura.ui.common.ContextAction
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.ContextMenuSpec
import com.hans.aura.ui.common.FocusKeeper
import com.hans.aura.ui.common.contextMenuKeys
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

@StringRes
private fun title(section: HomeSection): Int = when (section) {
    HomeSection.HERO -> R.string.home_row_hero
    HomeSection.PINNED -> R.string.home_row_pinned
    HomeSection.QUICK_ACCESS -> R.string.home_row_quick_access
    HomeSection.RECENTLY_PLAYED -> R.string.home_row_recently_played
    HomeSection.RECENT_ARTISTS -> R.string.home_row_recent_artists
    HomeSection.RECENT_ALBUMS -> R.string.home_row_recent_albums
    HomeSection.ATMOS -> R.string.home_row_atmos
    HomeSection.ARTISTS -> R.string.home_row_artists
    HomeSection.PLAYLISTS -> R.string.home_row_playlists
}

/**
 * Settings > Home screen: OK shows or hides a row, holding OK opens the same
 * Move up / down / to top menu the queue uses. Focus stays on the moved row.
 */
@Composable
internal fun HomeLayoutSettings(layout: HomeLayout) {
    val resources = LocalResources.current
    val focusKeeper = remember { FocusKeeper() }
    val bringers = remember { HomeSection.entries.associateWith { BringIntoViewRequester() } }
    var moved by remember { mutableStateOf<HomeSection?>(null) }

    // Focus travels with a moved row, but the page only scrolls on focus changes.
    LaunchedEffect(layout) {
        val section = moved ?: return@LaunchedEffect
        moved = null
        withFrameNanos { }
        bringers.getValue(section).bringIntoView()
    }

    fun openMoveMenu(section: HomeSection) {
        val index = layout.order.indexOf(section)
        fun move(label: Int, icon: Int, to: Int) = if (!layout.canMove(section, to)) null else {
            ContextAction(resources.getString(label), icon) {
                moved = section
                HomeLayouts.update(layout.moved(section, to))
            }
        }
        ContextMenuHost.open(
            ContextMenuSpec(
                title = resources.getString(title(section)),
                actions = listOfNotNull(
                    move(R.string.home_move_up, R.drawable.ic_arrow_upward, index - 1),
                    // Index 0 is the hero, which is pinned above the rows.
                    move(R.string.home_move_to_top, R.drawable.ic_vertical_align_top, 1),
                    move(R.string.home_move_down, R.drawable.ic_arrow_downward, index + 1)
                )
            )
        )
    }

    Column {
        androidx.tv.material3.Text(
            stringResource(R.string.home_settings_title),
            style = MaterialTheme.typography.headlineSmall, color = TextPrimary
        )
        androidx.tv.material3.Text(
            stringResource(R.string.home_settings_help),
            fontSize = AuraTypography.label, color = TextSecondary
        )
        Spacer(Modifier.height(AuraSpacing.sm))
        layout.order.forEach { section ->
            key(section) {
                val shown = layout.shows(section)
                val requester = focusKeeper.requesterFor(section.key)
                SettingsToggleRow(
                    title = stringResource(title(section)),
                    subtitle = when (section) {
                        HomeSection.HERO -> stringResource(R.string.home_row_hero_help)
                        HomeSection.PINNED -> stringResource(R.string.home_row_pinned_help)
                        else -> null
                    },
                    checked = shown,
                    focusKey = "home_layout:${section.key}",
                    modifier = Modifier
                        .bringIntoViewRequester(bringers.getValue(section))
                        .focusRequester(requester)
                        .contextMenuKeys(
                            if (section == HomeSection.HERO) null else ({ openMoveMenu(section) }),
                            requester
                        ),
                    titleColor = if (shown) TextPrimary else TextSecondary,
                    onToggle = { HomeLayouts.update(layout.toggled(section)) }
                )
            }
        }
        Spacer(Modifier.height(AuraSpacing.sm))
        androidx.tv.material3.Button(
            onClick = { HomeLayouts.reset() },
            modifier = Modifier.settingsTarget("reset_home")
        ) {
            androidx.tv.material3.Text(stringResource(R.string.home_settings_reset))
        }
        Spacer(Modifier.height(AuraSpacing.xl))
    }
}
