package social.hop.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.call.OngoingGroupCall
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.groups.GroupMonogram
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** profile (#97): a call going on in one of my groups, with its group's name. */
data class LiveCall(val call: OngoingGroupCall, val groupName: String)

object LiveNowCopy {
    /** "Video call with Maya", "Call with Maya and Theo", "Video call with Maya, Theo +2". */
    fun line(c: OngoingGroupCall): String {
        val names = c.participants.map { it.name.substringBefore(' ') }
        val kind = if (c.video) "Video call" else "Call"
        return when (names.size) {
            0 -> kind
            1 -> "$kind with ${names[0]}"
            2 -> "$kind with ${names[0]} and ${names[1]}"
            else -> "$kind with ${names[0]}, ${names[1]} +${names.size - 2}"
        }
    }

    fun subtitle(calls: Int, online: Int): String = when {
        calls > 0 && online > 0 -> "Calls in your groups, and friends connected to you right now."
        calls > 0 -> "Calls going on in your groups."
        else -> AroundYou.onlineLine(online)
    }
}

/** A running group call: the group, who's in it, and Join. */
@Composable
internal fun LiveCallRow(l: LiveCall, onOpen: () -> Unit, onJoin: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.page, vertical = Space.s).testTag("live-call"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            GroupMonogram(l.groupName, 44.dp)
            Box(Modifier.align(Alignment.TopEnd).size(14.dp).background(c.background, CircleShape).padding(3.dp).background(c.accent, CircleShape))
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(l.groupName, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                val faces = l.call.participants.take(3)
                if (faces.isNotEmpty()) {
                    Box(Modifier.width((16 + 10 * (faces.size - 1)).dp)) {
                        faces.forEachIndexed { i, f -> Avatar(f, 16.dp, Modifier.offset(x = (10 * i).dp)) }
                    }
                    Spacer(Modifier.width(Space.xs))
                }
                Text(LiveNowCopy.line(l.call), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(Space.s))
        PillButton("Join", onJoin, small = true, style = ButtonStyle.Ink, modifier = Modifier.testTag("live-call-join"))
    }
}
