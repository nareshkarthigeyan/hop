package social.hop.ui.video

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import social.hop.links.LinkKind

/** Inline video on the desktop comes with the embedded browser (phase 2): until then, the browser. */
@Composable
actual fun InlineYouTube(kind: LinkKind.YouTubeVideo, modifier: Modifier, onFullscreen: (Int) -> Unit, onOpenInYouTube: () -> Unit) {
    LaunchedEffect(kind.id) {
        InlinePlayback.current.value = null
        onOpenInYouTube()
    }
}
