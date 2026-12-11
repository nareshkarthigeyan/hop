package social.hop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.avatar.AvatarOutline
import social.hop.ui.theme.HopTheme

/**
 * Overlapping avatars, most recent on top. Each sits on a background-coloured
 * ring so the overlap reads cleanly. [spread] 1 lays them out side by side with a
 * gap, 0 is the overlapping stack: the reply fold animates between the two.
 */
@Composable
fun AvatarStack(
    people: List<Profile>,
    size: Dp,
    modifier: Modifier = Modifier,
    max: Int = 3,
    spread: Float = 0f,
    ring: Dp = 1.5.dp,
) {
    val shown = people.take(max)
    if (shown.isEmpty()) return
    val c = HopTheme.colors
    val stacked = size * 0.62f
    val apart = size + 6.dp
    val step = lerp(stacked, apart, spread.coerceIn(0f, 1f))
    val total = step * (shown.size - 1) + size + ring * 2
    Box(modifier.width(total)) {
        shown.forEachIndexed { i, p ->
            Box(
                Modifier
                    .offset(x = step * i)
                    .zIndex((shown.size - i).toFloat())
                    .background(c.background, AvatarOutline)
                    .padding(ring),
            ) {
                Avatar(p, size, Modifier.size(size))
            }
        }
    }
}
