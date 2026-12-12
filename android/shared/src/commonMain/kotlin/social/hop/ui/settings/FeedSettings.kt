package social.hop.ui.settings

import social.hop.platform.DeviceWords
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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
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

/** Settings → Appearance: the theme (a grid of live previews) and light, dark or system. */
@Composable
fun AppearanceSettings() {
    val container = LocalAppContainer.current
    val local by container.feedLocal.state.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    // What the mode asks for; a fixed-mode palette overrides it but the choice is kept.
    val wantDark = local.themeMode.isDark(systemDark)
    val pick: (HopPalette) -> Unit = { haptics.select(); container.feedLocal.setPalette(it) }

    SettingsHeader("Theme", first = true)
    ThemeGrid(local.palette, wantDark, pick)
    SurpriseMe(local.palette, pick)

    SettingsHeader("Light or dark")
    val fixed = local.palette.fixedDark
    ModeSwitch(local.themeMode, enabled = fixed == null) { haptics.select(); container.feedLocal.setThemeMode(it) }
    SettingsFootnote(
        modeNote(local.palette) ?: "System follows ${DeviceWords.yourDevice}'s light or dark setting.",
        Modifier.padding(top = Space.s).testTag("theme-mode-note"),
    )

    social.hop.ui.messages.ChatWallpaperSettings() // chat: default wallpaper
}

/** Why light or dark can't be chosen with [palette], or null when it can. */
internal fun modeNote(palette: HopPalette): String? = when (palette.fixedDark) {
    true -> "${palette.title} only comes in dark. Your choice here comes back with other themes."
    false -> "${palette.title} only comes in light. Your choice here comes back with other themes."
    null -> null
}

/** "3 posts", "1 post", or [none] for an empty list. */
internal fun count(n: Int, noun: String, none: String) = when (n) {
    0 -> none
    1 -> "1 $noun"
    else -> "$n ${noun}s"
}

/** System / Light / Dark as one segmented control; greyed out for a fixed-mode theme. */
@Composable
internal fun ModeSwitch(mode: ThemeMode, enabled: Boolean, onPick: (ThemeMode) -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .padding(horizontal = Space.page)
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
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
                    .clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.RadioButton) { onPick(m) }
                    .semantics { selected = on; if (!enabled) disabled() }
                    .testTag("theme-${m.name}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(m.title, style = HopTheme.type.label.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = if (on) c.text else c.secondary)
            }
        }
    }
}

/** Two columns of theme cards, each a live preview in that theme's own colours. */
@Composable
internal fun ThemeGrid(current: HopPalette, wantDark: Boolean, onPick: (HopPalette) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.page).testTag("theme-grid"),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        HopPalette.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                row.forEach { p -> ThemeCard(p, p == current, wantDark, Modifier.weight(1f)) { onPick(p) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * One theme: a tiny post and a chat bubble drawn in [p]'s colours (in the mode the app would
 * use with it), its name, and which modes it has. A ring and a tick mark the current one.
 */
@Composable
internal fun ThemeCard(p: HopPalette, on: Boolean, wantDark: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = HopTheme.colors
    val t = p.colors(wantDark)
    val shape = RoundedCornerShape(16.dp)
    val ring by animateColorAsState(if (on) c.text else c.hairline, label = "ring")
    Column(
        modifier
            .clip(shape)
            .border(if (on) 2.dp else 1.dp, ring, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = on; contentDescription = "${p.title}, ${p.modes.lowercase()}" }
            .testTag("palette-${p.name}"),
    ) {
        // The preview: the theme's page with its bar, a post and my bubble.
        Column(
            Modifier
                .fillMaxWidth()
                .background(t.background)
                .clearAndSetSemantics {},
        ) {
            Box(Modifier.fillMaxWidth().height(10.dp).background(t.bar))
            Row(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(16.dp).border(1.5.dp, t.accent, CircleShape).padding(2.5.dp).background(t.text.copy(alpha = 0.85f), CircleShape))
                Spacer(Modifier.width(5.dp))
                Text(
                    "Maya",
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 13.sp),
                    color = t.text,
                    maxLines = 1,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    "2m",
                    style = (if (t.monoMeta) HopTheme.type.caption.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) else HopTheme.type.caption).copy(fontSize = 11.sp, lineHeight = 13.sp),
                    color = t.secondary,
                    maxLines = 1,
                )
            }
            Column(Modifier.padding(start = 29.dp, end = 10.dp, top = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(t.text.copy(alpha = 0.7f), CircleShape))
                Box(Modifier.fillMaxWidth(0.6f).height(4.dp).background(t.text.copy(alpha = 0.7f), CircleShape))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(t.accent, CircleShape))
                    Box(Modifier.width(12.dp).height(3.dp).background(t.secondary, CircleShape))
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp)) {
                Text(
                    "See you at 8",
                    style = HopTheme.type.caption.copy(fontSize = 11.sp, lineHeight = 13.sp),
                    color = t.onBubbleMine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .background(t.bubbleMine, RoundedCornerShape(10.dp, 10.dp, 3.dp, 10.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.title, style = HopTheme.type.label.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(p.modes, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (on) Icon(social.hop.ui.components.HopIcons.Check, null, Modifier.size(18.dp), tint = c.text)
        }
    }
}

/** A random theme other than the current one. */
@Composable
internal fun SurpriseMe(current: HopPalette, onPick: (HopPalette) -> Unit) {
    val c = HopTheme.colors
    Text(
        "Surprise me",
        style = HopTheme.type.label,
        color = c.accentText,
        modifier = Modifier
            .padding(horizontal = Space.page - 8.dp, vertical = Space.s)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button) { onPick(HopPalette.entries.filter { it != current }.random()) }
            .padding(8.dp)
            .testTag("theme-surprise"),
    )
}
