package com.hans.aura.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.hans.aura.di.AppContainer

/**
 * Composition-scoped handle to the app's dependency graph. The app shell
 * ([com.hans.aura.ui.AppRoot]) provides it for every signed-in screen, the
 * dream ([com.hans.aura.ui.screensaver.MusicDreamService]) for the
 * screensaver.
 */
val LocalAppContainer: ProvidableCompositionLocal<AppContainer?> =
    staticCompositionLocalOf { null }

/**
 * Reads the [AppContainer] in composition. Content rendered outside the shell
 * — e.g. Compose / Robolectric tests that mount a screen directly — falls back
 * to the application context's container, which is the very instance the shell
 * would provide, so a screen never depends on being wrapped.
 */
@Composable
fun rememberAppContainer(): AppContainer =
    LocalAppContainer.current
        ?: (LocalContext.current.applicationContext as com.hans.aura.AuraApp).container
