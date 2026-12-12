package social.hop.ui.files

import social.hop.media.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import social.hop.data.FileKind
import social.hop.data.FileOfferCard
import social.hop.data.FileShare
import social.hop.data.FileState
import social.hop.data.FileTransfer
import social.hop.data.FileTypes
import social.hop.data.FileWords
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.money.MoneyAvatar
import social.hop.ui.money.MoneyOpen
import social.hop.ui.money.MoneyPeople
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/*
 * money lane (#94): sharing files phone to phone. The chat's file cards (one, or a group sent
 * together), the accept prompt, and the Files screen (send, what's moving, and the history).
 */

/** The live transfers on this phone (empty in screenshots, which have no container). */
@Composable
internal fun rememberTransfers(): List<FileTransfer> {
    val container = LocalAppContainer.current
    val flow = remember(container) { runCatching { FileTransfers.of(container) }.getOrNull()?.all }
    return flow?.collectAsState()?.value ?: emptyList()
}

/** Where a finished download went on this phone. */
@Composable
private fun rememberWhere(id: String?): String {
    val container = LocalAppContainer.current
    return remember(container, id) { id?.let { runCatching { FileTransfers.of(container).savedWhere(it) }.getOrNull() } ?: FileTransfers.DOWNLOADS_LABEL }
}

/** Slides and fades in once when [fresh] (something that just arrived); still under reduced motion. */
@Composable
private fun Modifier.slideIn(fresh: Boolean): Modifier {
    val reduced = HopTheme.reducedMotion
    val p = remember { Animatable(if (fresh && !reduced) 0f else 1f) }
    LaunchedEffect(Unit) { if (p.value < 1f) p.animateTo(1f, tween(320)) }
    val dy = with(LocalDensity.current) { 18.dp.toPx() }
    return this.graphicsLayer { alpha = p.value; translationY = (1f - p.value) * dy }
}

private fun isOver(o: FileOfferCard, t: FileTransfer?): Boolean =
    t?.state in setOf(FileState.Declined, FileState.Cancelled) || (t == null && o.answer in setOf("decline", "cancel"))

/** What a card says when this phone has no transfer for it (the other phone, or nothing yet). */
private fun cardStatus(o: FileOfferCard, mine: Boolean, t: FileTransfer?, where: String): String = when {
    t != null -> FileWords.line(t, where)
    o.answer == "decline" -> "Declined"
    o.answer == "done" -> if (mine) "Delivered" else "Received"
    o.answer == "cancel" -> "Cancelled"
    o.answer == "accept" -> if (mine) "Accepted · sending…" else "Accepted"
    mine -> "Waiting for them to accept"
    else -> "Wants to send you this"
}

private fun needsReview(o: FileOfferCard, mine: Boolean, t: FileTransfer?) = !mine && t == null && o.answer == null

/** A list row's one line: live words while moving, otherwise how it ended and the size. */
private fun rowStatus(r: FileRow, where: String): String {
    val t = r.transfer
    val size = FileShare.size(r.offer.size)
    return when {
        needsReview(r.offer, r.mine, t) -> "Waiting for you · $size"
        t != null && (t.state.moving || t.state == FileState.Paused) -> FileWords.line(t, where)
        else -> "${cardStatus(r.offer, r.mine, t, where)} · $size"
    }
}

private fun open(context: android.content.Context, uri: Uri, mime: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(context, "No app here opens this kind of file", android.widget.Toast.LENGTH_SHORT).show()
    }
}

/** Opens a finished download (or the file being sent) in another app. */
@Composable
private fun rememberOpener(): (FileTransfer) -> Unit {
    val container = LocalAppContainer.current
    val context = LocalPlatformContext.current
    return remember(container, context) {
        { t: FileTransfer -> runCatching { FileTransfers.of(container).localUri(t.id) }.getOrNull()?.let { open(context, it, t.mime) } ?: Unit }
    }
}

// ---- chat cards ----

/**
 * A file offer in the chat. Several sent together ([burst], two or more) draw as one card that
 * expands; the chat skips the rest of the burst.
 */
