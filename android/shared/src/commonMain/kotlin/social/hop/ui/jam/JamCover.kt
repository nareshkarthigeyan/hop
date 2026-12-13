package social.hop.ui.jam

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * Sheets and menus open over the app. On a computer the Jam's video is a native view that
 * paints above everything Compose draws, so it would sit on top of them: while anything covers
 * the app, the picture steps aside (the sound plays on).
 */
object JamCover {
    private var count = 0
    /** The desktop player listens; elsewhere the video is part of the layout and needs nothing. */
    var onChange: (() -> Unit)? = null

    val covered: Boolean get() = count > 0

    /** Covers the app while this is in the composition and [active]. */
    @Composable
    fun While(active: Boolean = true) {
        DisposableEffect(active) {
            if (active) {
                count++
                onChange?.invoke()
            }
            onDispose {
                if (active) {
                    count--
                    onChange?.invoke()
                }
            }
        }
    }
}
