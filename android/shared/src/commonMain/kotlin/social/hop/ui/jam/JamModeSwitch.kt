package social.hop.ui.jam

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.jam.JamManager
import social.hop.jam.JamMode
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/**
 * Video or audio: a two-option pill, always in reach (the Jam screen's header and Zen). The
 * picked side is filled ink, the other muted. Switching keeps the title and controls where
 * they are (the stage slot is shared) and ticks.
 */
@Composable
internal fun JamModeSwitch(m: JamManager, modifier: Modifier = Modifier, onDark: Boolean = false, iconsOnly: Boolean = false) {
    val mode by m.mode.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    val ink = if (onDark) HopTheme.colors.onStage else c.text
    val track = if (onDark) HopTheme.colors.onStage.copy(alpha = 0.12f) else c.text.copy(alpha = 0.06f)
    Row(
        modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(track)
            .padding(2.dp)
            .selectableGroup()
            .testTag("jam-mode-switch"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (option in listOf(JamMode.Video, JamMode.Music)) {
            val selected = mode == option
            val fill by animateColorAsState(
                if (selected) ink else Color.Transparent,
                tween(if (HopTheme.reducedMotion) 0 else 160),
                label = "jam-mode-fill",
            )
            val content = when {
                selected && onDark -> HopTheme.colors.stage
                selected -> c.background
                onDark -> HopTheme.colors.onStage.copy(alpha = 0.6f)
                else -> c.secondary
            }
            val (icon, label, said) = when (option) {
                JamMode.Video -> Triple(HopIcons.Video, "Video", "Video mode")
                JamMode.Music -> Triple(HopIcons.Note, "Audio", "Audio mode")
            }
            Segment(icon, label.takeUnless { iconsOnly }, fill, content, Modifier
                .clip(CircleShape)
                .selectable(selected, role = Role.Tab) {
                    if (!selected) {
                        haptics.tick()
                        m.mode.value = option
                    }
                }
                .semantics { contentDescription = said }
                .testTag(if (option == JamMode.Video) "jam-mode-video" else "jam-mode-audio"))
        }
    }
}

@Composable
private fun Segment(icon: ImageVector, label: String?, fill: Color, content: Color, modifier: Modifier) {
    Row(
        modifier.background(fill, CircleShape).height(28.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(14.dp), tint = content)
        if (label != null) {
            Spacer(Modifier.width(4.dp))
            Text(label, style = HopTheme.type.caption, color = content, maxLines = 1)
        }
    }
}