@Composable
actual fun FileOfferCardView(chat: String, item: ChatItem, people: MoneyPeople, burst: List<ChatItem>?) {
    val transfers = rememberTransfers()
    val opener = rememberOpener()
    val fresh = remember(item.id) { System.currentTimeMillis() - item.ts < 20_000 }
    if (burst != null && burst.size > 1) {
        val entries = remember(burst) { burst.mapNotNull { i -> FileShare.offer(i)?.let { i.id to it } } }
        GroupedFilesCard(
            entries.map { (card, o) -> GroupEntry(card, o, transfers.firstOrNull { it.card == card }) },
            mine = item.fromMe,
            modifier = Modifier.slideIn(fresh),
            onReview = { card -> MoneyOpen.request(MoneyOpen.FileOffer(chat, card)) },
            onOpen = opener,
            onMore = { MoneyOpen.request(MoneyOpen.Files(chat)) },
        )
        return
    }
    val o = remember(item) { FileShare.offer(item) } ?: return
    val t = transfers.firstOrNull { it.card == item.id }
    FileCardBody(
        o, t, item.fromMe,
        thumb = rememberThumb(t),
        where = rememberWhere(t?.id),
        modifier = Modifier.slideIn(fresh),
        onReview = { MoneyOpen.request(MoneyOpen.FileOffer(chat, item.id)) },
        onOpen = { t?.let(opener) },
        onTap = { MoneyOpen.request(MoneyOpen.Files(chat)) },
    )
}

private val CardShape = RoundedCornerShape(20.dp)

@Composable
private fun Modifier.fileCard(over: Boolean): Modifier {
    val c = HopTheme.colors
    return this
        .widthIn(max = 300.dp)
        .fillMaxWidth(0.82f)
        .clip(CardShape)
        .background(c.surface)
        .border(1.dp, c.hairline, CardShape)
        .graphicsLayer { alpha = if (over) 0.55f else 1f }
}

