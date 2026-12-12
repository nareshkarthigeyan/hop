package social.hop.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.PointerIcon
import social.hop.ui.theme.HopColors

private val PLATFORM = HopCursors(PointerIcon.Default, PointerIcon.Hand, PointerIcon.Text)

@Composable
actual fun rememberHopCursors(colors: HopColors): HopCursors = PLATFORM
