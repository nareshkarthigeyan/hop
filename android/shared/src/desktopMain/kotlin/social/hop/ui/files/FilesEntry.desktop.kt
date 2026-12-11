package social.hop.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import social.hop.data.FileShare
import social.hop.data.FileTransfer
import social.hop.data.model.ChatItem
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.OnYourPhone
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.money.MoneyPeople
import social.hop.ui.theme.HopTheme
import social.hop.util.Format

/*
 * Files on the desktop are phase 2 (docs/DESKTOP.md): offers show as readable cards, and saving
 * or sending happens on the phone for now.
 */

@Composable
actual fun FileOfferCardView(chat: String, item: ChatItem, people: MoneyPeople, burst: List<ChatItem>?) {
    val all = burst?.takeIf { it.size > 1 } ?: listOf(item)
    val offers = remember(all) { all.mapNotNull { FileShare.offer(it) } }
    if (offers.isEmpty()) return
    val c = HopTheme.colors
    Column(
        Modifier.widthIn(max = 300.dp).background(c.raised, RoundedCornerShape(18.dp)).padding(12.dp).testTag("file-card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        offers.forEach { o ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FileTile(o.name, o.mime, 40.dp)
                Column {
                    Text(o.name, style = HopTheme.type.body, color = c.text, maxLines = 1)
                    Text(Format.bytes(o.size), style = HopTheme.type.caption, color = c.secondary)
                }
            }
        }
        Text(if (item.fromMe) "Sent from your phone" else "Open on your phone to save it", style = HopTheme.type.caption, color = c.secondary)
    }
}

@Composable
actual fun FileAcceptSheet(chat: String, card: String, item: ChatItem, people: MoneyPeople, onDismiss: () -> Unit) {
    HopSheet(onDismiss, tag = "file-accept") { OnYourPhone("Files are on your phone for now") }
}

@Composable
actual fun FilesPanel(chat: String, items: List<ChatItem>, people: MoneyPeople?) {
    OnYourPhone("Files are on your phone for now", modifier = Modifier.padding(16.dp))
}

@Composable
actual fun FilesScreen(chat: String, items: List<ChatItem>, people: MoneyPeople, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        HopTopBar("Files", onBack = onBack)
        FilesPanel(chat, items, people)
    }
}

@Composable
actual fun SendFilesLauncher(chat: String, onDone: () -> Unit) {
    val container = LocalAppContainer.current
    LaunchedEffect(Unit) {
        container.toast("Send files from your phone for now.")
        onDone()
    }
}

@Composable
internal actual fun rememberThumb(t: FileTransfer?): ImageBitmap? = null
