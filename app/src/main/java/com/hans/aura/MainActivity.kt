package com.hans.aura

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import com.hans.aura.remote.MirrorServer
import com.hans.aura.ui.AppIntents
import com.hans.aura.ui.AppRoot
import com.hans.aura.ui.DebugNav
import com.hans.aura.ui.common.FocusTrace
import com.hans.aura.ui.common.FocusShadow
import com.hans.aura.ui.common.InstallFocusTrace
import com.hans.aura.ui.common.LocalFocusShadow
import com.hans.aura.ui.theme.AuraTheme

class MainActivity : ComponentActivity() {
    private val focusShadow = if (BuildConfig.DEBUG) FocusShadow() else null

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
                if (BuildConfig.DEBUG) {
                    InstallFocusTrace("activity")
                    CompositionLocalProvider(LocalFocusShadow provides focusShadow) {
                        AppRoot()
                    }
                } else AppRoot()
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
        return if (BuildConfig.DEBUG) {
            FocusTrace.withKey(event) {
                val decision = focusShadow?.beforeKey(event)
                val handled = dispatchAuraKeyEvent(event)
                focusShadow?.afterKey(decision)
                handled
            }
        } else dispatchAuraKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (BuildConfig.DEBUG) {
            FocusTrace.window(hasFocus)
            focusShadow?.windowActive(hasFocus)
        }
    }

    private fun dispatchAuraKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            onBackPressedDispatcher.onBackPressed()
            return true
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
