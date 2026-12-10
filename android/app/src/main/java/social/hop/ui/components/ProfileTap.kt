package social.hop.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ripple
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import social.hop.data.model.Profile

/** Words for "this opens a person's profile", for screen readers and the click label. */
object ProfileTap {
    /** The smallest tap target, per the Android accessibility guidelines. */
    val MinTarget = 48.dp

    /** "Open Maya Okafor's profile"; my own reads "Open your profile". */
    fun label(person: Profile): String = if (person.isMe) "Open your profile" else "Open ${person.name}'s profile"

    /** How far a tap target of [visible] size has to reach past each edge to be [MinTarget]. */
    fun outset(visible: Dp): Dp = ((MinTarget - visible) / 2).coerceAtLeast(0.dp)
}

/**
 * Makes this element open [person]'s profile: a ripple, a button role and "Open Maya's
 * profile" for TalkBack. The tap target reaches [outsetX] past each side and [outsetTop] /
 * [outsetBottom] past the top and bottom without moving anything (see [touchOutset]), so a
 * 40dp avatar still gets a 48dp target.
 */
fun Modifier.opensProfile(
    person: Profile,
    outsetX: Dp = 0.dp,
    outsetTop: Dp = 0.dp,
    outsetBottom: Dp = outsetTop,
    bounded: Boolean = true,
    onOpen: () -> Unit,
): Modifier {
    val label = ProfileTap.label(person)
    return touchOutset(
        outsetX,
        outsetTop,
        outsetBottom,
        Modifier
            .clickable(
                interactionSource = null,
                indication = ripple(bounded = bounded),
                onClickLabel = label,
                role = Role.Button,
                onClick = onOpen,
            )
            .semantics { contentDescription = label },
    )
}

/**
 * Applies [tap] (a clickable) to an area larger than the element by [x] on each side, [top]
 * and [bottom], while the element keeps its own size and place in the layout: the extra ring
 * is laid out outside the reported bounds. Siblings drawn later still take the taps where
 * they overlap the ring, and an ancestor that clips cuts it off.
 */
fun Modifier.touchOutset(x: Dp, top: Dp, bottom: Dp, tap: Modifier): Modifier {
    if (x == 0.dp && top == 0.dp && bottom == 0.dp) return this.then(tap)
    return this
        .layout { measurable, constraints ->
            val px = x.roundToPx()
            val pt = top.roundToPx()
            val pb = bottom.roundToPx()
            // The padding below takes the outset back off, so the content sees the original constraints.
            val placeable = measurable.measure(constraints.offset(2 * px, pt + pb))
            val w = (placeable.width - 2 * px).coerceAtLeast(0)
            val h = (placeable.height - pt - pb).coerceAtLeast(0)
            layout(w, h) { placeable.place(-px, -pt) }
        }
        .then(tap)
        .padding(start = x, top = top, end = x, bottom = bottom)
}
