package social.hop.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.R
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** A true one-pixel hairline. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = HopTheme.colors.hairline) {
    val px = with(LocalDensity.current) { 1f.toDp() }
    Box(modifier.fillMaxWidth().height(px).background(color))
}

@Composable
fun VerticalHairline(modifier: Modifier = Modifier, color: Color = HopTheme.colors.hairline) {
    val px = with(LocalDensity.current) { 1f.toDp() }
    Box(modifier.width(px).background(color))
}

/** Hop's mark: ink "h" with the persimmon dot. */
@Composable
fun HopMark(modifier: Modifier = Modifier, size: Dp = 24.dp, ink: Color = HopTheme.colors.text, dot: Color = HopTheme.colors.accent) {
    Box(modifier.size(size)) {
        Image(
            painter = painterResource(R.drawable.hop_mark),
            contentDescription = "Hop",
            colorFilter = ColorFilter.tint(ink),
            modifier = Modifier.size(size),
        )
        // The dot sits at (18, 20) r 2.2 in the drawable's 24-unit grid.
        Canvas(Modifier.size(size)) {
            val u = this.size.width / 24f
            drawCircle(dot, radius = 2.25f * u, center = Offset(18f * u, 20f * u))
        }
    }
}

@Composable
fun HopWordmark(modifier: Modifier = Modifier, height: Dp = 20.dp, ink: Color = HopTheme.colors.text) {
    Image(
        painter = painterResource(R.drawable.hop_wordmark),
        contentDescription = "Hop",
        colorFilter = ColorFilter.tint(ink),
        modifier = modifier.height(height),
    )
}

enum class ButtonStyle { Accent, Ink, Outline, Quiet }

/** Pill button. Pressed state is a crisp scale, never a shadow. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: ButtonStyle = ButtonStyle.Ink,
    enabled: Boolean = true,
    small: Boolean = false,
    leading: ImageVector? = null,
) {
    val c = HopTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && !HopTheme.reducedMotion) 0.97f else 1f, label = "press")
    val filled = style == ButtonStyle.Accent || style == ButtonStyle.Ink
    val (bg, fg, border) = when {
        // Disabled filled buttons settle into a quiet surface rather than a faded accent.
        !enabled && filled -> Triple(c.raised, c.tertiary, Color.Transparent)
        style == ButtonStyle.Accent -> Triple(c.accent, c.onAccent, Color.Transparent)
        style == ButtonStyle.Ink -> Triple(c.text, c.background, Color.Transparent)
        style == ButtonStyle.Outline -> Triple(Color.Transparent, c.text, c.hairline)
        else -> Triple(c.raised, c.text, Color.Transparent)
    }
    val bgAnimated by animateColorAsState(bg, label = "bg")
    val fgAnimated by animateColorAsState(if (enabled || filled) fg else fg.copy(alpha = 0.6f), label = "fg")
    val height = if (small) 32.dp else 44.dp
    Row(
        modifier
            .scale(scale)
            .heightIn(min = height)
            .clip(CircleShape)
            .background(bgAnimated)
            .border(1.dp, if (style == ButtonStyle.Outline) border else Color.Transparent, CircleShape)
            .clickable(interaction, ripple(bounded = true), enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (small) 14.dp else 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leading != null) {
            Icon(leading, null, Modifier.size(if (small) 16.dp else 18.dp), tint = fgAnimated)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = HopTheme.type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            color = fgAnimated,
            maxLines = 1,
        )
    }
}

@Composable
fun FollowButton(
    following: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = true,
    followsYou: Boolean = false,
    /** Their name, for the "Remove … as a friend?" confirm. */
    name: String = "them",
    declined: Boolean = false,
) = FriendButton(social.hop.data.FriendRules.state(following, followsYou, declined), name, onClick, modifier, small)

/**
 * Add friend / Requested / Accept / Friends (0.6: a friend is a mutual follow). [onClick] follows or
 * unfollows; removing a friend or cancelling a request asks first.
 */
@Composable
fun FriendButton(
    state: social.hop.data.FriendState,
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = true,
) {
    var confirm by remember { mutableStateOf(false) }
    val c = HopTheme.colors
    PillButton(
        text = social.hop.data.FriendRules.label(state),
        onClick = { if (social.hop.data.FriendRules.confirm(state, name) != null) confirm = true else onClick() },
        modifier = modifier,
        style = when (state) {
            social.hop.data.FriendState.Friends, social.hop.data.FriendState.Requested -> ButtonStyle.Outline
            else -> ButtonStyle.Ink
        },
        small = small,
    )
    val question = social.hop.data.FriendRules.confirm(state, name)
    if (confirm && question != null) {
        val removing = state == social.hop.data.FriendState.Friends
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = c.surface,
            title = { Text(question, style = HopTheme.type.title, color = c.text) },
            text = {
                Text(
                    if (removing) "You'll stop seeing their posts in Friends. They aren't told, but they'll see you as a friend request again."
                    else "They won't see your request any more.",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = false; onClick() }, modifier = Modifier.testTag("friend-confirm")) {
                    Text(if (removing) "Remove" else "Cancel request", color = c.danger, style = HopTheme.type.label)
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text("Keep", color = c.text, style = HopTheme.type.label) }
            },
        )
    }
}

