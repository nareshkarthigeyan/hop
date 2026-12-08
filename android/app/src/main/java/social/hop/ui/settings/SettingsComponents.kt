package social.hop.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import social.hop.ui.LocalNavigator
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.UnreadDot
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/*
 * The building blocks every Settings screen is made of. One row height, one set of paddings
 * (Space.page sideways, Space.m vertically), hairlines between groups, never shadows.
 * Title: headline in ink. Subtitle: callout in secondary. Section headers: small caps caption.
 */

private val RowPadding = Modifier.padding(horizontal = Space.page, vertical = Space.m)
private val MinRow = 56.dp

/** A Settings sub-screen: top bar with back, then a scrolling column. */
@Composable
fun SettingsPage(title: String, tag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).then(if (tag != null) Modifier.testTag(tag) else Modifier)) {
        HopTopBar(title, onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            content()
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

/** A group header. [first]: the first group on a screen has no hairline above it. */
@Composable
fun SettingsHeader(title: String, first: Boolean = false) {
    if (!first) {
        Spacer(Modifier.height(Space.l))
        Hairline()
    }
    Text(
        title.uppercase(),
        style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold, letterSpacing = TextUnit(0.06f, TextUnitType.Em)),
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = if (first) Space.l else Space.xl, bottom = Space.s),
    )
}

/** A gap and a hairline between groups that have no header (the top-level list). */
@Composable
fun SettingsGroupGap() {
    Spacer(Modifier.height(Space.s))
    Hairline()
    Spacer(Modifier.height(Space.s))
}

/** Explanatory text under or between rows. */
@Composable
fun SettingsFootnote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = HopTheme.type.callout,
        color = HopTheme.colors.secondary,
        modifier = modifier.padding(horizontal = Space.page, vertical = Space.xs),
    )
}

@Composable
private fun TitleBlock(title: String, subtitle: String?, modifier: Modifier, titleColor: Color = HopTheme.colors.text) {
    Column(modifier) {
        Text(title, style = HopTheme.type.headline, color = titleColor)
        if (subtitle != null) Text(subtitle, style = HopTheme.type.callout, color = HopTheme.colors.secondary, modifier = Modifier.padding(top = Space.xxs))
    }
}

@Composable
private fun LeadingIcon(icon: ImageVector?, tint: Color = HopTheme.colors.text) {
    if (icon == null) return
    Icon(icon, null, Modifier.size(22.dp), tint = tint)
    Spacer(Modifier.width(Space.l))
}

/** Opens a screen: optional icon, title, optional subtitle and value, a chevron. [dot]: an accent marker (an update waiting). */
@Composable
fun SettingsNavRow(
    title: String,
    subtitle: String? = null,
    tag: String,
    icon: ImageVector? = null,
    value: String? = null,
    dot: Boolean = false,
    onClick: () -> Unit,
) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinRow)
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .then(RowPadding)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LeadingIcon(icon)
        TitleBlock(title, subtitle, Modifier.weight(1f))
        if (dot) {
            Spacer(Modifier.width(Space.s))
            UnreadDot(size = 7.dp)
        }
        if (value != null) {
            Spacer(Modifier.width(Space.s))
            Text(value, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary, maxLines = 1)
        }
        Spacer(Modifier.width(Space.s))
        Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

/** The 0.4 name for [SettingsNavRow], kept for rows added from other packages (ui/call). */
@Composable
internal fun NavRow(title: String, detail: String, tag: String, onClick: () -> Unit) =
    SettingsNavRow(title, detail, tag = tag, onClick = onClick)

/** Switch colours for every Settings switch: accent when on, quiet when off. */
@Composable
fun settingsSwitchColors(): SwitchColors {
    val c = HopTheme.colors
    return SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary)
}

/** A setting that is on or off. The whole row toggles it; [tag] goes on the switch. */
@Composable
fun SettingsSwitchRow(title: String, subtitle: String?, checked: Boolean, tag: String?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinRow)
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Switch) { onChange(!checked) }
            .then(RowPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleBlock(title, subtitle, Modifier.weight(1f))
        Spacer(Modifier.width(Space.m))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = settingsSwitchColors(),
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }
}

/** One option of a radio list. */
@Composable
fun SettingsChoiceRow(title: String, subtitle: String?, selected: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .then(RowPadding)
            .testTag(tag),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = Space.xxs)
                .size(20.dp)
                .border(if (selected) 6.dp else 1.5.dp, if (selected) c.accent else c.tertiary, CircleShape),
        )
        Spacer(Modifier.width(Space.m))
        TitleBlock(title, subtitle, Modifier.weight(1f))
    }
}

/** A row with its own control on the right (a permission button, a status). */
@Composable
fun SettingsActionRow(title: String, subtitle: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = MinRow).then(RowPadding).then(modifier), verticalAlignment = Alignment.CenterVertically) {
        TitleBlock(title, subtitle, Modifier.weight(1f))
        Spacer(Modifier.width(Space.m))
        trailing()
    }
}

/** A label and its value, for read-only facts. [mono]: long ids, shown in full on their own line. */
@Composable
fun SettingsValueRow(label: String, value: String, dot: Color? = null, mono: Boolean = false, tag: String? = null, onClick: (() -> Unit)? = null) {
    val c = HopTheme.colors
    val base = Modifier
        .fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick) else Modifier)
        .padding(horizontal = Space.page, vertical = 10.dp)
        .then(if (tag != null) Modifier.testTag(tag) else Modifier)
    if (mono) {
        Column(base) {
            Text(label, style = HopTheme.type.callout, color = c.secondary)
            Text(value, style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace), color = c.text, modifier = Modifier.padding(top = Space.xs))
        }
        return
    }
    Row(base, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(1f))
        if (dot != null) {
            Box(Modifier.size(7.dp).background(dot, CircleShape))
            Spacer(Modifier.width(6.dp))
        }
        Text(value, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An action that removes or resets something. Danger-coloured title, no chevron. */
@Composable
fun SettingsDestructiveRow(title: String, subtitle: String? = null, tag: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MinRow)
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button, onClick = onClick)
            .then(RowPadding)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TitleBlock(title, subtitle, Modifier.weight(1f), titleColor = HopTheme.colors.danger)
    }
}

/** "Allowed" / "On" with a check, for permissions that are already granted. */
@Composable
fun SettingsStatus(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.Check, null, Modifier.size(16.dp), tint = HopTheme.colors.text)
        Spacer(Modifier.width(Space.xs))
        Text(text, style = HopTheme.type.label, color = HopTheme.colors.text)
    }
}

/**
 * A warning that must be read: an accent rule and icon, ink text. Used wherever the backup
 * words can be seen or copied. The accent stays a shape (border, icon), never a fill or text.
 */
@Composable
fun SettingsWarningCard(title: String, body: String, modifier: Modifier = Modifier, icon: ImageVector = HopIcons.Key) {
    val c = HopTheme.colors
    Row(
        modifier
            .padding(horizontal = Space.page, vertical = Space.s)
            .fillMaxWidth()
            .border(1.5.dp, c.accent, RoundedCornerShape(14.dp))
            .padding(Space.l),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(32.dp).border(1.5.dp, c.accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp), tint = c.accent)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(body, style = HopTheme.type.callout, color = c.text, modifier = Modifier.padding(top = Space.xs))
        }
    }
}
