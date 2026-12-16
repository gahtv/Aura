package com.hans.aura

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.AppIntents
import com.hans.aura.ui.AppRoot
import com.hans.aura.ui.DebugNav
import com.hans.aura.ui.theme.AuraTheme

class MainActivity : ComponentActivity() {
    private val capturedVolumeKeys = mutableSetOf<Int>()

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
                AppRoot()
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
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        // Opt-in hardware volume key capture (HA bridge); off by default so the
        // OS/CEC passthrough keeps owning the volume keys.
        val ha = (application as? AuraApp)?.container?.haVolumeController
        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (ha?.canHandleVolumeStep() == true) {
                        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) ha.volumeUp() else ha.volumeDown()
                        capturedVolumeKeys.add(event.keyCode)
                        return true
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    if (capturedVolumeKeys.remove(event.keyCode)) return true
                }
            }
            KeyEvent.KEYCODE_VOLUME_MUTE -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (ha?.canHandleMute() == true) {
                        if (event.repeatCount == 0) ha.toggleMute()
                        capturedVolumeKeys.add(event.keyCode)
                        return true
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    if (capturedVolumeKeys.remove(event.keyCode)) return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * Launch-intent policy for [MainActivity.onCreate]. A null saved state means a
 * fresh launch, the only case where the launch intent (system deep link or
 * debug extras) may be applied; a restored Activity must keep its restored
 * back stack untouched.
 */
internal fun shouldDispatchLaunchIntent(savedState: Bundle?): Boolean = savedState == null
