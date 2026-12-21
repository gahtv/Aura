package com.hans.aura.ui.screensaver

import android.service.dreams.DreamService
import android.view.KeyEvent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hans.aura.AuraApp
import com.hans.aura.handleCapturedVolumeKey
import com.hans.aura.ui.common.LocalAppContainer
import com.hans.aura.ui.theme.AuraTheme
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag

/**
 * Aura as the system screensaver, for whoever selects it in the TV's settings.
 *
 * It only looks at the player the app already has (`AppContainer.player`). It never
 * opens a connection of its own, because connecting is what starts the playback
 * service, and a second connection would also continue an ended queue twice.
 */
class MusicDreamService : DreamService() {

    private var owner: DreamOwner? = null

    // Runs again with a new window when a display mode change relaunches the dream.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isFullscreen = true
        val app = application as AuraApp
        val owner = DreamOwner().also { this.owner = it }
        window.decorView.apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
        }
        setContentView(
            ComposeView(this).apply {
                setContent {
                    AuraTheme {
                        CompositionLocalProvider(LocalAppContainer provides app.container) {
                            ScreensaverScreen(app)
                        }
                    }
                }
            }
        )
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        owner?.moveTo(Lifecycle.State.RESUMED)
        AuraLog.i(AuraTag.DREAM, "dream=on")
    }

    override fun onDreamingStopped() {
        capturedVolumeKeys.clear()
        owner?.moveTo(Lifecycle.State.CREATED)
        AuraLog.i(AuraTag.DREAM, "dream=off")
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        capturedVolumeKeys.clear()
        destroyOwner()
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        capturedVolumeKeys.clear()
        destroyOwner()
        super.onDestroy()
    }

    private fun destroyOwner() {
        owner?.destroy()
        owner = null
    }

    private val keys = DreamKeys()

    // Per-instance set of volume keys whose PRESS the HA bridge captured, so only
    // those releases are consumed again (same shape as MainActivity's capture).
    private val capturedVolumeKeys = mutableSetOf<Int>()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Opt-in HA volume key capture (Settings > Advanced): captured keys are
        // consumed here and never reach the platform, so they cannot wake the
        // dream. Uncaptured volume keys keep the old route: platform (wakes).
        val app = application as AuraApp
        val ha = app.container.haVolumeController
        if (isVolumeKey(event.keyCode) && handleCapturedVolumeKey(event, ha, capturedVolumeKeys)) {
            return true
        }
        return when (keys.route(event)) {
            DreamKeys.Route.PLAYBACK -> handleTransportKey(event, app.container.player.value)
            DreamKeys.Route.DREAM -> super.dispatchKeyEvent(event)
            DreamKeys.Route.SWALLOW -> true
        }
    }
}

/**
 * Which keys the dream hands to [DreamService]. Not interactive, so the platform wakes up
 * on a key it is given: on the press, or on the release of a confirm key where
 * `dream_handles_confirm_keys` is set (Android 16). A release is passed on only after
 * its press: one pressed before the dream opened, for example on "Start now", must not
 * end it at once. Playback keys never wake it: transport keys act on the app's player,
 * and volume keys go to the platform unless the Home Assistant bridge captured the
 * press (see [MusicDreamService.dispatchKeyEvent]).
 */
internal class DreamKeys {
    enum class Route { PLAYBACK, DREAM, SWALLOW }

    private val pressed = mutableSetOf<Int>()

    fun route(event: KeyEvent): Route = when {
        isPlaybackKey(event.keyCode) -> Route.PLAYBACK
        event.action == KeyEvent.ACTION_DOWN -> {
            pressed += event.keyCode
            Route.DREAM
        }
        event.action == KeyEvent.ACTION_UP && pressed.remove(event.keyCode) -> Route.DREAM
        else -> Route.SWALLOW
    }
}

/** What a ComposeView finds in an Activity and a dream window does not have. */
private class DreamOwner : SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    init {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    fun moveTo(state: Lifecycle.State) {
        registry.currentState = state
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