/** One file's card, pure (for screenshots too). */
@Composable
fun FileCardBody(
    o: FileOfferCard,
    t: FileTransfer?,
    mine: Boolean,
    thumb: ImageBitmap? = null,
    where: String = FileTransfers.DOWNLOADS_LABEL,
    modifier: Modifier = Modifier,
    onReview: () -> Unit = {},
    onOpen: () -> Unit = {},
    onTap: () -> Unit = {},
) {
    val c = HopTheme.colors
    val moving = t != null && (t.state.moving || t.state == FileState.Paused)
    val over = isOver(o, t)
    val done = t?.state == FileState.Done || (t == null && o.answer == "done")
    val kind = FileKind.of(o.name, o.mime)
    Column(modifier.fileCard(over).clickable(onClick = onTap).testTag("file-card")) {
        if (thumb != null && (kind == FileKind.Image || kind == FileKind.Video)) {
            // A real preview, wide, with the ring over it while moving.
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.Image(thumb, o.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (moving) {
                    Box(Modifier.fillMaxSize().background(c.scrim.copy(alpha = 0.35f)))
                    ProgressRing(t!!.progress, 44.dp, HopTheme.colors.onStage)
                } else if (kind == FileKind.Video) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(HopTheme.colors.stage.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                        Icon(HopIcons.Play, "Video", tint = HopTheme.colors.onStage, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp)) {
                NameAndSize(o, kind)
            }
        } else {
            Row(Modifier.padding(start = 12.dp, end = 14.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                FileTile(o.name, o.mime, 56.dp, progress = if (moving) t!!.progress else null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) { NameAndSize(o, kind) }
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 12.dp)) {
            when {
                needsReview(o, mine, t) -> PillButton("Review", onReview, style = ButtonStyle.Accent, small = true, modifier = Modifier.fillMaxWidth().testTag("file-review"))
                done -> Row(verticalAlignment = Alignment.CenterVertically) {
                    DonePop(true, 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        cardStatus(o, mine, t, where),
                        style = HopTheme.type.callout,
                        color = c.secondary,
                        modifier = Modifier.weight(1f).testTag("file-card-status"),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (t != null && t.incoming) PillButton("Open", onOpen, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("file-open"))
                }
                else -> {
                    if (moving) ShimmerBar(t!!.progress, active = t.state.moving, modifier = Modifier.padding(bottom = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            cardStatus(o, mine, t, where),
                            style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                            color = c.secondary,
                            modifier = Modifier.weight(1f).testTag("file-card-status"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        t?.direct?.let { Spacer(Modifier.width(6.dp)); PathMark(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NameAndSize(o: FileOfferCard, kind: FileKind) {
    val c = HopTheme.colors
    Text(o.name, style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.testTag("file-name"))
    Text(
        FileShare.size(o.size) + " · " + kindWord(kind, o.name),
        style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
        color = c.secondary,
        maxLines = 1,
    )
}

private fun kindWord(k: FileKind, name: String): String = when (k) {
    FileKind.Image -> "Photo"
    FileKind.Video -> "Video"
    FileKind.Audio -> "Audio"
    FileKind.Pdf -> "PDF"
    FileKind.Doc -> "Document"
    FileKind.Sheet -> "Spreadsheet"
    FileKind.Slides -> "Slides"
    FileKind.Archive -> "Archive"
    FileKind.App -> "App"
    FileKind.Code -> "Code"
    FileKind.Text -> "Text"
    FileKind.Other -> badge(name).takeIf { it != "FILE" }?.let { "$it file" } ?: "File"
}

/** One file of a grouped card. */
data class GroupEntry(val card: String, val offer: FileOfferCard, val transfer: FileTransfer?)

/** Several files sent together: "3 files · 1.4 GB", the overall progress, and a list that expands. */
@Composable
fun GroupedFilesCard(
    entries: List<GroupEntry>,
    mine: Boolean,
    modifier: Modifier = Modifier,
    expandedAtFirst: Boolean = false,
    onReview: (String) -> Unit = {},
    onOpen: (FileTransfer) -> Unit = {},
    onMore: () -> Unit = {},
) {
    val c = HopTheme.colors
    var expanded by remember { mutableStateOf(expandedAtFirst) }
    val total = entries.sumOf { it.offer.size }
    val live = entries.mapNotNull { it.transfer }.filter { it.state.moving || it.state == FileState.Paused }
    val doneCount = entries.count { it.transfer?.state == FileState.Done || (it.transfer == null && it.offer.answer == "done") }
    val toReview = entries.filter { needsReview(it.offer, mine, it.transfer) }
    val over = entries.all { isOver(it.offer, it.transfer) }
    Column(modifier.fileCard(over).animateContentSize().testTag("file-group")) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The first few tiles, fanned.
            Box(Modifier.size(width = 72.dp, height = 56.dp)) {
                // The first file in front, the next ones fanned out behind it.
                val fan = entries.take(3)
                fan.indices.reversed().forEach { i ->
                    val e = fan[i]
                    Box(Modifier.offset(x = (i * 9).dp, y = 2.dp).graphicsLayer { rotationZ = i * 7f; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f) }.clip(RoundedCornerShape(14.dp)).border(2.dp, c.surface, RoundedCornerShape(14.dp))) {
                        FileTile(e.offer.name, e.offer.mime, 52.dp, label = false)
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${entries.size} files · ${FileShare.size(total)}", style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.text, modifier = Modifier.testTag("file-group-title"))
                val sub = when {
                    toReview.isNotEmpty() -> if (toReview.size == entries.size) "Wants to send you these" else "${toReview.size} to review"
                    live.isNotEmpty() -> live.first().let { if (it.incoming) "Receiving" else "Sending" } + " · ${doneCount} of ${entries.size} done"
                    doneCount == entries.size -> if (mine) "All delivered" else "All saved"
                    else -> "$doneCount of ${entries.size} done"
                }
                Text(sub, style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
            }
            Icon(HopIcons.Chevron, if (expanded) "Show less" else "Show all", tint = c.tertiary, modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = if (expanded) 270f else 90f })
        }
        if (live.isNotEmpty()) {
            val all = entries.sumOf { it.transfer?.done ?: if (it.offer.answer == "done") it.offer.size else 0L }
            ShimmerBar(if (total > 0) all.toFloat() / total else 0f, active = live.any { it.state.moving }, modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 10.dp))
        }
        if (expanded) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.hairline))
            entries.forEach { e ->
                val t = e.transfer
                val moving = t != null && (t.state.moving || t.state == FileState.Paused)
                Row(
                    Modifier.fillMaxWidth().clickable { if (t?.state == FileState.Done) onOpen(t) else onMore() }.padding(horizontal = 12.dp, vertical = 8.dp).testTag("file-group-row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FileTile(e.offer.name, e.offer.mime, 36.dp, progress = if (moving) t!!.progress else null)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.offer.name, style = HopTheme.type.callout, color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(FileShare.size(e.offer.size), style = HopTheme.type.caption, color = c.tertiary)
                    }
                    when {
                        needsReview(e.offer, mine, t) -> Text(
                            "Review",
                            style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                            color = c.accentText,
                            modifier = Modifier.clip(CircleShape).clickable { onReview(e.card) }.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                        t?.state == FileState.Done || (t == null && e.offer.answer == "done") -> DonePop(true, 16.dp)
                    }
                }
            }
        } else if (toReview.isNotEmpty()) {
            Row(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                PillButton(if (toReview.size == 1) "Review" else "Review ${toReview.size}", { expanded = true }, style = ButtonStyle.Accent, small = true, modifier = Modifier.testTag("file-review"))
            }
        }
    }
}

// ---- the accept prompt ----

/** Reviewing an offer before accepting: the real type (from its first bytes), and warnings. */
@Composable
actual fun FileAcceptSheet(chat: String, card: String, item: ChatItem, people: MoneyPeople, onDismiss: () -> Unit) {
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
            o, people.name(o.sender), { MoneyAvatar(o.sender, people, 40.dp) }, FileTypes.verdict(o.name, head), metered, folder, busy,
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
    avatar: @Composable () -> Unit,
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            avatar()
            Spacer(Modifier.width(12.dp))
            Text("$from wants to send you a file", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(Space.xl))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            FileTile(o.name, o.mime, 88.dp)
            Spacer(Modifier.height(Space.m))
            Text(
                o.name,
                style = HopTheme.type.body.copy(fontWeight = FontWeight.SemiBold),
                color = c.text,
                maxLines = 2,
                overflow = TextOverflow.MiddleEllipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = Space.l).testTag("file-accept-name"),
            )
            Text(
                if (v.checked) "${FileShare.size(o.size)} · ${v.label}" else "${FileShare.size(o.size)} · checking what it really is…",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.testTag("file-accept-type"),
            )
        }
        Spacer(Modifier.height(Space.xl))
        val data = if (metered && o.size >= FileShare.MOBILE_DATA_WARN) "You're on mobile data: this is ${FileShare.size(o.size)}. You can pause it any time." else null
        when {
            v.mismatch -> WarningCard(
                "This isn't what its name says",
                "It's called “${o.name}”, but it's really ${article(v.label)}. Don't open it unless $from tells you why.",
                data, strong = true, tag = "file-warn-mismatch",
            )
            v.risky -> WarningCard(
                "This kind of file can run code or install apps",
                "Only open it if you were expecting it from $from.",
                data, strong = true, tag = "file-warn-risky",
            )
            else -> WarningCard(null, "Only accept files from people you trust.", data, strong = false, tag = "file-warn-trust")
        }
        Spacer(Modifier.height(Space.m))
        // Where it goes: tap to choose another folder.
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onFolder).padding(horizontal = 4.dp, vertical = 10.dp).testTag("file-change-folder"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(c.raised), contentAlignment = Alignment.Center) {
                Icon(HopIcons.Download, null, tint = c.secondary, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Save to", style = HopTheme.type.caption, color = c.tertiary)
                Text(folder, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("file-folder"))
            }
            if (folder != FileTransfers.DOWNLOADS_LABEL) {
                Text("Use Downloads", style = HopTheme.type.callout, color = c.accentText, modifier = Modifier.clip(CircleShape).clickable(onClick = onDownloads).padding(horizontal = 8.dp, vertical = 4.dp))
            }
            Icon(HopIcons.Chevron, null, tint = c.tertiary, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.height(Space.l))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Decline", onDecline, style = ButtonStyle.Outline, enabled = !busy, modifier = Modifier.weight(1f).testTag("file-decline"))
            PillButton("Accept", onAccept, style = ButtonStyle.Accent, enabled = !busy, modifier = Modifier.weight(1f).testTag("file-accept-button"))
        }
        Spacer(Modifier.height(Space.s))
    }
}

private fun article(label: String): String = (if (label.first().lowercaseChar() in "aeiou") "an " else "a ") + label.replaceFirstChar { it.lowercaseChar() }.let {
    if (label.startsWith("Android") || label.startsWith("PDF") || label.startsWith("JPEG") || label.startsWith("PNG") || label.startsWith("GIF") || label.startsWith("ZIP") || label.startsWith("MP3") || label.startsWith("Windows") || label.startsWith("Linux") || label.startsWith("Mac") || label.startsWith("Office") || label.startsWith("Old Office") || label.startsWith("RAR") || label.startsWith("HEIC") || label.startsWith("WebP") || label.startsWith("WAV") || label.startsWith("Ogg")) label else it
}

/** One warning: risky ones in a red tint; mobile data as a quiet second line. */
@Composable
private fun WarningCard(title: String?, body: String, extra: String?, strong: Boolean, tag: String) {
    val c = HopTheme.colors
    val tint = if (strong) c.danger else c.secondary
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (strong) c.danger.copy(alpha = if (c.isDark) 0.16f else 0.08f) else c.raised)
            .padding(14.dp)
            .testTag(tag),
    ) {
        Icon(if (strong) HopIcons.Warning else HopIcons.Shield, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            if (title != null) Text(title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = if (strong) c.danger else c.text)
            Text(body, style = HopTheme.type.callout, color = if (strong) c.text else c.secondary)
            if (extra != null) {
                Spacer(Modifier.height(6.dp))
                Text(extra, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("file-warn-data"))
            }
        }
    }
}

// ---- the Files screen ----

/** The Files screen for chat [chat]: full screen, from chat info, a file card or + → Send files. */
@Composable
actual fun FilesScreen(chat: String, items: List<ChatItem>, people: MoneyPeople, onBack: () -> Unit) {
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val c = HopTheme.colors
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().testTag("files-screen")) {
            HopTopBar(title = "Files", onBack = onBack)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                FilesPanel(chat, items, people)
            }
        }
    }
}

