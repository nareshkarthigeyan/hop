package social.hop.ui.messages

import social.hop.ui.components.PlayfulButton
import social.hop.ui.components.PlayfulTone
import android.graphics.Bitmap
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.DoodleHistory
import social.hop.data.DoodleMark
import social.hop.data.LiveCanvas
import social.hop.data.Stroke
import social.hop.data.model.ChatAppKind
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** chat lane (#109): the pens' colours. */
private val INKS = listOf(0xFF111111, 0xFFFFFFFF, 0xFFE8453C, 0xFFFF8A1F, 0xFFF2B636, 0xFF3FA34D, 0xFF2F7DF6, 0xFF9B51E0)
private val STICKERS = listOf("❤️", "😂", "🔥", "✨", "👍", "🎉", "😎", "🥳", "💯", "⭐", "🌈", "👀")

/** Draws [strokes] (points in 0..1) on this canvas; erasers clear what's under them in the layer. */
private fun DrawScope.drawStrokes(strokes: List<Stroke>) {
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val w = s.width * size.width
        val color = if (s.erase) Color.Black else Color(s.color)
        val blend = if (s.erase) BlendMode.Clear else BlendMode.SrcOver
        if (s.points.size == 1) {
            val (x, y) = s.points[0]
            drawCircle(color, w / 2, Offset(x * size.width, y * size.height), blendMode = blend)
            continue
        }
        val path = Path()
        s.points.forEachIndexed { i, (x, y) ->
            val p = Offset(x * size.width, y * size.height)
            if (i == 0) path.moveTo(p.x, p.y) else {
                // Smooth through midpoints.
                val (px, py) = s.points[i - 1]
                val prev = Offset(px * size.width, py * size.height)
                path.quadraticTo(prev.x, prev.y, (prev.x + p.x) / 2, (prev.y + p.y) / 2)
            }
        }
        val (lx, ly) = s.points.last()
        path.lineTo(lx * size.width, ly * size.height)
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = blend)
    }
}

/** Renders a doodle into a bitmap [w]×[h]: the photo, the strokes (erasers reveal the photo), the marks. */
internal fun renderDoodle(w: Int, h: Int, background: Bitmap?, strokes: List<Stroke>, marks: List<DoodleMark>, paper: Int = android.graphics.Color.WHITE): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    if (background != null) {
        canvas.drawBitmap(background, null, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    } else {
        canvas.drawColor(paper)
    }
    val layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val lc = android.graphics.Canvas(layer)
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = s.width * w
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            color = s.color.toInt()
            if (s.erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val path = android.graphics.Path()
        s.points.forEachIndexed { i, (x, y) ->
            if (i == 0) path.moveTo(x * w, y * h) else {
                val (px, py) = s.points[i - 1]
                path.quadTo(px * w, py * h, (px + x) / 2 * w, (py + y) / 2 * h)
            }
        }
        val (lx, ly) = s.points.last()
        path.lineTo(lx * w, ly * h)
        if (s.points.size == 1) path.lineTo(lx * w + 0.1f, ly * h)
        lc.drawPath(path, paint)
    }
    canvas.drawBitmap(layer, 0f, 0f, null)
    layer.recycle()
    for (m in marks) {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = m.size * w
            color = m.color.toInt()
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
            setShadowLayer(4f, 0f, 1f, 0x55000000)
        }
        canvas.drawText(m.text, m.x * w, m.y * h + paint.textSize / 3, paint)
    }
    return out
}

/**
 * Follows one finger across the canvas as points in 0..1: [onStart] with the first point,
 * [onMove] with each next one, [onEnd] when it lifts.
 */
