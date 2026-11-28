package io.github.artcraftandroid.capcraft.ui.editor

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import io.github.artcraftandroid.capcraft.ui.ActiveStudioThemeState
import io.github.artcraftandroid.capcraft.ui.Palette

/**
 * The status and navigation bar icons while an editor is open: dark icons over the light themes'
 * chrome, light icons over the dark theme's. Leaving puts back the app's default dark bars, which
 * Home then replaces with its own.
 */
@Composable
fun EditorSystemBars() {
    val activity = LocalContext.current as? ComponentActivity
    val theme = ActiveStudioThemeState.value
    DisposableEffect(activity, theme) {
        if (Palette.isDark) {
            activity?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Palette.Timeline.toArgb()),
            )
        } else {
            val bar = Palette.Timeline.toArgb()
            activity?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.light(bar, bar),
            )
        }
        onDispose {
            activity?.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
                navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            )
        }
    }
}
