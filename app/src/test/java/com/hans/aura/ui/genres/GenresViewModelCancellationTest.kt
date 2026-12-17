package com.hans.aura.ui.genres

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.hans.aura.AuraApp
import com.hans.aura.data.JellyfinItem
import com.hans.aura.data.MusicSource
import com.hans.aura.data.MusicSources
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GenresViewModelCancellationTest {
    private val store = ViewModelStore()
    private lateinit var app: AuraApp
    private lateinit var originalSource: MusicSource

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        app = ApplicationProvider.getApplicationContext()
        originalSource = requireNotNull(MusicSources.current)
    }

    @After
    fun tearDown() {
        store.clear()
        MusicSources.install(originalSource)
        Dispatchers.resetMain()
    }

    @Test
    fun `cancelling a load does not set error state`() = runBlocking {
        val started = CountDownLatch(1)
        MusicSources.install(object : MusicSource by originalSource {
            override suspend fun genres(): List<JellyfinItem> {
                started.countDown()
                awaitCancellation()
            }
        })
        val model = ViewModelProvider(
            object : ViewModelStoreOwner { override val viewModelStore = store },
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    GenresViewModel(app) as T
            }
        )[GenresViewModel::class.java]
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val loadJob: Job = model.viewModelScope.coroutineContext[Job]!!.children.single()

        store.clear()
        withTimeout(5_000) { loadJob.join() }

        assertNull(model.state.value.error)
        assertNull(model.state.value.genres)
    }
}
