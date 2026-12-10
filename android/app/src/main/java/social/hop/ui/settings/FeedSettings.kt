package social.hop.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.ui.theme.ThemeMode
import social.hop.util.rememberHaptics

/** Settings → Appearance: theme mode and palette (feed). */
@Composable
fun AppearanceSettings() {
    val container = LocalAppContainer.current
    val local by container.feedLocal.state.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()

    SettingsHeader("Theme", first = true)
    ModeSwitch(local.themeMode) { haptics.select(); container.feedLocal.setThemeMode(it) }
    SettingsFootnote("System follows your phone's light or dark setting.", Modifier.padding(top = Space.s))

    SettingsHeader("Colours")
    PaletteRow(local.palette) { haptics.select(); container.feedLocal.setPalette(it) }
    SettingsFootnote("Each palette has a light and a dark version.", Modifier.padding(top = Space.m))

    social.hop.ui.messages.ChatWallpaperSettings() // chat: default wallpaper
}

/** "3 posts", "1 post", or [none] for an empty list. */
internal fun count(n: Int, noun: String, none: String) = when (n) {
    0 -> none
    1 -> "1 $noun"
    else -> "$n ${noun}s"
}

/** System / Light / Dark as one segmented control. */
@Composable
private fun ModeSwitch(mode: ThemeMode, onPick: (ThemeMode) -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .padding(horizontal = Space.page)
            .fillMaxWidth()
            .clip(CircleShape)
            .background(c.raised)
            .padding(3.dp),
    ) {
        ThemeMode.entries.forEach { m ->
            val on = m == mode
            val bg by animateColorAsState(if (on) c.surface else c.raised, label = "mode")
            Box(
                Modifier
                    .weight(1f)
                    .height(36.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .then(if (on) Modifier.border(1.dp, c.hairline, CircleShape) else Modifier)
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.RadioButton) { onPick(m) }
                    .semantics { selected = on }
                    .testTag("theme-${m.name}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.title, style = HopTheme.type.label.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) c.text else c.secondary)
            }
        }
    }
}

/** One swatch per palette: its paper with its accent dot, in the current light or dark. */
@Composable
private fun PaletteRow(current: HopPalette, onPick: (HopPalette) -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.page),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        HopPalette.entries.forEach { p ->
            val colors = p.colors(c.isDark)
            val on = p == current
            Column(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(remember { MutableInteractionSource() }, null, role = Role.RadioButton) { onPick(p) }
                    .semantics { selected = on; contentDescription = "${p.title} colours" }
                    .padding(4.dp)
                    .testTag("palette-${p.name}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(52.dp)
                        .border(2.dp, if (on) c.text else androidx.compose.ui.graphics.Color.Transparent, CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(colors.background)
                        .border(1.dp, colors.hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(colors.text, CircleShape))
                        Box(Modifier.size(14.dp).background(colors.accent, CircleShape))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    p.title,
                    style = HopTheme.type.caption.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (on) c.text else c.secondary,
                )
            }
        }
    }
}