private fun Modifier.drawInput(enabled: Boolean, onTap: (Offset) -> Boolean, onStart: (Pair<Float, Float>) -> Unit, onMove: (Pair<Float, Float>) -> Unit, onEnd: () -> Unit) =
    pointerInput(enabled) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            val w = size.width.toFloat()
            val h = size.height.toFloat()
            fun norm(o: Offset) = (o.x / w).coerceIn(0f, 1f) to (o.y / h).coerceIn(0f, 1f)
            // A tap can place a sticker or text instead of drawing.
            if (onTap(Offset(down.position.x / w, down.position.y / h))) {
                down.consume()
                return@awaitEachGesture
            }
            down.consume()
            onStart(norm(down.position))
            while (true) {
                val e = awaitPointerEvent()
                val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed) break
                if (ch.positionChange() != Offset.Zero) {
                    onMove(norm(ch.position))
                    ch.consume()
                }
            }
            onEnd()
        }
    }

/** The pens, colours and eraser under a canvas. */
@Composable
private fun ToolBar(
    ink: Long,
    onInk: (Long) -> Unit,
    width: Int,
    onWidth: (Int) -> Unit,
    erasing: Boolean,
    onErase: () -> Unit,
    tray: (@Composable () -> Unit)? = null,
    extra: @Composable () -> Unit = {},
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    // One dock: an optional tray (stickers), the tools, then the colours.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
            .padding(12.dp)
            .testTag("doodle-dock"),
    ) {
        if (tray != null) {
            tray()
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(CircleShape).background(c.raised).padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                LiveCanvas.WIDTHS.indices.forEach { i ->
                    val on = !erasing && width == i
                    Box(
                        Modifier.size(38.dp).clip(CircleShape).background(if (on) c.surface else Color.Transparent).clickable { haptics.select(); onWidth(i) }
                            .semantics { contentDescription = listOf("Thin pen", "Medium pen", "Thick pen")[i] }.testTag("doodle-pen-$i"),
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size((5 + i * 6).dp).clip(CircleShape).background(Color(ink)).border(1.dp, c.hairline, CircleShape)) }
                }
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(if (erasing) c.surface else Color.Transparent).clickable { haptics.select(); onErase() }
                        .semantics { contentDescription = "Eraser" }.testTag("doodle-eraser"),
                    contentAlignment = Alignment.Center,
                ) { Icon(ChatIcons.Eraser, null, Modifier.size(20.dp), tint = if (erasing) c.accentText else c.text) }
            }
            Spacer(Modifier.weight(1f))
            extra()
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            INKS.forEach { k ->
                val on = k == ink && !erasing
                val scale by androidx.compose.animation.core.animateFloatAsState(if (on) 1.15f else 1f, social.hop.ui.components.PlayfulMotion.bouncy(), label = "ink")
                Box(
                    Modifier
                        .size(30.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(CircleShape)
                        .background(Color(k))
                        .border(if (on) 3.dp else 1.dp, if (on) c.text else c.hairline, CircleShape)
                        .clickable { haptics.select(); onInk(k) }
                        .semantics { contentDescription = "Colour" }
                        .testTag("doodle-ink"),
                )
            }
        }
    }
}

/**
 * Draw on a photo or a blank page: pens, colours, an eraser (it reveals the photo), undo, text
 * and stickers (tap where they go). [onSend] gets the finished picture.
 */
