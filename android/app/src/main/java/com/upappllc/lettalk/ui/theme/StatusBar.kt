package com.upappllc.lettalk.ui.theme

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat

private var darkScreens = 0

/**
 * White clock/battery icons while a dark full-screen page (call, sign-in) is showing: the normal dark
 * ones can't be read there. Counted, so moving from one dark page to the next doesn't flip them back.
 */
@Composable
fun LightStatusBarIcons() {
    val activity = LocalContext.current as? ComponentActivity ?: return
    val darkTheme = appIsDark()
    DisposableEffect(activity, darkTheme) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        darkScreens++
        bars.isAppearanceLightStatusBars = false
        onDispose { if (--darkScreens == 0) bars.isAppearanceLightStatusBars = !darkTheme }
    }
}

/** The phone's own bars follow the app's theme, not the phone's: a dark app on a light phone needs a white clock. */
@Composable
internal fun BarsLikeTheApp(dark: Boolean) {
    val activity = LocalContext.current as? ComponentActivity ?: return
    DisposableEffect(activity, dark) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (darkScreens == 0) bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
        onDispose { }
    }
}
