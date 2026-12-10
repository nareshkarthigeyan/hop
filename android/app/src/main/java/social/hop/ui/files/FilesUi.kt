package social.hop.ui.files

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.data.FileOfferCard
import social.hop.data.FileShare
import social.hop.data.FileState
import social.hop.data.FileTransfer
import social.hop.data.FileTypes
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.money.MoneyOpen
import social.hop.ui.money.MoneyPeople
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** The live transfers on this phone (empty in screenshots, which have no container). */
@Composable
internal fun rememberTransfers(): List<FileTransfer> {
    val container = LocalAppContainer.current
    val flow = remember(container) { runCatching { FileTransfers.of(container) }.getOrNull()?.all }
    return flow?.collectAsState()?.value ?: emptyList()
}

/** "PDF", "APK": the file's extension as a tile label. */
private fun badge(name: String): String = FileTypes.extension(name).uppercase().take(4).ifEmpty { "FILE" }

@Composable
private fun FileTile(name: String, risky: Boolean, size: Int = 40) {
    val c = HopTheme.colors
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(10.dp)).background(if (risky) c.accentSoft else c.raised),
        contentAlignment = Alignment.Center,
    ) {
        Text(badge(name), style = HopTheme.type.caption.copy(fontWeight = FontWeight.Bold), color = if (risky) c.accentText else c.secondary, maxLines = 1)
    }
}

@Composable
private fun ProgressLine(progress: Float, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), label = "file-progress")
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(c.raised)) {
        Box(Modifier.fillMaxWidth(p).fillMaxHeight().clip(CircleShape).background(c.accent))
    }
}

/** What a card says when this phone has no transfer for it (the other phone, or nothing yet). */
private fun cardStatus(o: FileOfferCard, mine: Boolean, t: FileTransfer?): String = when {
    t != null -> FileShare.status(t)
    o.answer == "decline" -> "Declined"
    o.answer == "done" -> if (mine) "Delivered" else "Received"
    o.answer == "cancel" -> "Cancelled"
    o.answer == "accept" -> if (mine) "Accepted · sending…" else "Accepted"
    mine -> "Waiting for them to accept"
    else -> "Tap to review"
}

/**
 * A file offer in the chat: what it is, then where it's at. The receiver taps to review it (the
 * accept prompt); while moving, progress, speed and the path ("Direct" or "Through a relay").
 */
@Composable
fun FileOfferCardView(chat: String, item: ChatItem, people: MoneyPeople) {
    val c = HopTheme.colors
    val o = remember(item) { FileShare.offer(item) } ?: return
    val transfers = rememberTransfers()
    val t = transfers.firstOrNull { it.card == item.id }
    val mine = item.fromMe
    val risky = FileTypes.verdict(o.name, null).risky
    FileCardBody(o, t, mine, risky) {
        if (!mine && t == null && o.answer == null) MoneyOpen.request(MoneyOpen.FileOffer(chat, item.id)) else MoneyOpen.request(MoneyOpen.Files(chat))
    }
}

