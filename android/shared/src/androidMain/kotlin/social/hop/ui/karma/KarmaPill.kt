package social.hop.ui.karma

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.launch
import social.hop.data.model.FeedId
import social.hop.data.model.KarmaMath
import social.hop.data.model.KarmaTier
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

/*
 * Karma pills. Deliberate exception to "no gradients" in BRAND.md: each tier is a
 * small metallic chip (asked for by the owner), kept tiny and away from the accent.
 */

/** A tier's look: gradient stops (dark to light), its edge, and the ink on top. */
class TierStyle(val stops: List<Color>, val edge: Color, val ink: Color) {
    fun brush(width: Float, height: Float): Brush =
        Brush.linearGradient(stops, start = Offset(0f, height), end = Offset(width, 0f))
}

/** Fixed per tier, the same in light and dark: the chips are their own little surfaces. */
fun tierStyle(t: KarmaTier): TierStyle = when (t) {
    // Warm copper.
    KarmaTier.Bronze -> TierStyle(listOf(Color(0xFFA0552C), Color(0xFFD08B5B), Color(0xFFF1C49B)), Color(0xFF7A3E1E), Color(0xFF2A1206))
    // Cool silver.
    KarmaTier.Silver -> TierStyle(listOf(Color(0xFF9AA4AF), Color(0xFFD5DBE1), Color(0xFFF6F8FA)), Color(0xFF7D8792), Color(0xFF1C2229))
    KarmaTier.Gold -> TierStyle(listOf(Color(0xFFC08A12), Color(0xFFE9C65C), Color(0xFFFFF1B8)), Color(0xFF9A6C00), Color(0xFF332300))
    // Pale iridescent: pearl with a blush of pink, mint and lavender.
    KarmaTier.Platinum -> TierStyle(
        listOf(Color(0xFFCFD8E2), Color(0xFFF1E4F3), Color(0xFFDDF3EE), Color(0xFFE9E6FA)),
        Color(0xFF9AA6B4),
        Color(0xFF242A35),
    )
    // Icy blue to violet.
    KarmaTier.Diamond -> TierStyle(
        listOf(Color(0xFF4C7DF0), Color(0xFF8A7BF7), Color(0xFFA9DBFF), Color(0xFFE3F4FF)),
        Color(0xFF3A5CC4),
        Color(0xFF0A1233),
    )
}

/**
 * A slow light sweep across the chip, then a rest. One phase for every pill on screen
 * (they glint together); 0 = no sweep visible. Static under reduced motion.
 */
@Composable
fun rememberShimmer(periodMs: Int = 4_200): State<Float> {
    if (HopTheme.reducedMotion) return remember { mutableStateOf(-1f) }
    val t = rememberInfiniteTransition(label = "karma-shimmer")
    return t.animateFloat(
        initialValue = -1f,
        targetValue = -1f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = periodMs
                -1f at 0
                -1f at periodMs - 1_500
                2f at periodMs using LinearEasing
            },
            RepeatMode.Restart,
        ),
        label = "sweep",
    )
}

/** Draws the gradient and the sweep (phase from [rememberShimmer]: -1..2 across the width). */
fun Modifier.tierBackground(style: TierStyle, phase: State<Float>): Modifier = drawBehind {
    drawRect(style.brush(size.width, size.height))
    val p = phase.value
    if (p > -1f) {
        val band = size.height * 2.2f
        val x = p * size.width
        drawRect(
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0f), Color.White.copy(alpha = 0.6f), Color.White.copy(alpha = 0f)),
                start = Offset(x - band, size.height),
                end = Offset(x, 0f),
            ),
        )
    }
}

/** A four-point spark: the tier glyph. */
@Composable
fun TierSpark(color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val k = 0.18f
        val path = Path().apply {
            moveTo(cx, 0f)
            quadraticTo(cx + w * k, cy - h * k, w, cy)
            quadraticTo(cx + w * k, cy + h * k, cx, h)
            quadraticTo(cx - w * k, cy + h * k, 0f, cy)
            quadraticTo(cx - w * k, cy - h * k, cx, 0f)
            close()
        }
        drawPath(path, color)
    }
}

/**
 * The pill: tier chip with the number. [exact] shows 12,345 (profile header); otherwise
 * compact (842, 1.2k, 12k). With [animateChanges], a rise rolls the number up and floats
 * the gain ("+3") off the top; reduced motion snaps the number and fades the gain in place.
 */
