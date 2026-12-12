package social.hop.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import social.hop.ui.theme.HopColors

/**
 * Hop's mouse pointers: the arrow in the theme's ink, outlined in the page colour, with the accent
 * dot that has landed at its tail, so it follows the theme and shows on accent buttons too.
 * [link] and [text] are the system's pointing hand and I-beam. On the phone all three are the
 * platform's own (nothing hovers there).
 */
class HopCursors(val arrow: PointerIcon, val link: PointerIcon, val text: PointerIcon)

val LocalHopCursors = staticCompositionLocalOf { HopCursors(PointerIcon.Default, PointerIcon.Hand, PointerIcon.Text) }

/** The pointers for [colors]: the theme's target colours, not a crossfade frame. */
@Composable
expect fun rememberHopCursors(colors: HopColors): HopCursors

/** Something to click: Hop's link pointer. */
fun Modifier.hopLinkCursor(): Modifier = composed { pointerHoverIcon(LocalHopCursors.current.link) }

/** Somewhere to type: Hop's I-beam, over the text field's own. */
fun Modifier.hopTextCursor(): Modifier = composed { pointerHoverIcon(LocalHopCursors.current.text, overrideDescendants = true) }

/** The whole window: Hop's arrow wherever nothing asks for another pointer. */
fun Modifier.hopArrowCursor(): Modifier = composed { pointerHoverIcon(LocalHopCursors.current.arrow) }