/** The card itself, pure (for screenshots). */
@Composable
fun FileCardBody(o: FileOfferCard, t: FileTransfer?, mine: Boolean, risky: Boolean, onOpen: () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier
            .widthIn(max = 300.dp)
            .fillMaxWidth(0.82f)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .testTag("file-card"),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            FileTile(o.name, risky)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(o.name, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(FileShare.size(o.size), style = HopTheme.type.caption, color = c.secondary)
                    t?.let { FileShare.path(it) }?.let { Spacer(Modifier.width(6.dp)); PathLabel(it) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            if (t != null && (t.state.moving || t.state == FileState.Paused)) {
                ProgressLine(t.progress, Modifier.padding(bottom = 8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val status = cardStatus(o, mine, t)
                Text(
                    status,
                    style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"),
                    color = if (!mine && t == null && o.answer == null) c.accentText else c.secondary,
                    modifier = Modifier.weight(1f).testTag("file-card-status"),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PathLabel(text: String) {
    val c = HopTheme.colors
    Text(
        text,
        style = HopTheme.type.caption,
        color = c.tertiary,
        modifier = Modifier.clip(CircleShape).background(c.raised).padding(horizontal = 8.dp, vertical = 2.dp).testTag("file-path"),
    )
}

// ---- the accept prompt ----

/** Reviewing an offer before accepting: the real type (from its first bytes), and warnings. */
@Composable
fun FileAcceptSheet(chat: String, card: String, item: ChatItem, people: MoneyPeople, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val o = remember(item) { FileShare.offer(item) } ?: run { onDismiss(); return }
    val files = remember(container) { FileTransfers.of(container) }
    // The first 4 KiB come straight from their phone, so the type is checked before any yes.
    val head by produceState<ByteArray?>(null, card) { value = runCatching { container.backend.filePeek(chat, card) }.getOrNull() }
    val metered by (container.network?.metered ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    var folder by remember { mutableStateOf(files.saveFolderLabel()) }
    var busy by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) { files.setSaveFolder(uri); folder = files.saveFolderLabel() }
    }
    HopSheet(onDismiss = onDismiss, tag = "file-accept") {
        FileAcceptBody(
            o, people.name(o.sender), FileTypes.verdict(o.name, head), metered, folder, busy,
            onFolder = { pickFolder.launch(null) },
            onDownloads = { files.setSaveFolder(null); folder = files.saveFolderLabel() },
            onAccept = {
                busy = true
                scope.launch {
                    runCatching { files.accept(chat, card, o) }
                        .onSuccess { onDismiss() }
                        .onFailure { busy = false; container.toast(it.friendly()) }
                }
            },
            onDecline = {
                busy = true
                scope.launch {
                    runCatching { files.decline(chat, card) }.onSuccess { onDismiss() }.onFailure { busy = false; container.toast(it.friendly()) }
                }
            },
        )
    }
}

@Composable
fun FileAcceptBody(
    o: FileOfferCard,
    from: String,
    v: FileTypes.Verdict,
    metered: Boolean,
    folder: String,
    busy: Boolean,
    onFolder: () -> Unit,
    onDownloads: () -> Unit,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Text("$from wants to send you a file", style = HopTheme.type.headline, color = c.text)
        Spacer(Modifier.height(Space.l))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.raised).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileTile(o.name, v.risky, 48)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(o.name, style = HopTheme.type.body.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 2, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.testTag("file-accept-name"))
                Text(
                    "${FileShare.size(o.size)} · ${v.label}" + if (!v.checked) "" else "",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.testTag("file-accept-type"),
                )
                if (!v.checked) Text("Checking what it really is…", style = HopTheme.type.caption, color = c.tertiary)
            }
        }
        Spacer(Modifier.height(Space.m))
        when {
            v.mismatch -> Warning(
                "This isn't what its name says",
                "It's called “${o.name}”, but it's really ${article(v.label)}. Don't open it unless $from tells you why.",
                strong = true,
                tag = "file-warn-mismatch",
            )
            v.risky -> Warning(
                "This kind of file can run code or install apps",
                "Only open it if you were expecting it from $from.",
                strong = true,
                tag = "file-warn-risky",
            )
            else -> Warning(null, "Only accept files from people you trust.", strong = false, tag = "file-warn-trust")
        }
        if (metered && o.size >= FileShare.MOBILE_DATA_WARN) {
            Spacer(Modifier.height(Space.s))
            Warning(null, "You're on mobile data. This is ${FileShare.size(o.size)}; you can accept now and pause it any time.", strong = false, tag = "file-warn-data")
        }
        Spacer(Modifier.height(Space.m))
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Save to", style = HopTheme.type.callout, color = c.secondary)
            Spacer(Modifier.width(8.dp))
            Text(folder, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text, modifier = Modifier.weight(1f).testTag("file-folder"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (folder != FileTransfers.DOWNLOADS_LABEL) {
                Text("Downloads", style = HopTheme.type.callout, color = c.accentText, modifier = Modifier.clip(CircleShape).clickable(onClick = onDownloads).padding(horizontal = 8.dp, vertical = 4.dp))
            }
            Text("Change", style = HopTheme.type.callout, color = c.accentText, modifier = Modifier.clip(CircleShape).clickable(onClick = onFolder).padding(horizontal = 8.dp, vertical = 4.dp).testTag("file-change-folder"))
        }
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Decline", onDecline, style = ButtonStyle.Outline, enabled = !busy, modifier = Modifier.weight(1f).testTag("file-decline"))
            PillButton("Accept", onAccept, style = ButtonStyle.Accent, enabled = !busy, modifier = Modifier.weight(1f).testTag("file-accept-button"))
        }
        Spacer(Modifier.height(Space.s))
        Text(
            "It comes straight from $from's phone. Pubs never see or keep it.",
            style = HopTheme.type.caption,
            color = c.tertiary,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

private fun article(label: String): String = (if (label.first().lowercaseChar() in "aeiou") "an " else "a ") + label.replaceFirstChar { it.lowercaseChar() }.let {
    if (label.startsWith("Android") || label.startsWith("PDF") || label.startsWith("JPEG") || label.startsWith("PNG") || label.startsWith("GIF") || label.startsWith("ZIP") || label.startsWith("MP3") || label.startsWith("Windows") || label.startsWith("Linux") || label.startsWith("Mac") || label.startsWith("Office") || label.startsWith("Old Office") || label.startsWith("RAR") || label.startsWith("HEIC") || label.startsWith("WebP") || label.startsWith("WAV") || label.startsWith("Ogg")) label else it
}

@Composable
private fun Warning(title: String?, body: String, strong: Boolean, tag: String) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (strong) c.accentSoft else c.background)
            .border(1.dp, if (strong) Color.Transparent else c.hairline, RoundedCornerShape(14.dp))
            .padding(12.dp)
            .testTag(tag),
    ) {
        Icon(if (strong) HopIcons.Warning else HopIcons.Info, null, tint = if (strong) c.accentText else c.secondary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            if (title != null) Text(title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = if (strong) c.accentText else c.text)
            Text(body, style = HopTheme.type.callout, color = if (strong) c.text else c.secondary)
        }
    }
}

// ---- the Files tab ----

/** The Files tab: every file offered in this chat, newest first, with controls for live ones. */
@Composable
fun FilesPanel(chat: String, items: List<ChatItem>) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val transfers = rememberTransfers()
    val offers = remember(items) { items.mapNotNull { i -> FileShare.offer(i)?.let { i to it } }.sortedByDescending { it.first.ts } }
    val files = remember(container) { FileTransfers.of(container) }
    FilesContent(
        offers.map { (i, o) -> FileRow(i.id, o, i.fromMe, transfers.firstOrNull { it.card == i.id }, i.ts) },
        canSend = !ChatIds.isGroup(chat),
        onSend = { MoneyOpen.request(MoneyOpen.SendFile(chat)) },
        onReview = { card -> MoneyOpen.request(MoneyOpen.FileOffer(chat, card)) },
        onAction = { t, action ->
            scope.launch {
                runCatching {
                    when (action) {
                        "pause" -> files.pause(t.id)
                        "resume" -> files.resume(t.id)
                        "cancel" -> files.cancel(t.id)
                        "open" -> files.savedUri(t.id)?.let { open(context, it, t.mime) }
                    }
                }.onFailure { container.toast(it.friendly()) }
            }
        },
    )
}

private fun open(context: android.content.Context, uri: Uri, mime: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "No app here opens this kind of file", android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** One file in the Files tab. */
data class FileRow(val card: String, val offer: FileOfferCard, val mine: Boolean, val transfer: FileTransfer?, val ts: Long)

@Composable
fun FilesContent(rows: List<FileRow>, canSend: Boolean, onSend: () -> Unit, onReview: (String) -> Unit, onAction: (FileTransfer, String) -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().testTag("files-panel")) {
        if (rows.isEmpty()) {
            // TODO(lane/mascot): the mascot empty state once lane/mascot merges.
            social.hop.ui.components.EmptyState(
                "No files yet",
                if (canSend) "Send photos, videos, documents, anything, straight to their phone. No size limit, and pubs never see them." else "Files go phone to phone in private chats with friends.",
                Modifier.testTag("files-empty"),
                action = if (canSend) "Send a file" else null,
                onAction = if (canSend) onSend else null,
            )
            return@Column
        }
        if (canSend) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.m)) {
                PillButton("Send a file", onSend, style = ButtonStyle.Outline, small = true, leading = HopIcons.Paperclip, modifier = Modifier.testTag("files-send"))
            }
        }
        rows.forEach { r ->
            val t = r.transfer
            val v = FileTypes.verdict(r.offer.name, null)
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp).testTag("file-row")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FileTile(r.offer.name, v.risky)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(r.offer.name, style = HopTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                cardStatus(r.offer, r.mine, t).let { st ->
                                    if (st in setOf("Sent", "Saved", "Delivered", "Received")) st else (if (r.mine) "To them · " else "From them · ") + st
                                },
                                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                                color = c.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            t?.let { FileShare.path(it) }?.let { Spacer(Modifier.width(6.dp)); PathLabel(it) }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        t == null && !r.mine && r.offer.answer == null -> SmallAction("Review", "file-review") { onReview(r.card) }
                        t == null -> {}
                        t.state.moving -> SmallAction("Pause", "file-pause") { onAction(t, "pause") }
                        t.state == FileState.Paused -> SmallAction("Resume", "file-resume") { onAction(t, "resume") }
                        t.state == FileState.Done && t.incoming -> SmallAction("Open", "file-open") { onAction(t, "open") }
                    }
                    if (t != null && !t.state.finished) {
                        Box(
                            Modifier.size(32.dp).clip(CircleShape).clickable { onAction(t, "cancel") }.testTag("file-cancel"),
                            contentAlignment = Alignment.Center,
                        ) { Icon(HopIcons.Close, "Cancel", tint = c.tertiary, modifier = Modifier.size(16.dp)) }
                    }
                }
                if (t != null && (t.state.moving || t.state == FileState.Paused)) {
                    ProgressLine(t.progress, Modifier.padding(start = 52.dp, top = 8.dp))
                }
            }
        }
        Text(
            "Files go straight between phones, directly or through a relay that only passes encrypted bytes. Pubs never see or keep them.",
            style = HopTheme.type.caption,
            color = c.tertiary,
            modifier = Modifier.padding(horizontal = Space.page, vertical = Space.l),
        )
    }
}

@Composable
private fun SmallAction(text: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Text(
        text,
        style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium),
        color = c.text,
        modifier = Modifier.clip(CircleShape).border(1.dp, c.hairline, CircleShape).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
    )
}

/** Sends files from the system picker (any type, several at once) to friend [chat]. */
@Composable
fun SendFilesLauncher(chat: String, onDone: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) { onDone(); return@rememberLauncherForActivityResult }
        scope.launch {
            runCatching { FileTransfers.of(container).send(chat, uris) }
                .onSuccess { n -> if (n > 1) container.toast("Offered $n files") }
                .onFailure { container.toast(it.friendly()) }
            onDone()
        }
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { launcher.launch(arrayOf("*/*")) }
}
