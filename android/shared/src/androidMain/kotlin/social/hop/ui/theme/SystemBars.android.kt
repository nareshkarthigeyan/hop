package social.hop.ui.theme

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

@Composable
internal actual fun SystemBarIcons(dark: Boolean, background: androidx.compose.ui.graphics.Color) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
        val argb = background.toArgb()
        if ((window.decorView.background as? android.graphics.drawable.ColorDrawable)?.color != argb) {
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(argb))
        }
    }
}
