package social.hop.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import social.hop.ui.theme.HopTheme

/** Unread counts as badges show them. */
object BadgeCount {
    const val MAX = 99

    /** "" for nothing unread, "1"…"99", then "99+". */
    fun text(n: Int): String = when {
        n <= 0 -> ""
        n > MAX -> "$MAX+"
        else -> n.toString()
    }

    /** What a screen reader says: "3 unread", "More than 99 unread". */
    fun spoken(n: Int): String = when {
        n <= 0 -> "No unread messages"
        n > MAX -> "More than $MAX unread"
        else -> "$n unread"
    }
}

/**
 * A small persimmon pill with an unread count (tabular figures). Springs in when the
 * count goes from 0, rolls the digits when it changes, and shrinks away at 0. [quiet]
 * (a muted chat) draws it in a neutral tone instead of the accent.
 */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier, quiet: Boolean = false, minSize: Dp = 20.dp, tag: String? = null) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    // Keep the last non-zero count while the badge animates out.
    var shown by remember { mutableIntStateOf(count) }
    if (count > 0) shown = count
    AnimatedVisibility(
        visible = count > 0,
        modifier = modifier,
        enter = if (reduced) fadeIn(snap()) else scaleIn(spring(dampingRatio = 0.5f, stiffness = 600f)) + fadeIn(),
        exit = if (reduced) fadeOut(snap()) else scaleOut(spring(stiffness = 900f)) + fadeOut(),
    ) {
        Box(
            Modifier
                .defaultMinSize(minWidth = minSize, minHeight = minSize)
                .background(if (quiet) c.raised else c.accent, CircleShape)
                .padding(horizontal = if (minSize < 18.dp) 4.dp else 6.dp)
                .semantics { contentDescription = BadgeCount.spoken(shown) }
                .then(if (tag != null) Modifier.testTag(tag) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                targetState = shown,
                transitionSpec = {
                    if (reduced) {
                        fadeIn(snap()) togetherWith fadeOut(snap())
                    } else {
                        val up = targetState > initialState
                        (slideInVertically(spring(stiffness = 700f)) { h -> if (up) h else -h } + fadeIn()) togetherWith
                            (slideOutVertically(spring(stiffness = 700f)) { h -> if (up) -h else h } + fadeOut())
                    }
                },
                label = "badge",
            ) { n ->
                Text(
                    BadgeCount.text(n),
                    style = HopTheme.type.caption.copy(
                        fontSize = if (minSize < 18.dp) 10.sp else 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (quiet) c.secondary else c.onAccent,
                    maxLines = 1,
                )
            }
        }
    }
}