/** Icon button with a generous 44dp target and a quiet circular ripple. */
@Composable
fun HopIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = HopTheme.colors.text,
    size: Dp = 22.dp,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(44.dp)
            .clickable(
                remember { MutableInteractionSource() },
                ripple(bounded = false, radius = 20.dp),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, Modifier.size(size), tint = if (enabled) tint else tint.copy(alpha = 0.4f))
    }
}

/**
 * Top bar: status-bar aware, title left-aligned (or centred), hairline when the
 * content underneath has scrolled.
 */
@Composable
fun HopTopBar(
    title: String? = null,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    showDivider: Boolean = true,
    centered: Boolean = false,
    titleContent: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Desktop paints its bars blue: the bar's content sees the bar as its page.
    val c = HopTheme.colors.onBarColors()
    androidx.compose.runtime.CompositionLocalProvider(
        social.hop.ui.theme.LocalHopColors provides c,
        androidx.compose.material3.LocalContentColor provides c.text,
    ) {
    Column(modifier.fillMaxWidth().background(c.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Box(Modifier.fillMaxWidth().height(52.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp).align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) {
                    HopIconButton(HopIcons.Back, "Back", onBack)
                } else {
                    // 4 + 8 + the title's 4: the title lines up with the 16 dp page gutter.
                    Spacer(Modifier.width(Space.s))
                }
                Box(Modifier.weight(1f), contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart) {
                    if (centered) {
                        // Centred titles sit over the whole bar (below), not in the space the buttons leave.
                    } else if (titleContent != null) {
                        titleContent()
                    } else if (title != null) {
                        Text(
                            title,
                            style = HopTheme.type.barTitle,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
                actions()
                Spacer(Modifier.width(4.dp))
            }
            if (centered) {
                Box(Modifier.align(Alignment.Center)) {
                    if (titleContent != null) {
                        titleContent()
                    } else if (title != null) {
                        Text(
                            title,
                            style = HopTheme.type.barTitle,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (showDivider) Hairline()
    }
    }
}

/** Tabs: text labels, the active one in ink with a short ink rule underneath. */
@Composable
fun HopTabs(
    tabs: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** Optional test tag for each tab, in order. */
    tags: List<String>? = null,
    /** chat: an unread count per tab (a badge after the label; 0 shows none). */
    counts: List<Int>? = null,
) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().background(c.background)) {
        Row(Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { i, label ->
                val active = i == selected
                val color by animateColorAsState(if (active) c.text else c.secondary, label = "tab")
                val rule by animateFloatAsState(if (active) 1f else 0f, label = "rule")
                Box(
                    Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(i) }
                        .then(tags?.getOrNull(i)?.let { Modifier.testTag(it) } ?: Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            label,
                            style = HopTheme.type.label.copy(fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium),
                            color = color,
                        )
                        val n = counts?.getOrNull(i) ?: 0
                        if (counts != null) {
                            CountBadge(n, Modifier.padding(start = if (n > 0) 6.dp else 0.dp), minSize = 16.dp, tag = tags?.getOrNull(i)?.let { "$it-count" })
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .width(28.dp)
                            .height(2.dp)
                            .scale(scaleX = rule, scaleY = 1f)
                            .background(c.text, RoundedCornerShape(1.dp)),
                    )
                }
            }
        }
        Hairline()
    }
}

/** Calm, centred empty state: a small figure, a headline and one sentence. */
@Composable
fun EmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    figure: @Composable BoxScope.() -> Unit = { NodesFigure() },
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(width = 120.dp, height = 48.dp), contentAlignment = Alignment.Center, content = figure)
        Spacer(Modifier.height(Space.xl))
        Text(title, style = HopTheme.type.title, color = HopTheme.colors.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(body, style = HopTheme.type.callout, color = HopTheme.colors.secondary, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(Space.xl))
            PillButton(action, onAction, style = ButtonStyle.Ink)
        }
    }
}

@Composable
fun ErrorState(message: String, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    EmptyState(
        title = "Couldn't load this",
        body = message,
        modifier = modifier,
        action = if (onRetry != null) "Try again" else null,
        onAction = onRetry,
        figure = { NodesFigure(broken = true) },
    )
}

/** Three nodes joined by arcs: the Hop motif, static. With [broken] the second link is missing. */
@Composable
fun NodesFigure(modifier: Modifier = Modifier, broken: Boolean = false) {
    val c = HopTheme.colors
    Canvas(modifier.size(width = 120.dp, height = 40.dp)) {
        val y = size.height * 0.78f
        val xs = listOf(size.width * 0.1f, size.width * 0.5f, size.width * 0.9f)
        val r = 4.dp.toPx()
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 4.dp.toPx())))
        for (i in 0 until 2) {
            if (broken && i == 1) continue
            val a = xs[i]
            val b = xs[i + 1]
            drawArc(
                c.tertiary, 180f, 180f, false,
                topLeft = Offset(a, y - (b - a) / 2f * 0.9f), size = androidx.compose.ui.geometry.Size(b - a, (b - a) * 0.9f), style = stroke,
            )
        }
        drawCircle(c.text, r, Offset(xs[0], y))
        drawCircle(c.tertiary, r, Offset(xs[1], y))
        drawCircle(if (broken) c.hairline else c.accent, r, Offset(xs[2], y))
    }
}

/** Unread marker. Accent, 8dp. */
@Composable
fun UnreadDot(modifier: Modifier = Modifier, size: Dp = 8.dp) {
    Box(modifier.size(size).background(HopTheme.colors.accent, CircleShape))
}

val PagePadding = PaddingValues(horizontal = Space.page)
