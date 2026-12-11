package social.hop.ui.call

import social.hop.platform.DeviceWords
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.call.CallDirection
import social.hop.call.CallLogEntry
import social.hop.call.CallOutcome
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.util.Format
import social.hop.util.rememberHaptics

/**
 * The words for a call in the history: "Voice call · 4:12", "Missed call",
 * "Video call · Declined", "Group voice call · No answer".
 */
fun callLogLabel(e: CallLogEntry): String {
    val kind = (if (e.isGroup) "Group " else "") + if (e.video) "video call" else "voice call"
    val title = kind.replaceFirstChar { it.uppercase() }
    return when (e.outcome) {
        CallOutcome.Answered -> "$title · ${callLogDuration(e.durationMs)}"
        CallOutcome.Missed -> "Missed " + when {
            e.isGroup -> if (e.video) "group video call" else "group call"
            e.video -> "video call"
            else -> "call"
        }
        CallOutcome.Declined -> "$title · Declined"
        CallOutcome.NoAnswer -> "$title · No answer"
        CallOutcome.Failed -> "$title · Couldn't connect"
    }
}

/** "0:42", "4:12", "1:02:09". */
fun callLogDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * One call from the history, sized for a chat timeline: a quiet centred chip with the call's
 * kind, how it went and when. Tapping it calls back ([onCallBack]; [rememberCallLogCallBack]
 * does the right thing for a person or a group, asking for permissions first).
 *
 * Get entries from `container.calls.history.forPeer(feed)` (one-to-one) or `.forGroup(groupId)`,
 * oldest first, and merge them into the messages by [CallLogEntry.startedAt].
 */
@Composable
fun CallLogRow(entry: CallLogEntry, onCallBack: (CallLogEntry) -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val haptics = rememberHaptics()
    val missed = entry.outcome == CallOutcome.Missed
    val label = callLogLabel(entry)
    val time = Format.chat(entry.startedAt, container.clock())
    val arrow = if (entry.direction == CallDirection.Outgoing) "Outgoing" else "Incoming"
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center) {
        Row(
            Modifier
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
                .clickable(role = Role.Button) { haptics.tick(); onCallBack(entry) }
                .semantics { contentDescription = "$arrow ${label.lowercase()}, $time. Tap to call back." }
                .padding(horizontal = 12.dp, vertical = 7.dp)
                .testTag("call-log-${entry.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (entry.video) HopIcons.Video else HopIcons.Phone,
                null,
                Modifier.size(15.dp),
                // Missed calls are marked like unread things: the accent, on the glyph only.
                tint = if (missed) c.accent else c.secondary,
            )
            Spacer(Modifier.width(7.dp))
            Text(label, style = HopTheme.type.label.copy(fontFeatureSettings = "tnum"), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(" · $time", style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary, maxLines = 1)
        }
    }
}

/**
 * A call-back handler for [CallLogRow]: rings the person again (or the whole group), with the
 * same kind of call (voice or video), asking for the microphone and camera first.
 */
@Composable
fun rememberCallLogCallBack(): (CallLogEntry) -> Unit {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val callPerson = rememberCallStarter()
    val callGroup = rememberGroupCallStarter()
    return remember(callPerson, callGroup) {
        { e: CallLogEntry ->
            scope.launch {
                val groupId = e.groupId
                if (groupId != null) {
                    val group = runCatching { container.backend.groups() }.getOrNull()?.firstOrNull { it.id == groupId }
                    if (group == null) container.toast("This group isn't on ${DeviceWords.thisDevice}") else callGroup(group, e.video)
                } else {
                    val peer = e.peer?.let { f -> runCatching { container.backend.profile(f) }.getOrNull() }
                    if (peer == null) container.toast("Couldn't find who that was") else callPerson(peer, e.video)
                }
            }
        }
    }
}
