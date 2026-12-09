package social.hop.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

private class Beat(val title: String, val lines: List<String>)

private val beats = listOf(
    Beat(
        "Every post is signed",
        listOf(
            "Each post is signed with your key and linked to the one before it.",
            "That makes it lasting. Deleting hides a post, but copies stay on the phones that already carry it.",
        ),
    ),
    Beat(
        "Posts travel two hops",
        listOf(
            "Your posts go to the people who follow you, and on to the people who follow them.",
            "Write as if they're all in the room.",
        ),
    ),
    Beat(
        "Be good to each other",
        listOf(
            "Be kind, and disagree well.",
            "No abuse, and nothing you wouldn't want kept.",
            "Private messages stay sealed between the two of you.",
        ),
    ),
)

/**
 * How Hop works, as three calm beats: posts are signed and chained, they travel
 * two hops, and so we're good to each other. Shown once during onboarding and
 * any time from Settings.
 */
@Composable
fun Guidelines(onDone: () -> Unit, modifier: Modifier = Modifier, doneLabel: String = "Sounds good", seed: String = "") {
    val c = HopTheme.colors
    val pager = rememberPagerState { beats.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == beats.lastIndex
    Column(modifier.fillMaxSize().testTag("guidelines")) {
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { it }) { page ->
            val active = pager.currentPage == page
            BeatPage(page, beats[page], active, seed)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = Space.m), horizontalArrangement = Arrangement.Center) {
            repeat(beats.size) { i ->
                val on by animateFloatAsState(if (i == pager.currentPage) 1f else 0f, label = "dot")
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .size(width = (6 + 10 * on).dp, height = 6.dp)
                        .background(if (i == pager.currentPage) c.text else c.hairline, CircleShape),
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.l)) {
            PillButton(
                if (last) doneLabel else "Next",
                onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                style = if (last) ButtonStyle.Accent else ButtonStyle.Ink,
                modifier = Modifier.fillMaxWidth().testTag(if (last) "guidelines-done" else "guidelines-next"),
            )
        }
    }
}

@Composable
private fun BeatPage(index: Int, beat: Beat, active: Boolean, seed: String) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val t = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(active, reduced) {
        if (reduced) {
            t.snapTo(1f)
        } else if (active) {
            t.snapTo(0f)
            t.animateTo(1f, tween(2800, easing = LinearEasing))
        }
    }
    val text = rememberTextMeasurer()
    val hash = remember(seed) { "%" + (seed.removePrefix("@").take(4).ifEmpty { "k3x9" }) + "…" }
    Column(
        Modifier.fillMaxSize().padding(horizontal = Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = beat.title }
                    .testTag("guidelines-figure-$index"),
            ) {
                when (index) {
                    0 -> drawChain(t.value, c.text, c.secondary, c.tertiary, c.hairline, c.accent, c.background, hash, text, c.surface)
                    1 -> drawHops(t.value, c.text, c.secondary, c.hairline, c.accent, c.background)
                    else -> drawSettled(t.value, c.secondary, c.hairline, c.accent)
                }
            }
        }
        Spacer(Modifier.height(Space.xl))
        Text(beat.title, style = HopTheme.type.display, color = c.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.m))
        beat.lines.forEachIndexed { i, line ->
            // Lines arrive one after another, softly.
            val appear = if (reduced) 1f else ((t.value - 0.25f - i * 0.12f) / 0.25f).coerceIn(0f, 1f)
            Text(
                line,
                style = HopTheme.type.bodyLarge,
                color = c.secondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = Space.s)
                    .graphicsLayer { alpha = 0.15f + 0.85f * appear; translationY = (1f - appear) * 10f },
            )
        }
        // Keeps the block a little above centre, where the eye rests.
        Spacer(Modifier.height(48.dp))
    }
}

/** A calm spring: settles with a few percent of overshoot. */
private fun springEase(x: Float): Float {
    val k = x.coerceIn(0f, 1f)
    return 1f - exp(-7f * k) * cos(7f * k)
}

private fun phase(t: Float, start: Float, end: Float) = ((t - start) / (end - start)).coerceIn(0f, 1f)