@Composable
internal fun DoodleEditor(
    background: Bitmap?,
    onSend: (Bitmap) -> Unit,
    onDismiss: () -> Unit,
    /** #124: the post composer keeps the strokes, so a doodle can be opened again and changed. */
    history: DoodleHistory = remember { DoodleHistory() },
    doneLabel: String = "Send",
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var version by remember { mutableIntStateOf(0) }
    val live = remember { mutableStateListOf<Pair<Float, Float>>() }
    var ink by remember { mutableStateOf(0xFFE8453C) }
    var width by remember { mutableIntStateOf(1) }
    var erasing by remember { mutableStateOf(false) }
    // Something to place with the next tap: a sticker, or text being written.
    var placing by remember { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    var stickers by remember { mutableStateOf(false) }
    val aspect = background?.let { it.width.toFloat() / it.height } ?: 0.75f
    fun current() = Stroke(live.toList(), ink, LiveCanvas.WIDTHS[width] * (if (erasing) 2f else 1f), erasing)
    FullScreen(onDismiss) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().testTag("doodle-editor")) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                HopIconButton(HopIcons.Close, "Discard", onDismiss)
                Text("Doodle", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
                HopIconButton(ChatIcons.Undo, "Undo", { if (history.undo()) { haptics.tick(); version++ } }, enabled = version >= 0 && history.size > 0, modifier = Modifier.testTag("doodle-undo"))
                PlayfulButton(
                    doneLabel,
                    {
                        haptics.send()
                        val w = background?.width?.coerceAtMost(1600) ?: 1200
                        val h = (w / aspect).toInt()
                        onSend(renderDoodle(w, h, background, history.strokes, history.marks))
                    },
                    Modifier.padding(end = 8.dp).testTag("doodle-send"),
                    tone = PlayfulTone.Accent,
                    small = true,
                    enabled = history.size > 0 || background != null,
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(Space.page), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .aspectRatio(aspect)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
                        .testTag("doodle-canvas"),
                ) {
                    background?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawInput(
                                enabled = true,
                                onTap = { o ->
                                    val p = placing ?: return@drawInput false
                                    history.add(DoodleMark(p, o.x, o.y, if (p.length <= 2) 0.12f else 0.07f, ink))
                                    placing = null
                                    haptics.tick()
                                    version++
                                    true
                                },
                                onStart = { live.clear(); live += it },
                                onMove = { live += it },
                                onEnd = { history.add(current()); live.clear(); version++ },
                            ),
                    ) {
                        version.let { }
                        drawStrokes(history.strokes + if (live.isEmpty()) emptyList() else listOf(current()))
                    }
                    Canvas(Modifier.fillMaxSize()) {
                        version.let { }
                        history.marks.forEach { m ->
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                textSize = m.size * size.width
                                color = m.color.toInt()
                                textAlign = android.graphics.Paint.Align.CENTER
                                isFakeBoldText = true
                                setShadowLayer(4f, 0f, 1f, 0x55000000)
                            }
                            drawContext.canvas.nativeCanvas.drawText(m.text, m.x * size.width, m.y * size.height + paint.textSize / 3, paint)
                        }
                    }
                }
                if (placing != null) {
                    Text(
                        "Tap where it goes",
                        style = HopTheme.type.callout,
                        color = c.background,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).background(c.text, CircleShape).padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
            ToolBar(
                ink, { ink = it; erasing = false }, width, { width = it; erasing = false }, erasing, { erasing = !erasing },
                tray = if (!stickers) null else {
                    {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            STICKERS.forEach { s ->
                                Box(
                                    Modifier.size(44.dp).clip(CircleShape).background(c.raised).clickable { placing = s; stickers = false; haptics.select() }.testTag("doodle-sticker"),
                                    contentAlignment = Alignment.Center,
                                ) { Text(s, fontSize = 22.sp) }
                            }
                        }
                    }
                },
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(c.raised).clickable { writing = true }.semantics { contentDescription = "Add text" }.testTag("doodle-text"),
                    contentAlignment = Alignment.Center,
                ) { Icon(ChatIcons.Text, null, Modifier.size(20.dp), tint = c.text) }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(if (stickers) c.accentSoft else c.raised).clickable { stickers = !stickers }.semantics { contentDescription = "Stickers" }.testTag("doodle-stickers"),
                    contentAlignment = Alignment.Center,
                ) { Text("😀", fontSize = 18.sp) }
            }
        }
        if (writing) {
            TextPrompt(onDone = { t -> writing = false; if (t.isNotBlank()) placing = t.trim() }, onDismiss = { writing = false })
        }
    }
}