/** What the Files screen and the chat info's Files tab show for [chat]. */
@Composable
actual fun FilesPanel(chat: String, items: List<ChatItem>, people: MoneyPeople?) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val transfers = rememberTransfers()
    val opener = rememberOpener()
    val offers = remember(items) { items.mapNotNull { i -> FileShare.offer(i)?.let { i to it } }.sortedByDescending { it.first.ts } }
    val files = remember(container) { FileTransfers.of(container) }
    val name = people?.takeIf { !ChatIds.isGroup(chat) }?.name(chat)?.takeIf { it != "Someone" }
        ?: items.firstOrNull { !it.fromMe }?.author?.name ?: "them"
    val send: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) {
            scope.launch {
                runCatching { files.send(chat, uris) }
                    .onSuccess { n -> if (n > 1) container.toast("Offered $n files") }
                    .onFailure { container.toast(it.friendly()) }
            }
        }
    }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { send(it) }
    val docs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { send(it) }
    FilesContent(
        name,
        offers.map { (i, o) -> FileRow(i.id, o, i.fromMe, transfers.firstOrNull { it.card == i.id }, i.ts) },
        canSend = !ChatIds.isGroup(chat),
        onPick = { what ->
            when (what) {
                Pick.Media -> media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                Pick.Documents -> docs.launch(arrayOf("application/pdf", "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "application/vnd.oasis.opendocument.text", "text/*"))
                Pick.Any -> docs.launch(arrayOf("*/*"))
            }
        },
        onReview = { card -> MoneyOpen.request(MoneyOpen.FileOffer(chat, card)) },
        onAction = { t, action ->
            scope.launch {
                runCatching {
                    when (action) {
                        FileAction.Pause -> files.pause(t.id)
                        FileAction.Resume -> files.resume(t.id)
                        FileAction.Cancel -> files.cancel(t.id)
                        FileAction.Open -> opener(t)
                    }
                }.onFailure { container.toast(it.friendly()) }
            }
        },
        thumbs = { t -> rememberThumb(t) },
        where = { t -> rememberWhere(t?.id) },
    )
}

/** Which picker. */
enum class Pick { Media, Documents, Any }

enum class FileAction { Pause, Resume, Cancel, Open }

/** One file in the list. */
data class FileRow(val card: String, val offer: FileOfferCard, val mine: Boolean, val transfer: FileTransfer?, val ts: Long) {
    /** Still to do: moving, paused, waiting on the app or on a yes. */
    val active: Boolean get() = transfer?.let { !it.state.finished } ?: (!mine && offer.answer == null)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesContent(
    name: String,
    rows: List<FileRow>,
    canSend: Boolean,
    onPick: (Pick) -> Unit,
    onReview: (String) -> Unit,
    onAction: (FileTransfer, FileAction) -> Unit,
    now: Long = System.currentTimeMillis(),
    thumbs: @Composable (FileTransfer?) -> ImageBitmap? = { null },
    where: @Composable (FileTransfer?) -> String = { FileTransfers.DOWNLOADS_LABEL },
) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().testTag("files-panel")) {
        if (canSend) {
            SendZone(name, empty = rows.isEmpty(), onPick)
        } else if (rows.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                FilesMascot(waving = true, size = 96.dp)
                Text("Files go phone to phone in private chats with friends.", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center, modifier = Modifier.testTag("files-empty"))
            }
        }
        val active = rows.filter { it.active }
        val history = rows.filterNot { it.active }
        if (active.isNotEmpty()) {
            SectionTitle("Active")
            active.forEach { r -> key(r.card) { FileListRow(r, thumbs(r.transfer), where(r.transfer), onReview, onAction) } }
        }
        history.groupBy { FileWords.day(it.ts, now) }.forEach { (day, list) ->
            SectionTitle(day)
            list.forEach { r -> key(r.card) { FileListRow(r, thumbs(r.transfer), where(r.transfer), onReview, onAction) } }
        }
        Spacer(Modifier.height(Space.xl))
    }
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = HopTheme.type.section,
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s).testTag("files-section"),
    )
}

