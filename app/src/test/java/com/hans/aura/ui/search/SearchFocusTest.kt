package com.hans.aura.ui.search

import android.content.ComponentName
import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.CatalogHit
import com.hans.aura.data.Fixtures
import com.hans.aura.data.ItemsResponse
import com.hans.aura.data.LibraryFilter
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import com.hans.aura.data.Prefs
import com.hans.aura.data.Session
import com.hans.aura.playback.PlaybackService
import com.hans.aura.ui.common.ContextMenuHost
import com.hans.aura.ui.common.CoordinatedFocusScope
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.Edge
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.ScopeId
import com.hans.aura.ui.common.ScopeKind
import com.hans.aura.ui.player.PlayerConnection
import com.hans.aura.ui.shell.NavigationRailLayout
import com.hans.aura.ui.shell.RailDestination
import com.hans.aura.ui.theme.AuraTheme
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land")
class SearchFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(inputMode = InputMode.Keyboard)
    )

    private lateinit var app: AuraApp
    private lateinit var originalSource: MusicSource
    private var originalTipDismissed: Boolean = false

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        originalSource = requireNotNull(MusicSources.current)
        originalTipDismissed = Prefs.searchRemoteTipDismissed
        shadowOf(compose.activity.packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
        Prefs.clearRecentSearches()
        ContextMenuHost.close()
    }

    @After
    fun tearDown() {
        ContextMenuHost.close()
        MusicSources.install(originalSource)
        Prefs.clearRecentSearches()
        Prefs.searchRemoteTipDismissed = originalTipDismissed
        app.jellyfin.auth.clear()
    }

    @Test
    fun pureGraphCoversSixKeysAcrossStates() {
        val scope = ScopeId(1)
        val full = SearchFocusGraph(
            scope = scope,
            showTip = true,
            recentTerms = emptyList(),
            showError = false,
            artistIds = listOf("ar1", "ar2"),
            albumIds = listOf("al1", "al2"),
            trackIds = listOf("tr1"),
            catalogIds = listOf("c1", "c2"),
            rememberedShelfItem = mapOf(SearchArtistsRegion to "ar2")
        )

        // Header Back
        assertEquals(Edge.Stay, full.resolve(full.backId, Dpad.Up))
        assertEquals(Edge.Move(full.fieldId), full.resolve(full.backId, Dpad.Down))
        assertEquals(Edge.OpenRail, full.resolve(full.backId, Dpad.Left))
        assertEquals(Edge.Stay, full.resolve(full.backId, Dpad.Right))
        assertEquals(Edge.DelegateToSystem, full.resolve(full.backId, Dpad.Ok))
        assertEquals(Edge.DelegateToSystem, full.resolve(full.backId, Dpad.Back))

        // SearchField & Voice
        assertEquals(Edge.Move(full.backId), full.resolve(full.fieldId, Dpad.Up))
        assertEquals(Edge.Move(full.artistId("ar2")), full.resolve(full.fieldId, Dpad.Down))
        assertEquals(Edge.OpenRail, full.resolve(full.fieldId, Dpad.Left))
        assertEquals(Edge.Move(full.voiceId), full.resolve(full.fieldId, Dpad.Right))
        assertEquals(Edge.Move(full.backId), full.resolve(full.voiceId, Dpad.Up))
        assertEquals(Edge.Move(full.tipDismissId), full.resolve(full.voiceId, Dpad.Down))
        assertEquals(Edge.Move(full.fieldId), full.resolve(full.voiceId, Dpad.Left))
        assertEquals(Edge.Stay, full.resolve(full.voiceId, Dpad.Right))

        // Tip Dismiss
        assertEquals(Edge.Move(full.voiceId), full.resolve(full.tipDismissId, Dpad.Up))
        assertEquals(Edge.Move(full.artistId("ar2")), full.resolve(full.tipDismissId, Dpad.Down))
        assertEquals(Edge.OpenRail, full.resolve(full.tipDismissId, Dpad.Left))
        assertEquals(Edge.Stay, full.resolve(full.tipDismissId, Dpad.Right))

        // Shelves & Catalog
        assertEquals(Edge.OpenRail, full.resolve(full.artistId("ar1"), Dpad.Left))
        assertEquals(Edge.Move(full.artistId("ar2")), full.resolve(full.artistId("ar1"), Dpad.Right))
        assertEquals(Edge.Stay, full.resolve(full.artistId("ar2"), Dpad.Right))
        assertEquals(Edge.Move(full.fieldId), full.resolve(full.artistId("ar2"), Dpad.Up))
        assertEquals(Edge.Move(full.albumId("al1")), full.resolve(full.artistId("ar2"), Dpad.Down))
        assertEquals(Edge.Move(full.artistId("ar2")), full.resolve(full.albumId("al1"), Dpad.Up))
        assertEquals(Edge.Move(full.trackId("tr1")), full.resolve(full.albumId("al2"), Dpad.Down))
        assertEquals(Edge.Move(full.catalogId("c1")), full.resolve(full.trackId("tr1"), Dpad.Down))
        assertEquals(Edge.Move(full.catalogId("c2")), full.resolve(full.catalogId("c1"), Dpad.Down))
        assertEquals(Edge.Stay, full.resolve(full.catalogId("c2"), Dpad.Down))
        assertEquals(Edge.Move(full.catalogId("c1")), full.resolve(full.catalogId("c2"), Dpad.Up))
        assertEquals(Edge.Move(full.trackId("tr1")), full.resolve(full.catalogId("c1"), Dpad.Up))
        assertEquals(Edge.OpenRail, full.resolve(full.catalogId("c1"), Dpad.Left))
        assertEquals(Edge.Stay, full.resolve(full.catalogId("c1"), Dpad.Right))

        // Catalog import fallbacks
        assertEquals(full.catalogId("c2"), full.fallbackAfterCatalogImport("c1"))
        val singleCatalog = full.copy(catalogIds = listOf("c1"))
        assertEquals(full.trackId("tr1"), singleCatalog.fallbackAfterCatalogImport("c1"))

        // Empty with tip: field DOWN reaches tip Dismiss
        val emptyWithTip = SearchFocusGraph(
            scope = scope, showTip = true, recentTerms = emptyList(), showError = false,
            artistIds = emptyList(), albumIds = emptyList(), trackIds = emptyList(), catalogIds = emptyList()
        )
        assertEquals(Edge.Move(emptyWithTip.tipDismissId), emptyWithTip.resolve(emptyWithTip.fieldId, Dpad.Down))
        assertEquals(Edge.Stay, emptyWithTip.resolve(emptyWithTip.tipDismissId, Dpad.Down))
    }

    @Test
    fun chromeTipAndRecentDirectionalContractWithRailReturn() {
        app.jellyfin.auth.installSession(Session("http://127.0.0.1:9/", "u", "Test", "token", "device"))
        Prefs.searchRemoteTipDismissed = false
        Prefs.addRecentSearch("Daft Punk")
        Prefs.addRecentSearch("Aurora")
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val runtime = FocusRuntime().apply { windowActive(true) }
        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        NavigationRailLayout(true, RailDestination.Search, null, onSelect = {}) {
                            CoordinatedFocusScope("search-test", ScopeKind.Destination) {
                                SearchScreen(
                                    app = app,
                                    player = player,
                                    onBack = {},
                                    onOpenCollection = {},
                                    onOpenArtist = {}
                                )
                            }
                        }
                    }
                }
            }
            val field = compose.onNode(hasSetTextAction())
            val back = compose.onNodeWithText("Back")
            val voice = compose.onNodeWithText("Voice")
            val dismiss = compose.onNodeWithText("Dismiss")
            val aurora = compose.onNodeWithText("Aurora")
            val daft = compose.onNodeWithText("Daft Punk")
            val clear = compose.onNodeWithText("Clear history")
            val railSearch = compose.onNodeWithContentDescription("Search")

            field.assertIsFocused()

            // Field <-> Back <-> Voice <-> Tip Dismiss
            move(KeyEvent.KEYCODE_DPAD_UP)
            back.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            back.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            back.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            field.assertIsFocused()

            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            voice.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            voice.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            dismiss.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            dismiss.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            railSearch.assertIsFocused()
            railSearch.performKeyInput { pressKey(Key.DirectionRight) }
            dismiss.assertIsFocused()

            // Down from right-aligned Dismiss lands on the first recent chip (never Clear history)
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            aurora.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            field.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            voice.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            dismiss.assertIsFocused()

            // Dismissing tip returns focus to SearchField (never rail)
            dismiss.performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Dismiss")).fetchSemanticsNodes().isEmpty()
            }
            field.assertIsFocused()
            railSearch.assertIsNotFocused()

            // Recent chips traversal + boundaries + rail return
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            aurora.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            aurora.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            daft.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            clear.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            clear.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            daft.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            aurora.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            railSearch.assertIsFocused()
            railSearch.performKeyInput { pressKey(Key.DirectionRight) }
            aurora.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            field.assertIsFocused()
        } finally {
            compose.runOnIdle {
                player.disconnect()
                runtime.close()
            }
        }
    }

    @Test
    fun multiShelfResultsRememberCardsClampEdgesAndReturnFromRail() {
        app.jellyfin.auth.installSession(Session("http://localhost", "u", "Test", "token", "device"))
        Prefs.searchRemoteTipDismissed = true
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) =
                ItemsResponse(
                    items = listOf(
                        Fixtures.artist("Artist One"),
                        Fixtures.artist("Artist Two"),
                        Fixtures.album("Album One"),
                        Fixtures.album("Album Two"),
                        Fixtures.track("Track One"),
                        Fixtures.track("Track Two")
                    )
                )

            override suspend fun atmosAlbumIds() = emptySet<String>()
        })
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val runtime = FocusRuntime().apply { windowActive(true) }
        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        NavigationRailLayout(true, RailDestination.Search, null, onSelect = {}) {
                            CoordinatedFocusScope("search-shelves", ScopeKind.Destination) {
                                SearchScreen(app, player, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                            }
                        }
                    }
                }
            }
            val field = compose.onNode(hasSetTextAction()).assertIsFocused()
            field.performTextInput("One")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Track One")).fetchSemanticsNodes().isNotEmpty()
            }
            val artist1 = compose.onNodeWithText("Artist One")
            val artist2 = compose.onNodeWithText("Artist Two")
            val album1 = compose.onNodeWithText("Album One")
            val album2 = compose.onNodeWithText("Album Two")
            val track1 = compose.onNodeWithText("Track One")
            val railSearch = compose.onNodeWithContentDescription("Search")

            move(KeyEvent.KEYCODE_DPAD_DOWN)
            artist1.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            artist2.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            artist2.assertIsFocused()

            // Cross shelf down & back up remembers Artist Two
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            album1.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            album2.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            artist2.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            album2.assertIsFocused()

            // Down to Tracks, bottom clamp, LEFT to rail, RIGHT back to Track One
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            track1.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            track1.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            railSearch.assertIsFocused()
            railSearch.performKeyInput { pressKey(Key.DirectionRight) }
            track1.assertIsFocused()
        } finally {
            compose.runOnIdle {
                player.disconnect()
                runtime.close()
            }
        }
    }

    @Test
    fun noResultsAndErrorRetryRecoveryKeepFocusInsideContent() {
        app.jellyfin.auth.installSession(Session("http://localhost", "u", "Test", "token", "device"))
        Prefs.searchRemoteTipDismissed = true
        var mode = "empty"
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?): ItemsResponse {
                return when (mode) {
                    "error" -> throw IOException("offline")
                    "hit" -> ItemsResponse(items = listOf(Fixtures.album("Recovered Album")))
                    else -> ItemsResponse()
                }
            }

            override suspend fun atmosAlbumIds() = emptySet<String>()
        })
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val runtime = FocusRuntime().apply { windowActive(true) }
        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        NavigationRailLayout(true, RailDestination.Search, null, onSelect = {}) {
                            CoordinatedFocusScope("search-states", ScopeKind.Destination) {
                                SearchScreen(app, player, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                            }
                        }
                    }
                }
            }
            val field = compose.onNode(hasSetTextAction()).assertIsFocused()
            val railSearch = compose.onNodeWithContentDescription("Search")

            // No-results state: DOWN stays on field, rail never opens
            field.performTextInput("zzzz")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("No results", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("No results", substring = true).assertIsDisplayed()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            field.assertIsFocused()
            railSearch.assertIsNotFocused()

            // Error state -> Retry reachable via DOWN, OK recovers focus to result
            mode = "error"
            field.performTextInput("x")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Retry")).fetchSemanticsNodes().isNotEmpty()
            }
            val retry = compose.onNodeWithText("Retry")
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            retry.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_LEFT)
            railSearch.assertIsFocused()
            railSearch.performKeyInput { pressKey(Key.DirectionRight) }
            retry.assertIsFocused()

            mode = "hit"
            retry.performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Recovered Album")).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Recovered Album").assertIsFocused()
            railSearch.assertIsNotFocused()
        } finally {
            compose.runOnIdle {
                player.disconnect()
                runtime.close()
            }
        }
    }

    @Test
    fun catalogImportDisablesRowAndHandsFocusToNextActionableRow() {
        app.jellyfin.auth.installSession(Session("http://localhost", "u", "Test", "token", "device"))
        Prefs.searchRemoteTipDismissed = true
        MusicSources.install(object : MusicSource by originalSource {
            override val supportsCatalogImport: Boolean = true
            override suspend fun browse(query: LibraryFilter.ItemsQuery, cachePrefix: String?) = ItemsResponse()
            override suspend fun atmosAlbumIds() = emptySet<String>()
            override suspend fun catalogSearch(term: String): List<CatalogHit> = listOf(
                CatalogHit(id = "cat-1", title = "Catalog One", artist = "Band A"),
                CatalogHit(id = "cat-2", title = "Catalog Two", artist = "Band B")
            )

            override suspend fun importFromCatalog(id: String): String = "job-$id"
            override suspend fun catalogImportState(jobId: String): String = "queued"
        })
        val player = PlayerConnection(app) { app.jellyfin.auth.session }
        val runtime = FocusRuntime().apply { windowActive(true) }
        fun move(code: Int) = compose.runOnIdle {
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)) { false })
            assertTrue(runtime.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)) { false })
        }
        try {
            compose.setContent {
                AuraTheme {
                    CompositionLocalProvider(LocalFocusRuntime provides runtime) {
                        NavigationRailLayout(true, RailDestination.Search, null, onSelect = {}) {
                            CoordinatedFocusScope("search-catalog", ScopeKind.Destination) {
                                SearchScreen(app, player, onBack = {}, onOpenCollection = {}, onOpenArtist = {})
                            }
                        }
                    }
                }
            }
            val field = compose.onNode(hasSetTextAction()).assertIsFocused()
            field.performTextInput("Cat")
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Catalog Two")).fetchSemanticsNodes().isNotEmpty()
            }
            val cat1 = compose.onNodeWithText("Catalog One")
            val cat2 = compose.onNodeWithText("Catalog Two")
            val railSearch = compose.onNodeWithContentDescription("Search")

            move(KeyEvent.KEYCODE_DPAD_DOWN)
            cat1.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            cat2.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_DOWN)
            cat2.assertIsFocused()
            move(KeyEvent.KEYCODE_DPAD_UP)
            cat1.assertIsFocused()

            // OK starts import on Catalog One -> row becomes Queued (disabled) -> focus moves to Catalog Two
            cat1.performKeyInput { pressKey(Key.DirectionCenter) }
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("Queued")).fetchSemanticsNodes().isNotEmpty()
            }
            cat2.assertIsFocused()
            railSearch.assertIsNotFocused()
        } finally {
            compose.runOnIdle {
                player.disconnect()
                runtime.close()
            }
        }
    }
}