/** Beat 1: a post writes itself, then snaps onto the end of a chain; its hash fades in. */
private fun DrawScope.drawChain(
    t: Float, ink: Color, secondary: Color, tertiary: Color, hairline: Color, accent: Color, bg: Color,
    hash: String, measurer: TextMeasurer, surface: Color,
) {
    val cardW = 78.dp.toPx()
    val cardH = 60.dp.toPx()
    val gap = 34.dp.toPx()
    val total = cardW * 3 + gap * 2
    val x0 = (size.width - total) / 2f
    val y = size.height / 2f - cardH / 2f
    val radius = CornerRadius(10.dp.toPx())
    val stroke = 1.dp.toPx()

    fun card(left: Float, top: Float, lines: Float, mine: Boolean, alpha: Float) {
        drawRoundRect(surface.copy(alpha = alpha), Offset(left, top), Size(cardW, cardH), radius)
        drawRoundRect((if (mine) ink else hairline).copy(alpha = alpha * if (mine) 0.6f else 1f), Offset(left, top), Size(cardW, cardH), radius, style = Stroke(stroke))
        val pad = 10.dp.toPx()
        val lineH = 3.dp.toPx()
        val widths = listOf(0.8f, 0.62f, 0.7f)
        widths.forEachIndexed { i, w ->
            val p = ((lines * 3f) - i).coerceIn(0f, 1f)
            if (p > 0f) {
                val ly = top + pad + 6.dp.toPx() + i * 9.dp.toPx()
                drawLine((if (mine) ink else tertiary).copy(alpha = alpha), Offset(left + pad, ly), Offset(left + pad + (cardW - 2 * pad) * w * p, ly), lineH, StrokeCap.Round)
            }
        }
        if (mine) drawCircle(accent.copy(alpha = alpha), 3.dp.toPx(), Offset(left + cardW - pad, top + pad))
    }

    fun link(from: Float, to: Float, p: Float, color: Color) {
        if (p <= 0f) return
        val cy = size.height / 2f
        val end = from + (to - from) * p
        drawLine(color, Offset(from, cy), Offset(end, cy), 1.5.dp.toPx(), StrokeCap.Round)
        drawCircle(color, 2.5.dp.toPx(), Offset(from, cy))
        if (p >= 1f) drawCircle(color, 2.5.dp.toPx(), Offset(to, cy))
    }

    // The two earlier posts, already chained.
    card(x0, y, 1f, false, 1f)
    link(x0 + cardW, x0 + cardW + gap, 1f, hairline)
    card(x0 + cardW + gap, y, 1f, false, 1f)

    // The new one writes itself up and to the right, then springs into place.
    val write = phase(t, 0.05f, 0.4f)
    val snap = springEase(phase(t, 0.42f, 0.8f))
    val restX = x0 + 2 * (cardW + gap)
    val startX = restX + 14.dp.toPx()
    val startY = y - 34.dp.toPx()
    val cx = startX + (restX - startX) * snap
    val cy = startY + (y - startY) * snap
    card(cx, cy, write, true, phase(t, 0f, 0.12f))
    link(x0 + 2 * cardW + gap, restX, phase(t, 0.62f, 0.78f), ink.copy(alpha = 0.7f))

    // Its hash, the link the next post will point back to.
    val hashAlpha = phase(t, 0.75f, 1f)
    if (hashAlpha > 0f) {
        val style = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = secondary.copy(alpha = hashAlpha), fontFeatureSettings = "tnum")
        val layout = measurer.measure(hash, style)
        drawText(layout, topLeft = Offset(restX + cardW / 2f - layout.size.width / 2f, y + cardH + 10.dp.toPx() + (1 - hashAlpha) * 6.dp.toPx()))
    }
    // Earlier hashes, quiet.
    val small = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = tertiary)
    listOf("%a71c…", "%q2fe…").forEachIndexed { i, h ->
        val layout = measurer.measure(h, small)
        drawText(layout, topLeft = Offset(x0 + i * (cardW + gap) + cardW / 2f - layout.size.width / 2f, y + cardH + 10.dp.toPx()))
    }
}

private val ring1 = 6
private val ring2 = 12