/** The top of the Files screen: the friends passing a box, and the three ways to pick. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SendZone(name: String, empty: Boolean, onPick: (Pick) -> Unit) {
    val c = HopTheme.colors
    val dash = with(LocalDensity.current) { floatArrayOf(6.dp.toPx(), 6.dp.toPx()) }
    val line = c.accent.copy(alpha = 0.45f)
    Column(
        Modifier
            .padding(horizontal = Space.page, vertical = Space.m)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(c.accentSoft.copy(alpha = if (c.isDark) 0.35f else 0.55f))
            .drawBehind {
                drawRoundRect(line, cornerRadius = CornerRadius(24.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(dash)))
            }
            .padding(horizontal = Space.l, vertical = Space.l)
            .testTag(if (empty) "files-empty" else "files-send-zone"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FilesMascot(waving = empty, size = 104.dp)
        if (empty) {
            Text("No files yet", style = HopTheme.type.headline, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text("Send $name anything: photos, videos, PDFs, zips.", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
        } else {
            Text("Send $name a file", style = HopTheme.type.headline, color = c.text)
            Spacer(Modifier.height(4.dp))
            Text("Any type, any size, several at once.", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(Space.l))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PillButton("Photos and videos", { onPick(Pick.Media) }, style = ButtonStyle.Accent, small = true, leading = HopIcons.Photo, modifier = Modifier.testTag("files-pick-media"))
            PillButton("Documents", { onPick(Pick.Documents) }, style = ButtonStyle.Outline, small = true, leading = FileGlyphs.Page, modifier = Modifier.testTag("files-pick-docs"))
            PillButton("Any file", { onPick(Pick.Any) }, style = ButtonStyle.Outline, small = true, leading = HopIcons.Paperclip, modifier = Modifier.testTag("files-pick-any"))
        }
        if (empty) {
            Spacer(Modifier.height(Space.l))
            Text(
                "Files go straight between your phones. Pubs never see or keep them.",
                style = HopTheme.type.caption,
                color = c.tertiary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** One file: tile, name, ↑/↓ and one status line, a thin bar while moving, and a round button. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(r: FileRow, thumb: ImageBitmap?, where: String, onReview: (String) -> Unit, onAction: (FileTransfer, FileAction) -> Unit) {
    val c = HopTheme.colors
    val t = r.transfer
    val cancellable = t != null && !t.state.finished
    var menu by remember { mutableStateOf(false) }
    val haptics = social.hop.util.rememberHaptics()
    val fresh = remember(r.card) { System.currentTimeMillis() - r.ts < 20_000 }
    val swipe = rememberSwipeToDismissBoxState(
        confirmValueChange = { v ->
            if (v == SwipeToDismissBoxValue.EndToStart && t != null) { haptics.reject(); onAction(t, FileAction.Cancel) }
            false // the row stays; its state changes to Cancelled
        },
        positionalThreshold = { it * 0.4f },
    )
    SwipeToDismissBox(
        swipe,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = cancellable,
        backgroundContent = {
            Box(Modifier.fillMaxSize().background(c.danger.copy(alpha = 0.12f)).padding(horizontal = Space.xl), contentAlignment = Alignment.CenterEnd) {
                Text("Cancel", style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.danger)
            }
        },
        modifier = Modifier.slideIn(fresh),
    ) {
        val over = t?.state in setOf(FileState.Cancelled, FileState.Declined, FileState.Failed) || (t == null && r.offer.answer in setOf("decline", "cancel"))
        Box {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(c.background)
                    .combinedClickable(
                        onClick = {
                            when {
                                t?.state == FileState.Done -> onAction(t, FileAction.Open)
                                needsReview(r.offer, r.mine, t) -> onReview(r.card)
                                cancellable || t?.state == FileState.Done -> menu = true
                            }
                        },
                        onLongClick = { if (t != null) { haptics.longPress(); menu = true } },
                    )
                    .padding(horizontal = Space.page, vertical = 10.dp)
                    .graphicsLayer { alpha = if (over) 0.55f else 1f }
                    .testTag("file-row"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FileTile(r.offer.name, r.offer.mime, 44.dp, thumb = thumb)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(r.offer.name, style = HopTheme.type.body, color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DirectionMark(incoming = !r.mine)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                rowStatus(r, where),
                                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                                color = c.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false).testTag("file-row-status"),
                            )
                            t?.direct?.takeIf { t.state.moving }?.let { Spacer(Modifier.width(6.dp)); PathMark(it) }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    when {
                        needsReview(r.offer, r.mine, t) -> PillButton("Review", { onReview(r.card) }, style = ButtonStyle.Accent, small = true, modifier = Modifier.testTag("file-review"))
                        t == null -> {}
                        t.state.moving -> RoundAction(HopIcons.Pause, "Pause", "file-pause") { onAction(t, FileAction.Pause) }
                        t.state == FileState.Paused -> RoundAction(HopIcons.Play, "Resume", "file-resume") { onAction(t, FileAction.Resume) }
                        t.state == FileState.Done -> DonePop(true, 20.dp)
                    }
                }
                if (t != null && (t.state.moving || t.state == FileState.Paused)) {
                    ShimmerBar(t.progress, active = t.state.moving, modifier = Modifier.padding(start = 56.dp, top = 8.dp))
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (t?.state == FileState.Done) DropdownMenuItem(text = { Text("Open") }, onClick = { menu = false; onAction(t, FileAction.Open) })
                if (t != null && t.state.moving) DropdownMenuItem(text = { Text("Pause") }, onClick = { menu = false; onAction(t, FileAction.Pause) })
                if (t != null && t.state == FileState.Paused) DropdownMenuItem(text = { Text("Resume") }, onClick = { menu = false; onAction(t, FileAction.Resume) })
                if (cancellable) DropdownMenuItem(text = { Text(if (r.mine) "Stop sending" else "Cancel download", color = c.danger) }, onClick = { menu = false; onAction(t!!, FileAction.Cancel) })
            }
        }
    }
}

@Composable
private fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(c.raised).clickable(onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = c.text, modifier = Modifier.size(16.dp))
    }
}

/** Sends files from the system picker (any type, several at once) to friend [chat]. */
@Composable
actual fun SendFilesLauncher(chat: String, onDone: () -> Unit) {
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
    LaunchedEffect(Unit) { launcher.launch(arrayOf("*/*")) }
}

@Composable
internal actual fun rememberThumb(t: FileTransfer?): ImageBitmap? {
    val container = LocalAppContainer.current
    val id = t?.id
    val ready = t != null && (t.state == social.hop.data.FileState.Done || !t.incoming)
    val v by produceState<ImageBitmap?>(null, id, ready) {
        if (id == null || !ready) return@produceState
        val files = runCatching { FileTransfers.of(container) }.getOrNull() ?: return@produceState
        value = withContext(Dispatchers.IO) { files.thumbnail(id, t.mime)?.asImageBitmap() }
    }
    return v
}
