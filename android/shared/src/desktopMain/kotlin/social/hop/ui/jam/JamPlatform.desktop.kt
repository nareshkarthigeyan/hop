package social.hop.ui.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.jam.DesktopJamEngine
import social.hop.jam.JamClock
import social.hop.jam.JamManager
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

/** The player's own volume (0..100), for this computer only: nobody else in the Jam hears a change. */
actual class JamVolume internal constructor() {
    actual val max: Int = 100
    actual val adjustable: Boolean = true
    private var current by mutableIntStateOf(saved)
    actual val level: Int get() = current
    actual val fraction: Float get() = current / 100f

    actual fun refresh() {
        current = saved
    }

    actual fun set(fraction: Float) {
        val to = (fraction.coerceIn(0f, 1f) * 100).toInt()
        current = to
        saved = to
        social.hop.jam.JamPlayback.player.value?.setVolume(to)
    }

    private companion object {
        @Volatile var saved = 100
    }
}

@Composable
actual fun rememberJamVolume(): JamVolume = remember { JamVolume() }

@Composable
internal actual fun ZenSystemBars(on: Boolean) {}

@Composable
internal actual fun JamFullscreenRotation(m: JamManager, eligible: Boolean, pip: Boolean) {}

@Composable
internal actual fun JamPlayerHost(player: JamPlayer?) {
    DisposableEffect(player) {
        player?.attach()
        onDispose {}
    }
}

@Composable
internal actual fun imeVisible(): Boolean = false

@Composable
internal actual fun windowWidthDp(): Int {
    val px = LocalWindowInfo.current.containerSize.width
    return (px / LocalDensity.current.density).toInt()
}

/**
 * The video player getting ready on this computer (a download the first time), or why it
 * can't: with "Open in browser" at the room's place in the song, so nobody waits.
 */
@Composable
internal actual fun JamEngineNotice(videoId: String?, modifier: Modifier) {
    val status by DesktopJamEngine.status.collectAsStateWithLifecycle()
    JamEngineNoticeView(status, videoId, modifier)
}

@Composable
internal fun JamEngineNoticeView(status: DesktopJamEngine.Status, videoId: String?, modifier: Modifier) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val line = when (status) {
        is DesktopJamEngine.Status.Downloading -> "Getting the video player for this computer · ${status.percent}%"
        DesktopJamEngine.Status.Locating, DesktopJamEngine.Status.Preparing -> "Getting the video player ready…"
        DesktopJamEngine.Status.RestartNeeded -> "Restart Hop to finish setting up the video player."
        is DesktopJamEngine.Status.Failed -> "The video can't play in Hop on this computer."
        else -> return
    }
    Column(
        modifier.padding(12.dp).widthIn(max = 420.dp).fillMaxWidth()
            .background(c.stage.copy(alpha = 0.86f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("jam-engine-notice"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(line, style = HopTheme.type.callout, color = c.onStage, textAlign = TextAlign.Center)
        if (status is DesktopJamEngine.Status.Downloading) {
            LinearProgressIndicator(
                progress = { status.percent / 100f },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = c.accent,
                trackColor = c.onStage.copy(alpha = 0.2f),
            )
        }
        if (videoId != null && social.hop.jam.JamLinks.isVideoId(videoId)) {
            Spacer(Modifier.height(2.dp))
            val open = {
                val j = container.jam.jam.value
                val t = j?.currentTrack
                val at = if (j != null && t != null && t.videoId == videoId) {
                    JamClock.expected(j.positionMs, j.atMs, j.playing, System.currentTimeMillis(), t.durationMs) / 1000
                } else {
                    0
                }
                runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI("https://youtu.be/$videoId" + if (at > 0) "?t=$at" else "")) }
                Unit
            }
            // On the stage's dark, in both themes.
            Text(
                "Open in browser",
                style = HopTheme.type.callout.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = c.onStage,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .border(1.dp, c.onStage.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .clickable(onClick = open)
                    .padding(horizontal = 16.dp, vertical = 7.dp)
                    .testTag("jam-open-in-browser"),
            )
        }
    }
}
