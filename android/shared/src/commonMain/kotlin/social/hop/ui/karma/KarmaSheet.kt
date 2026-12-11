package social.hop.ui.karma

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import social.hop.data.model.FeedId
import social.hop.data.model.Karma
import social.hop.data.model.KarmaKind
import social.hop.data.model.KarmaMath
import social.hop.data.model.KarmaTier
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** What a karma pill opens: the number, tier, progress, and where it came from. */
@Composable
fun KarmaSheet(feed: FeedId, isMe: Boolean, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val brief by remember(feed) { container.karma.observe(feed) }.collectAsState(initial = null)
    val version by container.karma.mineVersion.collectAsState()
    // Reload the details whenever the total moves (or mine changes).
    val karma by produceState<Karma?>(null, feed, brief?.total, if (isMe) version else 0) {
        value = runCatching { container.backend.karma(feed) }.getOrNull() ?: value
    }
    HopSheet(onDismiss, tag = "karma-sheet") {
        Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            val k = karma
            if (k == null) {
                Spacer(Modifier.height(160.dp))
            } else {
                KarmaSummary(k)
                Spacer(Modifier.height(Space.xl))
                Breakdown(k)
            }
        }
    }
}

@Composable
private fun KarmaSummary(k: Karma) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val style = tierStyle(k.tier)
    val phase = rememberShimmer()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .tierBackground(style, phase)
                .border(0.5.dp, style.edge.copy(alpha = 0.55f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TierSpark(style.ink.copy(alpha = 0.8f), 11.dp)
            Spacer(Modifier.width(5.dp))
            Text(k.tier.title, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = style.ink)
        }
        Spacer(Modifier.weight(1f))
        if (k.todayPoints > 0) {
            Text(
                "+${KarmaMath.exact(k.todayPoints)} today",
                style = HopTheme.type.numeric.copy(fontWeight = FontWeight.Medium),
                color = c.secondary,
                modifier = Modifier.testTag("karma-today"),
            )
        }
    }
    Spacer(Modifier.height(Space.m))
    // Big number, rolling up when the sheet opens (snaps under reduced motion).
    val shown = remember { Animatable(if (reduced) k.total.toFloat() else 0f) }
    LaunchedEffect(k.total) {
        if (reduced) shown.snapTo(k.total.toFloat()) else shown.animateTo(k.total.toFloat(), tween(800, easing = FastOutSlowInEasing))
    }
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            KarmaMath.exact(shown.value.toLong().coerceAtMost(k.total)),
            style = HopTheme.type.display.copy(fontSize = 44.sp, lineHeight = 48.sp, fontFeatureSettings = "tnum, cv11"),
            color = c.text,
            modifier = Modifier.testTag("karma-total"),
        )
        Spacer(Modifier.width(Space.s))
        Text("karma", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(bottom = 8.dp))
    }
    Spacer(Modifier.height(Space.m))
    ProgressBar(k.total, k.tier)
    Spacer(Modifier.height(6.dp))
    Row {
        Text(k.tier.title, style = HopTheme.type.caption, color = c.secondary)
        Spacer(Modifier.weight(1f))
        Text(
            KarmaMath.toNextLabel(k.total),
            style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
            color = c.text,
            modifier = Modifier.testTag("karma-to-next"),
        )
    }
}

@Composable
private fun ProgressBar(total: Long, tier: KarmaTier) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val target = KarmaMath.progress(total)
    val p = remember { Animatable(if (reduced) target else 0f) }
    LaunchedEffect(target) { if (reduced) p.snapTo(target) else p.animateTo(target, tween(900, easing = FastOutSlowInEasing)) }
    val style = tierStyle(tier.next ?: tier)
    val phase = rememberShimmer()
    Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(c.raised).testTag("karma-progress")) {
        if (p.value > 0f) {
            Box(Modifier.fillMaxWidth(p.value).height(8.dp).clip(CircleShape).tierBackground(style, phase))
        }
    }
}

@Composable
private fun Breakdown(k: Karma) {
    val c = HopTheme.colors
    if (k.breakdown.isEmpty()) {
        Text("Post, reply or like something to start.", style = HopTheme.type.callout, color = c.secondary)
        return
    }
    for (l in k.breakdown.sortedByDescending { it.points }) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 7.dp).testTag("karma-line-${l.kind.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon(l.kind), null, Modifier.size(16.dp), tint = c.tertiary)
            Spacer(Modifier.width(Space.m))
            Text(l.kind.title, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
            Text("+${KarmaMath.exact(l.points)}", style = HopTheme.type.numeric, color = c.secondary)
        }
    }
}

private fun icon(k: KarmaKind): ImageVector = when (k) {
    KarmaKind.TextPost -> HopIcons.Pen
    KarmaKind.MediaPost -> HopIcons.Photo
    KarmaKind.Reply, KarmaKind.ReplyReceived -> HopIcons.Reply
    KarmaKind.Like -> HopIcons.Heart
    KarmaKind.LikeReceived -> HopIcons.HeartFilled
    KarmaKind.Share -> HopIcons.Repost
    KarmaKind.ShareReceived -> HopIcons.Quote
    KarmaKind.ActiveDay -> HopIcons.Check
    KarmaKind.Friend -> HopIcons.People
    KarmaKind.InvitedFriend -> HopIcons.PersonAdd
    KarmaKind.ProfilePhoto -> HopIcons.Camera
    KarmaKind.Name -> HopIcons.At
}