@Composable
private fun TextPrompt(onDone: (String) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 360.dp).background(c.surface, RoundedCornerShape(24.dp)).padding(Space.l)) {
            Text("Add text", style = HopTheme.type.headline, color = c.text)
            Spacer(Modifier.height(Space.m))
            Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(12.dp)).padding(12.dp)) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it.replace("\n", " ").take(40) },
                    singleLine = true,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onDone(text) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("doodle-text-field"),
                )
            }
            Spacer(Modifier.height(Space.m))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PlayfulButton("Cancel", onDismiss, Modifier.weight(1f), tone = PlayfulTone.Soft)
                PlayfulButton("Place it", { onDone(text) }, Modifier.weight(1f).testTag("doodle-text-done"), tone = PlayfulTone.Accent, enabled = text.isNotBlank())
            }
        }
    }
}

// ---- Live canvas ------------------------------------------------------------------

/** The strokes on a live canvas card, if it reads. */
internal fun ChatItem.canvasStrokes(): List<Stroke>? =
    if (appCard == ChatAppKind.CANVAS && !removed) LiveCanvas.resolve(author.feed, apps) else null

/** The card in the chat: a live thumbnail of the canvas. */
@Composable
internal fun CanvasCard(strokes: List<Stroke>, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val people = strokes.map { it.author }.toSet().size
    Column(
        Modifier
            .widthIn(max = 240.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(c.surface)
            .border(1.dp, c.hairline, RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen)
            .padding(10.dp)
            .testTag("canvas-card"),
    ) {
        Box(Modifier.width(220.dp).aspectRatio(0.75f).clip(RoundedCornerShape(12.dp)).background(social.hop.ui.theme.Fixed.DoodlePaper)) {
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) { drawStrokes(strokes) }
            if (strokes.isEmpty()) Text("A blank page", style = HopTheme.type.caption, color = social.hop.ui.theme.Fixed.DoodleHint, modifier = Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.height(8.dp))
        Text("Live canvas", style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, modifier = Modifier.padding(horizontal = 4.dp))
        Text(
            if (people == 0) "Tap to draw together" else "$people drawing · tap to join in",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/**
 * Drawing together: strokes stream out in pieces while the finger moves, and everyone else's
 * appear as they arrive. Undo takes back my last stroke; the creator can wipe the page; Save
 * posts the picture to the chat.
 */
@Composable
internal fun LiveCanvasScreen(chat: String, item: ChatItem, me: FeedId?, onSave: (Bitmap) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val strokes = item.canvasStrokes() ?: run { LaunchedEffect(Unit) { onDismiss() }; return }
    val live = remember { mutableStateListOf<Pair<Float, Float>>() }
    var ink by remember { mutableStateOf(0xFF2F7DF6) }
    var width by remember { mutableIntStateOf(1) }
    var erasing by remember { mutableStateOf(false) }
    // The stroke being drawn: its id, how many pieces went, and up to which point.
    var strokeId by remember { mutableStateOf("") }
    var sentPieces by remember { mutableIntStateOf(0) }
    var sentUpTo by remember { mutableIntStateOf(0) }
    // My strokes sent but not yet back from the records, so they never flicker away.
    val mine = remember { mutableStateListOf<Stroke>() }
    LaunchedEffect(strokes) { mine.removeAll { s -> strokes.any { it.author == me && it.id == s.id && it.points.size >= s.points.size } } }
    fun current() = Stroke(live.toList(), ink, LiveCanvas.WIDTHS[width] * (if (erasing) 2f else 1f), erasing, strokeId, me.orEmpty())
    fun send(data: String) = scope.launch {
        runCatching { ChatApps.send(container, chat, item.id, ChatAppKind.STROKES, data) }.onFailure { container.toast(it.friendly()) }
    }
    fun flush(final: Boolean) {
        val pts = live.toList()
        if (pts.size - sentUpTo < (if (final) 1 else 2)) return
        val from = (sentUpTo - 1).coerceAtLeast(0)
        val stroke = current()
        LiveCanvas.split(pts.subList(from, pts.size)).forEach { piece ->
            if (piece.size >= 2 || (final && sentPieces == 0)) send(LiveCanvas.piece(strokeId, sentPieces++, stroke, piece))
        }
        sentUpTo = pts.size
    }
    // While drawing, a piece goes about every 300 ms.
    LaunchedEffect(strokeId) {
        if (strokeId.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(300)
            if (live.isEmpty()) break
            flush(final = false)
        }
    }
    FullScreen(onDismiss) {
        Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().testTag("canvas-screen")) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                HopIconButton(HopIcons.Close, "Close", onDismiss)
                Column(Modifier.weight(1f)) {
                    Text("Live canvas", style = HopTheme.type.headline, color = c.text)
                    Text("Everyone here draws on the same page", style = HopTheme.type.caption, color = c.secondary)
                }
                val myLast = (strokes.lastOrNull { it.author == me }?.id)
                HopIconButton(ChatIcons.Undo, "Undo my last stroke", { myLast?.let { haptics.tick(); send(LiveCanvas.undo(it)) } }, enabled = myLast != null, modifier = Modifier.testTag("canvas-undo"))
                PlayfulButton(
                    "Save",
                    { haptics.send(); onSave(renderDoodle(1200, 1600, null, strokes + mine, emptyList())) },
                    Modifier.padding(end = 8.dp).testTag("canvas-save"),
                    tone = PlayfulTone.Soft,
                    small = true,
                    enabled = strokes.isNotEmpty(),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(Space.page), contentAlignment = Alignment.Center) {
                Canvas(
                    Modifier
                        .aspectRatio(0.75f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawInput(
                            enabled = me != null,
                            onTap = { false },
                            onStart = { p ->
                                strokeId = social.hop.data.SharedLists.newId()
                                sentPieces = 0
                                sentUpTo = 0
                                live.clear()
                                live += p
                            },
                            onMove = { live += it },
                            onEnd = {
                                flush(final = true)
                                mine += current()
                                live.clear()
                                strokeId = ""
                            },
                        )
                        .testTag("canvas-board"),
                ) {
                    val shown = strokes.filterNot { s -> mine.any { it.id == s.id && s.author == me } }
                    drawStrokes(shown + mine + if (live.isEmpty()) emptyList() else listOf(current()))
                }
            }
            ToolBar(ink, { ink = it; erasing = false }, width, { width = it; erasing = false }, erasing, { erasing = !erasing }) {
                if (item.fromMe) {
                    PlayfulButton("Wipe", { haptics.longPress(); send(LiveCanvas.clear()) }, Modifier.testTag("canvas-clear"), tone = PlayfulTone.Soft, small = true, enabled = strokes.isNotEmpty())
                }
            }
        }
    }
}

/** Colour helper for the editor. */
internal fun Long.asColor(): Int = Color(this).toArgb()

/** A doodle to open in a chat's editor (blank, or on a picked photo). */
internal object DoodleOpen {
    data class Ask(val chat: String, val background: Bitmap?)

    private val _pending = kotlinx.coroutines.flow.MutableStateFlow<Ask?>(null)
    val pending: kotlinx.coroutines.flow.StateFlow<Ask?> = _pending

    fun request(chat: String, background: Bitmap?) {
        _pending.value = Ask(chat, background)
    }

    fun clear() {
        _pending.value = null
    }
}

/** '+' → Doodle: a blank page or a photo. */
@Composable
internal fun DoodleStartSheet(onBlank: () -> Unit, onPhoto: () -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    social.hop.ui.components.HopSheet(onDismiss = onDismiss, tag = "doodle-start") {
        Text("Doodle", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(bottom = Space.s))
        listOf(Triple("A blank page", "doodle-blank", onBlank), Triple("On a photo", "doodle-photo", onPhoto)).forEach { (t, tag, on) ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = on).padding(vertical = 14.dp, horizontal = 4.dp).testTag(tag),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (tag == "doodle-blank") ChatIcons.Brush else HopIcons.Photo, null, Modifier.size(20.dp), tint = c.text)
                Spacer(Modifier.width(14.dp))
                Text(t, style = HopTheme.type.body, color = c.text)
            }
        }
        Spacer(Modifier.height(Space.s))
    }
}