@Composable
fun KarmaPill(
    total: Long,
    tier: KarmaTier,
    modifier: Modifier = Modifier,
    exact: Boolean = false,
    large: Boolean = false,
    animateChanges: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val reduced = HopTheme.reducedMotion
    val style = tierStyle(tier)
    val shape = RoundedCornerShape(50)
    val phase = rememberShimmer()

    // Roll-up: the shown number chases the real one.
    val shown = remember { Animatable(total.toFloat()) }
    var gain by remember { mutableLongStateOf(0L) }
    var gainKey by remember { mutableStateOf(0) }
    var last by remember { mutableLongStateOf(total) }
    LaunchedEffect(total) {
        val prev = last
        last = total
        if (!animateChanges || reduced || total < prev) {
            shown.snapTo(total.toFloat())
        } else if (total != prev) {
            launch { shown.animateTo(total.toFloat(), tween(durationMillis = 900, easing = FastOutSlowInEasing)) }
        }
        if (animateChanges && total > prev) {
            gain = total - prev
            gainKey++
        }
    }
    val number = shown.value.toLong().coerceAtMost(total)
    val text = if (exact) KarmaMath.exact(number) else KarmaMath.compact(number)
    val height = if (large) 24.dp else 17.dp

    Box(modifier, contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .height(height)
                .clip(shape)
                .tierBackground(style, phase)
                .border(0.5.dp, style.edge.copy(alpha = 0.55f), shape)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .semantics { contentDescription = "Karma ${KarmaMath.exact(total)}, ${tier.title}" }
                .padding(start = if (large) 7.dp else 5.dp, end = if (large) 9.dp else 6.dp)
                .animateContentSize(if (reduced) tween(0) else tween(220)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TierSpark(style.ink.copy(alpha = 0.78f), if (large) 10.dp else 7.dp)
            Spacer(Modifier.width(if (large) 4.dp else 3.dp))
            Text(
                text,
                style = HopTheme.type.numeric.copy(
                    fontSize = if (large) 13.sp else 10.5.sp,
                    lineHeight = if (large) 16.sp else 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = style.ink,
                maxLines = 1,
            )
        }
        if (gainKey > 0) GainFloat(gain, gainKey, style, reduced)
    }
}

/** "+3" rising off the pill and fading. */
@Composable
private fun GainFloat(gain: Long, key: Int, style: TierStyle, reduced: Boolean) {
    val progress = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { progress.animateTo(1f, tween(if (reduced) 1_200 else 1_100, easing = LinearEasing)) }
    val p = progress.value
    if (p >= 1f) return
    val c = HopTheme.colors
    Text(
        KarmaMath.delta(gain),
        style = HopTheme.type.numeric.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
        color = if (c.isDark) style.stops.last() else style.edge,
        modifier = Modifier
            .testTag("karma-gain")
            .graphicsLayer {
                val rise = if (reduced) 0f else FastOutSlowInEasing.transform(p)
                translationY = -(14.dp.toPx() + 18.dp.toPx() * rise)
                alpha = if (p < 0.15f) p / 0.15f else 1f - ((p - 0.15f) / 0.85f)
                val s = if (reduced) 1f else 0.8f + 0.2f * (p * 4f).coerceAtMost(1f)
                scaleX = s
                scaleY = s
            },
    )
}

/**
 * The pill for [feed], from the app's [social.hop.data.KarmaRepository]: nothing until its
 * total is known (rows don't jump: the pill fades in at the end of the name). Taps open
 * the karma sheet, unless [opensSheet] is false: then the pill takes no taps of its own and
 * they go to what holds it (a post's author line opens the profile, where the sheet is).
 * My own pill animates its rises.
 */
@Composable
fun FeedKarmaPill(
    feed: FeedId,
    isMe: Boolean,
    modifier: Modifier = Modifier,
    exact: Boolean = false,
    large: Boolean = false,
    opensSheet: Boolean = true,
) {
    val container = LocalAppContainer.current
    val repo = container.karma
    if (isMe) LaunchedEffect(feed) { repo.setMe(feed) }
    val flow = remember(feed) { repo.observe(feed) }
    val initial = remember(feed) { repo.peek(feed) }
    val brief by flow.collectAsState(initial = initial)
    var sheet by remember { mutableStateOf(false) }
    val b = brief ?: return
    KarmaPill(
        b.total,
        b.tier,
        modifier.testTag(if (isMe) "karma-pill-me" else "karma-pill"),
        exact = exact,
        large = large,
        animateChanges = isMe,
        onClick = if (opensSheet) ({ sheet = true }) else null,
    )
    if (sheet) KarmaSheet(feed, isMe, onDismiss = { sheet = false })
}