/** Beat 2: your post hops in an arc to a friend, then on to their friends. */
private fun DrawScope.drawHops(t: Float, ink: Color, secondary: Color, hairline: Color, accent: Color, bg: Color) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val r1 = size.minDimension * 0.24f
    val r2 = size.minDimension * 0.44f
    val ringsIn = phase(t, 0f, 0.2f)
    val ring = Stroke(1.dp.toPx())
    drawCircle(hairline.copy(alpha = ringsIn), r2, center, style = ring)
    drawCircle(hairline.copy(alpha = ringsIn), r1, center, style = ring)

    fun at(r: Float, i: Int, n: Int, offset: Double) = Offset(
        center.x + r * cos(offset + i * 2 * PI / n).toFloat(),
        center.y + r * sin(offset + i * 2 * PI / n).toFloat(),
    )
    val friend = 4 // lower right
    val fofs = listOf(7, 9)
    val dot = 3.dp.toPx()
    val hop1 = phase(t, 0.2f, 0.5f)
    val hop2 = phase(t, 0.55f, 0.85f)
    for (i in 0 until ring1) {
        val lit = i == friend && hop1 >= 1f
        drawCircle(if (lit) ink else secondary.copy(alpha = ringsIn), if (lit) dot * 1.4f else dot, at(r1, i, ring1, -0.4))
    }
    for (i in 0 until ring2) {
        val lit = i in fofs && hop2 >= 1f
        drawCircle(if (lit) ink else hairline.copy(alpha = ringsIn), if (lit) dot * 1.2f else dot * 0.8f, at(r2, i, ring2, -0.2))
    }
    // You.
    drawCircle(ink, 9.dp.toPx(), center)
    drawCircle(bg, 3.dp.toPx(), center)

    fun hop(from: Offset, to: Offset, p: Float) {
        if (p <= 0f || p >= 1f) return
        val e = p * p * (3 - 2 * p)
        val mid = Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f - 40.dp.toPx())
        // Quadratic arc, with a faint dashed trail behind it.
        val path = Path().apply { moveTo(from.x, from.y); quadraticTo(mid.x, mid.y, to.x, to.y) }
        drawPath(path, hairline, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))))
        val x = (1 - e) * (1 - e) * from.x + 2 * (1 - e) * e * mid.x + e * e * to.x
        val y = (1 - e) * (1 - e) * from.y + 2 * (1 - e) * e * mid.y + e * e * to.y
        drawCircle(accent, 4.5.dp.toPx(), Offset(x, y))
    }
    val f = at(r1, friend, ring1, -0.4)
    hop(center, f, hop1)
    fofs.forEach { hop(f, at(r2, it, ring2, -0.2), hop2) }
    // Where the post rests: a small persimmon dot beside each phone it reached.
    if (hop1 >= 1f) drawCircle(accent, 2.5.dp.toPx(), f + Offset(7.dp.toPx(), -7.dp.toPx()))
    if (hop2 >= 1f) fofs.forEach { drawCircle(accent, 2.dp.toPx(), at(r2, it, ring2, -0.2) + Offset(6.dp.toPx(), -6.dp.toPx())) }
}

/** Beat 3: the rings widen and settle, quiet, behind the words. */
private fun DrawScope.drawSettled(t: Float, secondary: Color, hairline: Color, accent: Color) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val s = springEase(phase(t, 0f, 0.7f))
    val r1 = size.minDimension * (0.24f + 0.08f * s)
    val r2 = size.minDimension * (0.44f + 0.06f * s)
    val ring = Stroke(1.dp.toPx())
    drawCircle(hairline, r2, center, style = ring)
    drawCircle(hairline, r1, center, style = ring)
    drawCircle(hairline.copy(alpha = 0.6f), size.minDimension * 0.12f, center, style = ring)
    for (i in 0 until ring1) {
        val a = -0.4 + i * 2 * PI / ring1
        drawCircle(secondary.copy(alpha = 0.35f), 2.5.dp.toPx(), center + Offset(r1 * cos(a).toFloat(), r1 * sin(a).toFloat()))
    }
    for (i in 0 until ring2) {
        val a = -0.2 + i * 2 * PI / ring2
        drawCircle(hairline, 2.dp.toPx(), center + Offset(r2 * cos(a).toFloat(), r2 * sin(a).toFloat()))
    }
    drawCircle(accent.copy(alpha = 0.9f), 4.dp.toPx(), center)
}

