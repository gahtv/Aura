package com.hans.aura

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.AppIntents
import com.hans.aura.ui.AppRoot
import com.hans.aura.ui.DebugNav
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.FocusTrace
import com.hans.aura.ui.common.InstallFocusTrace
import com.hans.aura.ui.common.LocalFocusRuntime
import com.hans.aura.ui.common.navigationKeyCode
import com.hans.aura.ui.screensaver.IdleScreensaver
import com.hans.aura.ui.theme.AuraTheme

class MainActivity : ComponentActivity() {
    private val capturedVolumeKeys = mutableSetOf<Int>()
    private val focusRuntime = FocusRuntime()
    private val screensaver = IdleScreensaver()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // LAN mirror link: /state + /navigate for remote controls.
        MirrorServer.start()
        MirrorServer.bind(this)
        // A recreated Activity (rotation, process-death restore) inherits the
        // original launch intent. Dispatching it again would re-apply an
        // ACTION_VIEW deep link over the restored back stack, so launch extras
        // are only consumed on a fresh launch. onNewIntent (am start into a
        // running app) still always dispatches.
        if (shouldDispatchLaunchIntent(savedInstanceState)) {
            // Debug deep links: adb am start --es aura_debug_screen <name>
            handleDebugIntent(intent)
            AppIntents.postFromIntent(intent)
        }
        setContent {
            AuraTheme {
                if (BuildConfig.DEBUG) InstallFocusTrace("activity")
                CompositionLocalProvider(LocalFocusRuntime provides focusRuntime) {
                    AppRoot(screensaver)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Debug deep links must also fire when the activity is already running
        // (am start without force-stop delivers onNewIntent, not onCreate).
        this.intent = intent
        handleDebugIntent(intent)
        AppIntents.postFromIntent(intent)
    }

    /** Deferred debug extras, debuggable builds only (see ui/DebugNav.kt). */
    private fun handleDebugIntent(intent: Intent?) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        DebugNav.postFromIntent(intent)
    }

    /**
     * BACK must always mean navigation (pop / exit), never Compose's internal
     * "move focus out of the group" behavior — which otherwise hijacks BACK
     * while a focus group (menu bar, search results) is focused.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // First of all: the key that ends the screensaver does nothing else, so
        // neither its press nor its release can move focus underneath.
        screensaver.onKey(event, (application as AuraApp).container.player.value)?.let { handled ->
            if (handled) return true
            // Screensaver left the key to the platform (e.g. volume keys). Give
            // opt-in Home Assistant volume key capture a chance to consume it
            // without waking the screensaver or leaking to the screen underneath.
            return dispatchCapturedVolumeKey(event)
        }
        return if (BuildConfig.DEBUG) {
            FocusTrace.withKey(event) { focusRuntime.dispatch(event) { dispatchLegacyFocusEvent(event) } }
        } else focusRuntime.dispatch(event) { dispatchLegacyFocusEvent(event) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) capturedVolumeKeys.clear()
        if (BuildConfig.DEBUG) FocusTrace.window(hasFocus)
        focusRuntime.windowActive(hasFocus)
    }

    override fun onDestroy() {
        capturedVolumeKeys.clear()
        focusRuntime.close()
        super.onDestroy()
    }

    private fun dispatchLegacyFocusEvent(event: KeyEvent): Boolean {
        if (event.navigationKeyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                onBackPressedDispatcher.onBackPressed()
            }
            return true
        }
        if (dispatchCapturedVolumeKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun dispatchCapturedVolumeKey(event: KeyEvent): Boolean {
        // Opt-in hardware volume key capture (HA bridge); off by default so the
        // OS/CEC passthrough keeps owning the volume keys.
        val ha = (application as? AuraApp)?.container?.haVolumeController
        return handleCapturedVolumeKey(event, ha, capturedVolumeKeys)
    }
}

internal fun handleCapturedVolumeKey(
    event: KeyEvent,
    ha: HomeAssistantVolumeController?,
    capturedVolumeKeys: MutableSet<Int>
): Boolean {
    val isStepKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
        event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
    val isMuteKey = event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
    if (!isStepKey && !isMuteKey) return false

    when (event.action) {
        KeyEvent.ACTION_DOWN -> {
            val alreadyCaptured = event.keyCode in capturedVolumeKeys
            if (event.repeatCount > 0) {
                // A held key belongs to whoever saw the initial press; never
                // hand repeats to the platform mid-hold.
                if (!alreadyCaptured) return false
                if (isStepKey && ha?.canHandleVolumeStep() == true) {
                    if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) ha.volumeUp() else ha.volumeDown()
                }
                return true
            }
            if (ha == null) {
                capturedVolumeKeys.remove(event.keyCode)
                return false
            }
            val canHandle = if (isStepKey) {
                ha.canHandleVolumeStep()
            } else {
                ha.canHandleMute()
            }
            if (!canHandle) {
                // Fresh press is uncaptured: drop any stale ownership from a
                // missed release so this hold cannot split across owners.
                capturedVolumeKeys.remove(event.keyCode)
                return false
            }
            if (isStepKey) {
                if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) ha.volumeUp() else ha.volumeDown()
            } else {
                ha.toggleMute()
            }
            capturedVolumeKeys.add(event.keyCode)
            return true
        }
        KeyEvent.ACTION_UP -> {
            if (capturedVolumeKeys.remove(event.keyCode)) return true
        }
    }
    return false
}

/**
 * Launch-intent policy for [MainActivity.onCreate]. A null saved state means a
 * fresh launch, the only case where the launch intent (system deep link or
 * debug extras) may be applied; a restored Activity must keep its restored
 * back stack untouched.
 */
internal fun shouldDispatchLaunchIntent(savedState: Bundle?): Boolean = savedState == null
