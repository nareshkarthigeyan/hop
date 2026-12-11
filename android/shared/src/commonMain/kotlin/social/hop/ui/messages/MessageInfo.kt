package social.hop.ui.messages

import social.hop.platform.DeviceWords
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatReceipt
import social.hop.data.model.ChatReceipts
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopSheet
import social.hop.ui.components.LocalNow
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.util.Format

/** Message info for one of my messages (open from the long-press menu). */
data class MessageInfoState(
    val item: ChatItem,
    val receipts: ChatReceipts? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

@Composable
internal fun MessageInfoSheet(info: MessageInfoState, isGroup: Boolean, receiptsOn: Boolean, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    HopSheet(onDismiss, tag = "message-info") {
        Text("Message info", style = HopTheme.type.headline, color = c.text)
        Text(
            previewText(info.item).ifEmpty { "Message" },
            style = HopTheme.type.callout,
            color = c.secondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        val r = info.receipts
        when {
            r == null && info.loading -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) { ThinSpinner(20.dp, c.secondary) }
            r == null -> Text(info.error ?: "Message info isn't available.", style = HopTheme.type.callout, color = c.secondary)
            !isGroup -> DirectInfo(r, receiptsOn)
            else -> GroupInfo(r, receiptsOn)
        }
    }
}

@Composable
private fun DirectInfo(r: ChatReceipts, receiptsOn: Boolean) {
    val person = (r.seen + r.delivered + r.waiting).firstOrNull()
    InfoRow("Sent", time(r.sentAt), "info-sent")
    InfoRow("Delivered", person?.deliveredAt?.let { time(it) } ?: if (r.waiting.isEmpty() && person != null) "Yes" else "Not yet", "info-delivered")
    InfoRow(
        "Read",
        when {
            !receiptsOn -> "Read receipts are off"
            r.seen.isNotEmpty() -> r.seen.first().seenAt?.let { time(it) } ?: "Yes"
            else -> "Not yet"
        },
        "info-read",
    )
    Footnote(receiptsOn)
}

@Composable
private fun GroupInfo(r: ChatReceipts, receiptsOn: Boolean) {
    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
        InfoRow("Sent", time(r.sentAt), "info-sent")
        if (receiptsOn) Section("Read by", r.seen, "info-read-by", empty = "Nobody yet") { it.seenAt }
        Section("Delivered to", r.delivered, "info-delivered-to", empty = if (r.seen.isEmpty()) "Nobody yet" else null) { it.deliveredAt }
        Section("Waiting", r.waiting, "info-waiting", empty = null) { null }
        Footnote(receiptsOn)
    }
}

@Composable
private fun Section(title: String, people: List<ChatReceipt>, tag: String, empty: String?, at: (ChatReceipt) -> Long?) {
    val c = HopTheme.colors
    if (people.isEmpty() && empty == null) return
    Hairline(Modifier.padding(vertical = 8.dp))
    Text(
        if (people.isEmpty()) title else "$title · ${people.size}",
        style = HopTheme.type.section.copy(fontFeatureSettings = "tnum"),
        color = c.secondary,
        modifier = Modifier.padding(bottom = 4.dp).testTag(tag),
    )
    if (people.isEmpty()) Text(empty.orEmpty(), style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.padding(vertical = 6.dp))
    for (p in people) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("$tag-${p.person.handle}"), verticalAlignment = Alignment.CenterVertically) {
            Avatar(p.person, 32.dp)
            Spacer(Modifier.width(12.dp))
            Text(p.person.name, style = HopTheme.type.callout, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            at(p)?.let { Text(time(it), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary) }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, tag: String) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text, modifier = Modifier.weight(1f))
        Text(value, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary)
    }
}

@Composable
private fun Footnote(receiptsOn: Boolean) {
    Text(
        if (receiptsOn) {
            "Times are when ${DeviceWords.thisDevice} learnt them. People who turned read receipts off, or use an older Hop, never show as read."
        } else {
            "Your read receipts are off, so you don't see who has read your messages either. Turn them on in Settings › Privacy & safety."
        },
        style = HopTheme.type.caption,
        color = HopTheme.colors.tertiary,
        modifier = Modifier.padding(top = 12.dp),
    )
}

@Composable
private fun time(ts: Long): String = Format.chat(ts, LocalNow.current)
