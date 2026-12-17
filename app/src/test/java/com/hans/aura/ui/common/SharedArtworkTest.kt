package com.hans.aura.ui.common

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsFocused
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedArtworkTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cornerEndpointsUseTheirCounterpartWithoutShapeAssumptions() {
        val corners = ArtworkCorners()
        val card = Any()
        val header = Any()
        assertEquals(7.dp, corners.otherRadius(card, 7.dp))
        corners.endpoints[card] = 7.dp
        corners.endpoints[header] = 29.dp
        assertEquals(29.dp, corners.otherRadius(card, 7.dp))
        assertEquals(7.dp, corners.otherRadius(header, 29.dp))
        corners.endpoints.remove(card)
        assertEquals(29.dp, corners.otherRadius(header, 29.dp))
    }

    @Test
    fun cornerSpringCanOvershootAFlatHeroWithoutCreatingANegativeCorner() {
        assertEquals(RoundedCornerShape(0.dp), artworkCornerShape((-0.01).dp))
        assertEquals(RoundedCornerShape(8.dp), artworkCornerShape(8.dp))
    }

    @Test
    fun largerHeaderHasTheCachedCardDuringLoading() {
        val url = "https://fixture/album?maxWidth=480"
        val bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        var oldStarted = false
        var headerStarted = false
        lateinit var loader: ImageLoader
        compose.setContent {
            val context = LocalContext.current
            loader = remember {
                ImageLoader.Builder(context)
                    .components { add(Interceptor { error("offline fixture") }) }
                    .build().also { it.memoryCache!![MemoryCache.Key(url)] = MemoryCache.Value(bitmap) }
            }
            val header = artworkRequest("https://fixture/album?maxWidth=800", placeholderKey = url)
            assertEquals("https://fixture/album?maxWidth=800", header.data)
            assertEquals(header.data, header.memoryCacheKey?.key)
            androidx.compose.runtime.LaunchedEffect(Unit) {
                loader.enqueue(ImageRequest.Builder(context).data(url).size(216)
                    .target(onStart = { assertEquals(null, it) })
                    .listener(onStart = { oldStarted = true })
                    .build())
                loader.enqueue(header.newBuilder().size(216)
                    .listener(onStart = {
                        assertSame(bitmap, (loader.memoryCache!![it.placeholderMemoryCacheKey!!]!!.bitmap))
                        headerStarted = true
                    })
                    .target(onStart = { assertSame(bitmap, (it as BitmapDrawable).bitmap) })
                    .build())
            }
        }
        compose.waitUntil { oldStarted && headerStarted }
        compose.runOnIdle { loader.shutdown() }
    }

    @Test
    fun artworkRequestsReuseThePosterAsPlaceholder() {
        compose.setContent {
            val request = artworkRequest("https://fixture/album?maxWidth=480")
            assertEquals(request.memoryCacheKey, request.placeholderMemoryCacheKey)
            assertEquals(request.data, request.memoryCacheKey?.key)
            val empty = artworkRequest(null)
            assertEquals(null, empty.memoryCacheKey)
            assertEquals(null, empty.placeholderMemoryCacheKey)
        }
    }

    @Test
    fun duplicateAlbumOccurrencesHaveDistinctStableCompositionKeys() {
        val refresh = mutableStateOf(0)
        val tokens = mutableMapOf<String, Long>()
        compose.setContent {
            refresh.value
            for (shelf in listOf("recent", "favorites")) key(shelf) {
                key("album") {
                    val token = currentCompositeKeyHashCode
                    tokens.put(shelf, token)?.let { assertEquals(it, token) }
                }
            }
        }
        compose.runOnIdle {
            assertNotEquals(tokens["recent"], tokens["favorites"])
            refresh.value++
        }
        compose.waitForIdle()
    }

    @Test
    fun missingScopesPreserveModifierIdentity() {
        val modifier = Modifier.size(40.dp)
        compose.setContent {
            assertSame(modifier, modifier.sharedArtwork("album", 7.dp))
            SharedTransitionLayout {
                CompositionLocalProvider(LocalArtworkTransition provides this) {
                    assertSame(modifier, modifier.sharedArtwork("album", 7.dp))
                }
            }
        }
    }

    @Test
    fun matchingAlbumIdsShareArtwork() = checkMatch("album", true)

    @Test
    fun differentAlbumIdsDoNotShareArtwork() = checkMatch("other", false)

    @Test
    fun emptyIdDoesNotMatchAnAlbum() = checkMatch("", false)

    @Test
    fun artistPortraitMatchesItsDestination() = checkMatch("artist:same", true) {
        Modifier.sharedArtistPortrait("same")
    }

    @Test
    fun artistPortraitDoesNotMatchAnAlbumWithTheSameId() = checkMatch("same", false) {
        Modifier.sharedArtistPortrait("same")
    }

    @Test
    fun rectangularArtistPreviewMatchesTheArtistPortrait() = checkMatch("artist:same", true) {
        Modifier.sharedArtwork(artistArtworkKey("same"), 0.dp)
    }

    @Test
    fun railCoverMatchesNowPlayingWithoutCompetingWithAlbumArtwork() {
        assertNotEquals("same", railArtworkKey("same"))
        checkMatch("now-playing-rail:same", true) {
            Modifier.sharedArtwork(railArtworkKey("same"), 12.dp)
        }
    }

    @Test
    fun artworkCanShareUsingTheFaceVisibilityInsteadOfDestinationVisibility() =
        checkMatch("lyrics:cover", true, provideDestinationVisibility = false) {
            Modifier.sharedArtwork("lyrics:cover", this)
        }

    @Test
    fun activeDestinationPreservesNonFocusableContentGroup() {
        withFocusRuntime({
            val runtime = requireNotNull(LocalFocusRuntime.current)
            CoordinatedFocusScope(Unit, ScopeKind.Destination) {
                val card = FocusId(requireNotNull(LocalFocusScope.current), RegionId("test"), TargetKey("card"))
                DestinationFocusGate(true) {
                    Box(Modifier.focusGroup()) {
                        Column(Modifier.focusGroup()) {
                            Box(Modifier.size(40.dp).testTag("card")
                                .coordinatedFocusTarget(runtime, card) { Edge.DelegateToSystem }.focusable())
                        }
                    }
                }
                val windowActive = runtime.isWindowActive
                LaunchedEffect(card, windowActive) { if (windowActive) runtime.enter(card) }
            }
        }) {
            compose.onNodeWithTag("card").assertIsFocused()
        }
    }

    @Test
    fun outgoingDestinationCannotStealFocusWhenItsDataArrives() {
        val active = mutableStateOf(true)
        val ready = mutableStateOf(false)
        withFocusRuntime({
            val runtime = requireNotNull(LocalFocusRuntime.current)
            Box {
                CoordinatedFocusScope("outgoing", ScopeKind.Destination, active = active.value) {
                    val id = FocusId(requireNotNull(LocalFocusScope.current), RegionId("test"), TargetKey("outgoing"))
                    DestinationFocusGate(active.value) {
                        if (ready.value) Box(Modifier.size(40.dp).testTag("outgoing")
                            .coordinatedFocusTarget(runtime, id) { Edge.DelegateToSystem }.focusable())
                    }
                    LaunchedEffect(ready.value) { if (ready.value) runtime.enter(id) }
                }
                CoordinatedFocusScope("incoming", ScopeKind.Destination, active = !active.value) {
                    val id = FocusId(requireNotNull(LocalFocusScope.current), RegionId("test"), TargetKey("incoming"))
                    DestinationFocusGate(!active.value) {
                        Box(Modifier.size(40.dp).testTag("incoming")
                            .coordinatedFocusTarget(runtime, id) { Edge.DelegateToSystem }.focusable())
                    }
                    LaunchedEffect(active.value) { if (!active.value) runtime.enter(id) }
                }
            }
        }) {
            compose.runOnIdle { active.value = false }
            compose.waitForIdle()
            compose.onNodeWithTag("incoming").assertIsFocused()
            compose.runOnIdle { ready.value = true }
            compose.waitForIdle()
            compose.onNodeWithTag("incoming").assertIsFocused()
        }
    }

    private fun withFocusRuntime(content: @Composable () -> Unit, verify: () -> Unit) {
        val runtime = FocusRuntime()
        compose.setContent { CompositionLocalProvider(LocalFocusRuntime provides runtime, content = content) }
        compose.runOnIdle { runtime.windowActive(true) }
        try {
            verify()
        } finally {
            compose.runOnIdle { runtime.close() }
        }
    }

    private fun checkMatch(
        destinationKey: String,
        expected: Boolean,
        provideDestinationVisibility: Boolean = true,
        source: @Composable AnimatedVisibilityScope.() -> Modifier = {
            Modifier.sharedArtwork("album", 7.dp)
        }
    ) {
        compose.mainClock.autoAdvance = false
        val destination = mutableStateOf(false)
        var target: SharedTransitionScope.SharedContentState? = null
        compose.setContent {
            SharedTransitionLayout {
                AnimatedContent(destination.value, label = "test") { detail ->
                    CompositionLocalProvider(
                        LocalArtworkTransition provides this@SharedTransitionLayout,
                        LocalArtworkCorners provides remember { mutableMapOf() },
                        LocalArtworkVisibility provides this@AnimatedContent.takeIf { provideDestinationVisibility }
                    ) {
                        if (detail) {
                            val state = rememberSharedContentState(destinationKey)
                            target = state
                            Box(Modifier.size(120.dp).sharedElement(state, this@AnimatedContent))
                        } else {
                            Box(Modifier.size(40.dp).then(source(this@AnimatedContent)))
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { destination.value = true }
        repeat(3) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        compose.runOnIdle {
            if (expected) assertTrue(target?.isMatchFound == true)
            else assertFalse(target?.isMatchFound == true)
        }
    }
}