private class Rule(val title: String, val line: String)

private val rules = listOf(
    Rule("Posts are signed and lasting", "Deleting hides a post, but copies can stay on phones that already have it."),
    Rule("They travel two hops", "To your friends, and on to their friends. Write as if they're all in the room."),
    Rule("Be good to each other", "Be kind and disagree well. Messages stay sealed between you."),
)

/**
 * How Hop works, in one short card: the last step of onboarding. The longer,
 * animated version ([Guidelines]) stays in Settings → How Hop works.
 */
@Composable
fun GuidelinesCard(onDone: () -> Unit, modifier: Modifier = Modifier, onMore: (() -> Unit)? = null) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().testTag("guidelines")) {
        Text("Three things to know", style = HopTheme.type.display, color = c.text, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(Space.s))
        Text("Hop has no company in the middle, so a few things work differently.", style = HopTheme.type.bodyLarge, color = c.secondary)
        Spacer(Modifier.height(Space.xl))
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, c.hairline, RoundedCornerShape(18.dp))
                .padding(vertical = Space.s),
        ) {
            rules.forEachIndexed { i, rule ->
                if (i > 0) social.hop.ui.components.Hairline(Modifier.padding(start = 56.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.l, vertical = Space.m)
                        .semantics(mergeDescendants = true) {},
                ) {
                    Box(Modifier.padding(top = 2.dp).size(24.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(24.dp)) { drawRuleMark(i, c.text, c.accent, c.hairline) }
                    }
                    Spacer(Modifier.width(Space.l))
                    Column(Modifier.weight(1f)) {
                        Text(rule.title, style = HopTheme.type.label, color = c.text)
                        Spacer(Modifier.height(2.dp))
                        Text(rule.line, style = HopTheme.type.callout, color = c.secondary)
                    }
                }
            }
        }
        if (onMore != null) {
            Spacer(Modifier.height(Space.m))
            Text(
                "More about how Hop works",
                style = HopTheme.type.label,
                color = c.secondary,
                modifier = Modifier
                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onMore)
                    .padding(vertical = Space.s)
                    .testTag("guidelines-more"),
            )
        }
    }
}

/** Tiny marks for the three rules: a chain link, two hops, a heart-ish pair of dots. */
private fun DrawScope.drawRuleMark(i: Int, ink: Color, accent: Color, hairline: Color) {
    val s = size.minDimension
    val stroke = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
    when (i) {
        0 -> {
            // Two linked squares: signed and chained.
            val w = s * 0.42f
            drawRoundRect(ink, Offset(s * 0.08f, s * 0.29f), Size(w, w), CornerRadius(s * 0.1f), style = stroke)
            drawRoundRect(ink, Offset(s * 0.5f, s * 0.29f), Size(w, w), CornerRadius(s * 0.1f), style = stroke)
            drawCircle(accent, s * 0.07f, Offset(s * 0.5f, s * 0.5f))
        }
        1 -> {
            val y = s * 0.78f
            val xs = listOf(s * 0.1f, s * 0.5f, s * 0.9f)
            for (k in 0 until 2) {
                val path = Path().apply {
                    moveTo(xs[k], y)
                    quadraticTo((xs[k] + xs[k + 1]) / 2f, y - s * 0.75f, xs[k + 1], y)
                }
                drawPath(path, hairline, style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round))
            }
            xs.forEachIndexed { k, x -> drawCircle(if (k == 2) accent else ink, s * 0.08f, Offset(x, y)) }
        }
        else -> {
            drawCircle(ink, s * 0.16f, Offset(s * 0.34f, s * 0.5f), style = stroke)
            drawCircle(ink, s * 0.16f, Offset(s * 0.66f, s * 0.5f), style = stroke)
            drawCircle(accent, s * 0.06f, Offset(s * 0.5f, s * 0.5f))
        }
    }
}
