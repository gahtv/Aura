package com.hans.aura.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import com.hans.aura.model.Album
import com.hans.aura.model.Artist as MediaArtist
import com.hans.aura.model.CollectionItem
import com.hans.aura.model.Playlist
import com.hans.aura.util.PerfTrace
import kotlinx.serialization.Serializable

/**
 * One entry in [NavState]'s Navigation 3 back stack. The monotonic [id] keeps
 * duplicate pushes (e.g. Album A -> Artist X -> Album A) distinct in
 * `NavDisplay`, `SaveableStateHolderNavEntryDecorator` and
 * `ViewModelStoreNavEntryDecorator`. Serializable so `rememberNavBackStack`
 * can restore the stack after process death.
 */
@Serializable
internal data class StackEntry(
    val id: Long,
    val screen: Screen,
    val openedFromRail: Boolean = false
) : NavKey

/**
 * The navigation surface screens get. Implemented over a back stack today
 * ([NavState]); screens only ever call these, so the stack can change shape
 * without touching screen signatures again.
 */
internal interface NavActions {
    fun onBack()
    fun onSwitchLibraryCategory(target: Screen)
    fun onOpenSearch()
    fun onOpenNowPlaying()
    fun onOpenQueue()
    fun onOpenGenre(name: String)
    fun onOpenCollection(item: CollectionItem)
    fun onOpenArtist(item: MediaArtist)
    /** A blank [id] starts a new smart playlist. */
    fun onEditSmartPlaylist(id: String)
}

/** Back stack for the whole app. */
@Stable
internal class NavState(
    /**
     * Backing stack. [rememberNavState] hands in the `rememberNavBackStack`
     * list so every push/pop is written through to saved state and restored
     * after process death; tests use a plain in-memory list.
     */
    private val backing: MutableList<NavKey> =
        NavBackStack<NavKey>(StackEntry(0L, Screen.Home))
) {
    init {
        // A restored stack from an older build (or an empty one) falls back to
        // Home instead of rendering an unknown key.
        if (backing.isEmpty() || backing.any { it !is StackEntry }) {
            backing.clear()
            backing.add(StackEntry(0L, Screen.Home))
        }
    }

    private var nextEntryId: Long =
        (backing.maxOfOrNull { (it as StackEntry).id } ?: 0L) + 1L

    val entries: List<StackEntry> get() = backing.map { it as StackEntry }

    val stack: List<Screen> get() = entries.map { it.screen }

    val topEntry: StackEntry get() = backing.last() as StackEntry

    val top: Screen get() = topEntry.screen

    var railReturnFrom by mutableStateOf<StackEntry?>(null)
        private set

    var shareRailArtwork by mutableStateOf(false)
        private set

    var lastLibraryTab: Screen = Screen.Albums
        private set

    init {
        // Resume the Library category the restored stack was on: Home ->
        // Library on a Tracks/Artists/Playlists stack must not fall back to
        // Albums. The first init block has already normalized the stack.
        lastLibraryTab = backing.asReversed()
            .map { (it as StackEntry).screen }
            .firstOrNull(NavSpec::isLibraryScreen) ?: Screen.Albums
    }

    private fun newEntry(screen: Screen, openedFromRail: Boolean = false) =
        StackEntry(nextEntryId++, screen, openedFromRail)

    private fun replaceStack(vararg screens: Screen) {
        require(screens.isNotEmpty())
        Snapshot.withMutableSnapshot {
            railReturnFrom = null
            shareRailArtwork = false
            backing.clear()
            screens.forEach { backing.add(newEntry(it)) }
        }
    }

    fun push(screen: Screen) {
        railReturnFrom = null
        shareRailArtwork = false
        backing.add(newEntry(screen))
    }

    fun pop() {
        if (backing.size > 1) {
            val popped = backing.removeAt(backing.lastIndex) as StackEntry
            shareRailArtwork = popped.openedFromRail
            railReturnFrom = popped.takeIf { it.openedFromRail }
        }
    }

    fun consumeRailReturn(entry: StackEntry) {
        if (railReturnFrom == entry) railReturnFrom = null
    }

    fun back() {
        if (backing.size > 1) pop() else if (top != Screen.Home) resetToHome()
    }

    /** Tab switch resets the stack to that tab. */
    fun selectTab(tab: Screen) {
        val target = if (tab == Screen.Albums) lastLibraryTab else tab
        if (target::class != top::class) {
            replaceStack(target)
        }
    }

    /** Switch between Library categories without changing the rail destination. */
    fun switchLibraryCategory(target: Screen) {
        if (NavSpec.isLibraryScreen(target)) {
            lastLibraryTab = target
            if (target::class != top::class) {
                replaceStack(target)
            }
        }
    }

    fun openSearch() {
        if (top != Screen.Search) {
            replaceStack(Screen.Search)
        }
    }

    fun openNowPlaying(fromRail: Boolean = false) {
        if (top != Screen.NowPlaying) {
            railReturnFrom = null
            shareRailArtwork = fromRail
            backing.add(newEntry(Screen.NowPlaying, openedFromRail = fromRail))
        }
    }

    /**
     * Replace the stack with a Home-rooted jump (remote route or debug deep
     * link).
     */
    fun jumpTo(screen: Screen) {
        if (screen == Screen.Home) replaceStack(screen) else replaceStack(Screen.Home, screen)
    }

    /** BACK on a root tab other than Home: go Home instead of exiting. */
    fun resetToHome() {
        if (backing.size == 1 && top == Screen.Home) return
        replaceStack(Screen.Home)
    }

    val actions: NavActions = object : NavActions {
        override fun onBack() = back()
        override fun onSwitchLibraryCategory(target: Screen) = switchLibraryCategory(target)
        override fun onOpenSearch() = openSearch()
        override fun onOpenNowPlaying() = openNowPlaying()
        override fun onOpenQueue() = push(Screen.Queue)
        override fun onOpenGenre(name: String) = push(Screen.Genre(name))
        override fun onOpenCollection(item: CollectionItem) {
            PerfTrace.beginScreenLoad(
                when (item) {
                    is Album -> "album"
                    is Playlist -> "playlist"
                    else -> "genre"
                }
            )
            push(Screen.Collection(item))
        }

        override fun onOpenArtist(item: MediaArtist) {
            PerfTrace.beginScreenLoad("artist")
            push(Screen.Artist(item))
        }

        override fun onEditSmartPlaylist(id: String) = push(Screen.SmartPlaylistEditor(id))
    }
}

/**
 * Session back stack, restored across process death by `rememberNavBackStack`.
 * Call this inside AppRoot's recreation-stable session key
 * (`SessionKey(serverUrl, userId)`), never a counter that resets on recreation:
 * the same profile restores its stack, while a profile switch starts fresh on
 * [start]. A restored stack wins over [start].
 */
@Composable
internal fun rememberNavState(start: Screen = Screen.Home): NavState {
    val backStack = rememberNavBackStack(StackEntry(0L, start))
    return remember(backStack) { NavState(backStack) }
}
