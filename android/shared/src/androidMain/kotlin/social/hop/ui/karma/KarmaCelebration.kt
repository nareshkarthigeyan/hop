package social.hop.ui.karma

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import social.hop.data.KarmaRepository
import social.hop.data.model.KarmaTier
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tier-up: a small card drops in at the top ("You reached Gold") with a burst of
 * sparks off the tier badge and a haptic. Reduced motion: no sparks, a plain fade.
 */
@Composable
fun KarmaCelebrationHost(repo: KarmaRepository, modifier: Modifier = Modifier) {
    var tier by remember { mutableStateOf<KarmaTier?>(null) }
    var shown by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    LaunchedEffect(repo) {
        repo.tierUps.collect { t ->
            tier = t
            shown = true
            haptics.tick()
            delay(220)
            haptics.threshold()
            delay(2_600)
            shown = false
        }
    }
    val reduced = HopTheme.reducedMotion
    AnimatedVisibility(
        visible = shown,
        modifier = modifier.statusBarsPadding().padding(top = 12.dp),
        enter = if (reduced) fadeIn(tween(150)) else fadeIn(tween(200)) + slideInVertically(tween(320)) { -it } + scaleIn(initialScale = 0.9f),
        exit = if (reduced) fadeOut(tween(150)) else fadeOut(tween(250)) + slideOutVertically(tween(250)) { -it / 2 },
    ) {
        tier?.let { CelebrationCard(it, reduced) }
    }
}

@Composable
private fun CelebrationCard(tier: KarmaTier, reduced: Boolean) {
    val c = HopTheme.colors
    val style = tierStyle(tier)
    val phase = rememberShimmer(periodMs = 2_000)
    Row(
        Modifier
            .testTag("karma-tier-up")
            .background(c.surface, RoundedCornerShape(50))
            .border(1.dp, c.hairline, RoundedCornerShape(50))
            .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (!reduced) SparkBurst(style.stops)
            Box(
                Modifier.size(28.dp).clip(CircleShape).tierBackground(style, phase).border(0.5.dp, style.edge, CircleShape),
                contentAlignment = Alignment.Center,
            ) { TierSpark(style.ink.copy(alpha = 0.8f), 12.dp) }
        }
        Spacer(Modifier.width(10.dp))
        Text("You reached ${tier.title}", style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text)
    }
}

/** Twelve sparks flying out from the badge and fading. */
@Composable
private fun SparkBurst(colors: List<androidx.compose.ui.graphics.Color>) {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
    Canvas(Modifier.size(28.dp)) {
        val t = p.value
        if (t >= 1f) return@Canvas
        val center = Offset(size.width / 2, size.height / 2)
        val reach = size.minDimension * (0.55f + 0.9f * t)
        for (i in 0 until 12) {
            val a = (i / 12f) * 2f * Math.PI.toFloat() + 0.2f
            val r = reach * if (i % 2 == 0) 1f else 0.75f
            val pos = center + Offset(cos(a) * r, sin(a) * r)
            val color = colors[i % colors.size].copy(alpha = (1f - t).coerceIn(0f, 1f))
            drawCircle(color, radius = (if (i % 2 == 0) 2.4f else 1.6f) * density * (1f - 0.5f * t), center = pos)
        }
    }
}
