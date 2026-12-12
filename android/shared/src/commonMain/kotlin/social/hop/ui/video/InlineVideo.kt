package social.hop.ui.video

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import social.hop.links.LinkKind

/** The one video playing in place; starting another stops this one. Holds the playing card's key. */
object InlinePlayback {
    val current = MutableStateFlow<String?>(null)
}

/**
 * A YouTube video playing in place inside a link card (Android: a web view under Hop's own
 * controls). [onFullscreen] gets the position in seconds.
 */
@Composable
expect fun InlineYouTube(kind: LinkKind.YouTubeVideo, modifier: Modifier, onFullscreen: (Int) -> Unit, onOpenInYouTube: () -> Unit)
