package social.hop.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import social.hop.ui.avatar.AvatarOutline
import social.hop.ui.avatar.MascotAvatarSpec
import social.hop.ui.avatar.drawMascotAvatar
import social.hop.ui.theme.HopTheme
import kotlin.math.cos
import kotlin.math.sin

/**
 * Character ring for the composer. Fills clockwise; turns accent in the last 20
 * characters and shows the remaining count; past the limit the count goes negative
 * in the danger colour.
 */
@Composable
fun CharacterRing(count: Int, limit: Int, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val remaining = limit - count
    val near = remaining <= 20
    val over = remaining < 0
    val progress by animateFloatAsState((count.toFloat() / limit).coerceIn(0f, 1f), label = "ring")
    val ringColor by animateColorAsState(
        when {
            over -> c.danger
            near -> c.accent
            else -> c.text
        },
        label = "ringColor",
    )
    val size by animateFloatAsState(if (near) 30f else 22f, label = "ringSize")
    Box(
        modifier
            .size(32.dp)
            .semantics { contentDescription = "$remaining characters left" }
            .testTag("char-ring"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size.dp)) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(c.hairline, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            if (count > 0) {
                drawArc(ringColor, -90f, 360f * progress, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        if (near) {
            Text(
                remaining.toString(),
                style = HopTheme.type.numeric.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)),
                color = if (over) c.danger else c.secondary,
            )
        }
    }
}

/**
 * "1 hop" / "2 hops" pill: how far this person is from you in the follow graph. With [onClick]
 * it is a tappable chip ([label] replaces the text, and hop 0 is allowed for your own profile).
 */
@Composable
fun HopBadge(hop: Int?, modifier: Modifier = Modifier, label: String? = null, onClick: (() -> Unit)? = null) {
    if (hop == null || (hop == 0 && label == null)) return
    val c = HopTheme.colors
    Row(
        modifier
            .clip(CircleShape)
            .border(1.dp, c.hairline, CircleShape)
            .then(if (onClick != null) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick) else Modifier)
            .padding(start = 7.dp, end = 9.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Tiny node glyph: filled nodes up to the hop count.
        Canvas(Modifier.size(width = 22.dp, height = 8.dp)) {
            val r = 2.2.dp.toPx()
            val y = size.height / 2f
            val xs = floatArrayOf(r, size.width / 2f, size.width - r)
            drawLine(c.hairline, Offset(xs[0], y), Offset(xs[2], y), 1.dp.toPx())
            for (i in 0..2) {
                val color = when {
                    i == 0 -> c.text
                    i == hop -> c.accent
                    i < hop -> c.secondary
                    else -> c.hairline
                }
                drawCircle(color, r, Offset(xs[i], y))
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            label ?: if (hop == 1) "1 hop away" else "$hop hops away",
            style = HopTheme.type.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
            color = c.secondary,
        )
    }
}

/**
 * Reach: you at the centre, the people you follow on the first ring, their
 * friends on the second. [highlightHop] marks where someone else sits.
 */
@Composable
fun ReachDiagram(
    centerSeed: ByteArray,
    hop1: Int,
    hop2: Int,
    modifier: Modifier = Modifier,
    highlightHop: Int? = null,
    highlightSeed: ByteArray? = null,
    diagramSize: Dp = 112.dp,
    showLegend: Boolean = true,
    caption: String = "Your posts travel this far, phone to phone.",
) {
    val c = HopTheme.colors
    val centerSpec = remember(centerSeed.contentHashCode()) { MascotAvatarSpec.from(centerSeed) }
    val highlightSpec = remember(highlightSeed?.contentHashCode()) { highlightSeed?.let { MascotAvatarSpec.from(it) } }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            Modifier
                .size(diagramSize)
                .semantics { contentDescription = "Reach: $hop1 people one hop away, $hop2 two hops away" },
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val r1 = size.minDimension * 0.29f
            val r2 = size.minDimension * 0.46f
            val ring = Stroke(1.dp.toPx())
            drawCircle(c.hairline, r2, center, style = ring)
            drawCircle(c.hairline, r1, center, style = ring)
            val dotR = 2.dp.toPx()
            fun dots(n: Int, radius: Float, offset: Double, color: androidx.compose.ui.graphics.Color, skipTop: Boolean) {
                if (n <= 0) return
                for (i in 0 until n) {
                    val a = offset + i * (2 * Math.PI / n)
                    if (skipTop && kotlin.math.abs(((a % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI) - 1.5 * Math.PI) < 0.35) continue
                    drawCircle(color, dotR, Offset(center.x + radius * cos(a).toFloat(), center.y + radius * sin(a).toFloat()))
                }
            }
            dots(hop1.coerceAtMost(14), r1, 0.3, c.text, highlightHop == 1)
            dots(hop2.coerceAtMost(28), r2, 0.1, c.secondary, highlightHop == 2)
            // You.
            val a = size.minDimension * 0.26f
            translate(center.x - a / 2f, center.y - a / 2f) {
                val outline = AvatarOutline.createOutline(Size(a, a), layoutDirection, this)
                val path = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
                clipPath(path) {
                    drawIntoSized(a) { drawMascotAvatar(centerSpec) }
                }
            }
            if (highlightHop == 1 || highlightHop == 2) {
                val radius = if (highlightHop == 1) r1 else r2
                val p = Offset(center.x, center.y - radius)
                val hs = size.minDimension * 0.17f
                drawCircle(c.background, hs * 0.72f, p)
                if (highlightSpec != null) {
                    translate(p.x - hs / 2f, p.y - hs / 2f) {
                        val outline = AvatarOutline.createOutline(Size(hs, hs), layoutDirection, this)
                        val path = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
                        clipPath(path) { drawIntoSized(hs) { drawMascotAvatar(highlightSpec) } }
                    }
                } else {
                    drawCircle(c.accent, 4.dp.toPx(), p)
                }
            }
        }
        if (showLegend) {
            Spacer(Modifier.width(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LegendRow(dot = c.text, label = "1 hop", value = hop1)
                LegendRow(dot = c.secondary, label = "2 hops", value = hop2)
                Text(
                    caption,
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    modifier = Modifier.padding(top = 2.dp).width(170.dp),
                )
            }
        }
    }
}

@Composable
private fun LegendRow(dot: androidx.compose.ui.graphics.Color, label: String, value: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).background(dot, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(value.toString(), style = HopTheme.type.numeric.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = HopTheme.colors.text)
        Spacer(Modifier.width(6.dp))
        Text("at $label", style = HopTheme.type.caption, color = HopTheme.colors.secondary)
    }
    Spacer(Modifier.height(0.dp))
}

/** Runs [block] in a draw scope whose size is a square of side [side]. */
private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.drawIntoSized(
    side: Float,
    crossinline block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
) {
    val canvas = drawContext.canvas
    androidx.compose.ui.graphics.drawscope.CanvasDrawScope().draw(this, layoutDirection, canvas, Size(side, side)) { block() }
}
