package com.hans.aura.player.controller

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.data.JellyfinClient
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.JellyfinSource
import com.hans.aura.data.MediaRepository
import com.hans.aura.data.MusicSource
import com.hans.aura.data.Prefs
import com.hans.aura.data.SourceSessionSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AutoplayPolicyTest {

    private lateinit var baseSource: JellyfinSource

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Prefs.init(context)
        Prefs.autoplayMusic = true
        val client = JellyfinClient(context)
        baseSource = JellyfinSource(client, MediaRepository(client, { client.auth.session }))
    }

    @Test
    fun `skips cleanly when source does not support instant mix`() = runTest {
        var instantMixCalled = false
        val unsupported = object : MusicSource by baseSource {
            override val supportsInstantMix: Boolean = false
            override fun sessionSnapshot(): SourceSessionSnapshot =
                SourceSessionSnapshot("http://example", "u1", "tok", "dev")
            override suspend fun instantMix(seedId: String, userId: String, limit: Int): List<JellyfinItem> {
                instantMixCalled = true
                return listOf(JellyfinItem(id = "next-1", name = "Next", type = "Audio"))
            }
        }
        val player = FakePlayer(mutableListOf(MediaItem.Builder().setMediaId("seed-1").build()))
        val policy = AutoplayPolicy(
            registry = QueueRegistry(),
            scope = this,
            sourceProvider = { unsupported },
            toMediaItem = { track, serverUrl -> toMediaItem(track, serverUrl, "Unknown artist") },
            postMain = { it() }
        )

        policy.maybeContinue(player.asPlayer())
        advanceUntilIdle()

        assertFalse(instantMixCalled)
        assertEquals(1, player.items.size)
        assertFalse(player.prepared)
    }

    @Test
    fun `calls source instantMix and appends filtered tracks when supported`() = runTest {
        var capturedSeed: String? = null
        var capturedUser: String? = null
        var capturedLimit: Int? = null
        val supported = object : MusicSource by baseSource {
            override val supportsInstantMix: Boolean = true
            override fun sessionSnapshot(): SourceSessionSnapshot =
                SourceSessionSnapshot("http://example", "u1", "tok", "dev")
            override suspend fun instantMix(seedId: String, userId: String, limit: Int): List<JellyfinItem> {
                capturedSeed = seedId
                capturedUser = userId
                capturedLimit = limit
                return listOf(
                    JellyfinItem(id = "seed-1", name = "Duplicate Seed", type = "Audio"),
                    JellyfinItem(id = "album-1", name = "Album", type = "MusicAlbum"),
                    JellyfinItem(id = "next-1", name = "Next One", type = "Audio"),
                    JellyfinItem(id = "next-2", name = "Next Two", type = "Audio")
                )
            }
        }
        val player = FakePlayer(mutableListOf(MediaItem.Builder().setMediaId("seed-1").build()))
        val registry = QueueRegistry()
        val policy = AutoplayPolicy(
            registry = registry,
            scope = this,
            sourceProvider = { supported },
            toMediaItem = { track, serverUrl -> toMediaItem(track, serverUrl, "Unknown artist") },
            postMain = { it() }
        )

        policy.maybeContinue(player.asPlayer())
        advanceUntilIdle()

        assertEquals("seed-1", capturedSeed)
        assertEquals("u1", capturedUser)
        assertEquals(40, capturedLimit)
        assertEquals(listOf("seed-1", "next-1", "next-2"), player.items.map { it.mediaId })
        assertEquals(1, player.seekedToIndex)
        assertTrue(player.prepared)
        assertTrue(player.playWhenReady)
    }

    private class FakePlayer(val items: MutableList<MediaItem>) {
        var repeatMode: Int = Player.REPEAT_MODE_OFF
        var prepared: Boolean = false
        var playWhenReady: Boolean = false
        var seekedToIndex: Int = -1

        @Suppress("UNCHECKED_CAST")
        fun asPlayer(): Player = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getRepeatMode" -> repeatMode
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args[0] as Int]
                "addMediaItems" -> {
                    val added = args.last() as List<MediaItem>
                    items.addAll(added)
                    Unit
                }
                "seekToDefaultPosition" -> {
                    seekedToIndex = args[0] as Int
                    Unit
                }
                "prepare" -> {
                    prepared = true
                    Unit
                }
                "setPlayWhenReady" -> {
                    playWhenReady = args[0] as Boolean
                    Unit
                }
                else -> null
            }
        } as Player
    }
}
