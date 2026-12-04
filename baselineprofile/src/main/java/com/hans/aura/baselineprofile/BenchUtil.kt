package com.hans.aura.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

internal const val PACKAGE = "com.hans.aura"
internal const val TIMEOUT_MS = 15_000L

internal fun MacrobenchmarkScope.launchHome() {
    pressHome()
    startActivityAndWait()
    // The rail tab is a contentDescription, not text; it exists on every
    // signed-in screen except Now Playing.
    device.await(By.pkg(PACKAGE).desc("Home"), "Home (sign in to Jellyfin on the test device first)")
}

internal fun UiDevice.await(selector: BySelector, screen: String): UiObject2 =
    checkNotNull(wait(Until.findObject(selector), TIMEOUT_MS)) { "Could not find $screen" }
