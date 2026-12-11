package social.hop.ui.compose

import social.hop.media.height
import social.hop.media.width
import social.hop.media.asImageBitmap
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import social.hop.data.hopLength
import social.hop.data.model.Limits
import social.hop.media.CropSpec
import social.hop.media.MediaCrop
import social.hop.ui.common.ImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CharacterRing
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.photo.PhotoRatio
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import kotlinx.coroutines.launch

private val SEGMENT = 64.dp

/** "Post | Media" at the top of the composer; the ink pill slides to the chosen side. */
@Composable
internal fun ModeSwitch(mode: ComposeMode, onPick: (ComposeMode) -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val x by animateDpAsState(
        if (mode == ComposeMode.Post) 0.dp else SEGMENT,
        if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "mode",
    )
    Box(
        Modifier
            .height(32.dp)
            .border(1.dp, c.hairline, CircleShape)
            .padding(2.dp)
            .testTag("compose-mode"),
    ) {
        Box(Modifier.offset(x = x).size(SEGMENT, 28.dp).background(c.text, CircleShape))
        Row {
            ComposeMode.entries.forEach { m ->
                val on = m == mode
                Box(
                    Modifier
                        .size(SEGMENT, 28.dp)
                        .clip(CircleShape)
                        .clickable(remember { MutableInteractionSource() }, null) { if (!on) onPick(m) }
                        .semantics { contentDescription = if (on) "${m.name}, selected" else m.name }
                        .testTag("mode-${m.name.lowercase()}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.name, style = HopTheme.type.label, color = if (on) c.background else c.secondary)
                }
            }
        }
    }
}

/**
 * Media mode: pick up to four photos (or take one), choose one shape for the post, move and zoom each photo inside
 * it, put them in order, then add a caption, an album and whether to share quietly.
 */
@Composable
internal fun MediaComposer(
    state: ComposeState,
    field: TextFieldValue,
    onField: (TextFieldValue) -> Unit,
    pickers: ImagePickers,
    onRemove: (Long) -> Unit,
    onMove: (Int, Int) -> Unit,
    onSelect: (Long) -> Unit,
    onRatio: (PhotoRatio) -> Unit,
    onCrop: (Long, CropSpec) -> Unit,
    onAlbum: (String) -> Unit,
    onQuiet: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("media-composer")) {
        val item = state.selectedItem
        if (item == null) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Share media", style = HopTheme.type.title, color = c.text)
                Text(
                    "Up to ${Limits.IMAGES_PER_POST} photos in one shape. Move and zoom each one to frame it. It shows in the Media tab of your profile.",
                    style = HopTheme.type.callout, color = c.secondary,
                    modifier = Modifier.padding(top = 6.dp, bottom = Space.l),
                    textAlign = TextAlign.Center,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Choose photos", { pickers.pick(state.roomForMedia) }, style = ButtonStyle.Ink, leading = HopIcons.Photo, modifier = Modifier.weight(1f).testTag("pick-photos"))
                    PillButton("Take photo", pickers.takePhoto, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.weight(1f).testTag("take-photo"))
                }
            }
        } else {
            CropEditor(item, state.ratio, onCrop = { onCrop(item.key, it) })
            Text(
                if (state.media.size > 1) "Drag to move, pinch to zoom. Hold a photo below to reorder." else "Drag to move, pinch to zoom.",
                style = HopTheme.type.caption, color = c.tertiary,
                modifier = Modifier.fillMaxWidth().padding(top = Space.s, start = Space.page, end = Space.page),
                textAlign = TextAlign.Center,
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.m),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                PhotoRatio.entries.forEach { r ->
                    PillButton(
                        r.label, { onRatio(r) }, small = true,
                        style = if (state.ratio == r) ButtonStyle.Ink else ButtonStyle.Outline,
                        modifier = Modifier.testTag("ratio-${r.name.lowercase()}"),
                    )
                }
            }
            MediaStrip(state, pickers, onRemove, onMove, onSelect)
            Hairline()
            Box(Modifier.fillMaxWidth().padding(Space.page)) {
                if (field.text.isEmpty()) Text("Write a caption…", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    value = field,
                    onValueChange = onField,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("photo-caption"),
                )
            }
            val len = field.text.trim().hopLength()
            if (len > Limits.POST_MAX_CHARS * 0.8) {
                Box(Modifier.fillMaxWidth().padding(end = Space.page, bottom = Space.s), contentAlignment = Alignment.CenterEnd) {
                    CharacterRing(len, Limits.POST_MAX_CHARS)
                }
            }
            Hairline()
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s)) {
                Box {
                    if (state.album.isEmpty()) Text("Album (optional)", style = HopTheme.type.callout, color = c.tertiary)
                    BasicTextField(
                        state.album, onAlbum,
                        singleLine = true,
                        textStyle = HopTheme.type.callout.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("photo-album"),
                    )
                }
                if (state.albums.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        state.albums.forEach { name ->
                            PillButton(
                                name, { onAlbum(if (state.album == name) "" else name) }, small = true,
                                style = if (state.album == name) ButtonStyle.Ink else ButtonStyle.Outline,
                                modifier = Modifier.testTag("album-suggest-$name"),
                            )
                        }
                    }
                }
            }
            Hairline()
            social.hop.ui.settings.SettingsSwitchRow(
                "Share quietly",
                "Only on your profile, in Media. It stays out of everyone's Home.",
                checked = state.quiet,
                tag = "photo-quiet",
                onChange = onQuiet,
            )
            // profile: a private profile's media is sealed to friends (#76).
            if (state.privateProfile) social.hop.ui.profile.PrivateNote("Only your friends will see this. Your profile is private.")
            Box(Modifier.navigationBarsPadding().height(Space.l))
        }
    }
}

/** The selected photo in the post's frame: drag to move it, pinch to zoom. What shows here is what is shared. */
@Composable
private fun CropEditor(item: MediaItem, ratio: PhotoRatio, onCrop: (CropSpec) -> Unit) {
    val c = HopTheme.colors
    val frame = ratio.value ?: item.aspect
    val image = remember(item.bitmap) { item.bitmap.asImageBitmap() }
    val current by rememberUpdatedState(item.crop)
    val update by rememberUpdatedState(onCrop)
    var touching by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().heightIn(max = 460.dp).background(c.raised),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            Modifier
                .aspectRatio(frame.coerceIn(0.2f, 5f))
                .clipToBounds()
                .testTag("crop-frame"),
        ) {
            val viewW = with(LocalDensity.current) { maxWidth.toPx() }
            val guide = HopTheme.colors.onStage.copy(alpha = 0.55f)
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(item.key, frame, viewW) {
                        awaitTouches({ touching = it }) {
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                update(MediaCrop.transform(item.bitmap.width, item.bitmap.height, frame, current, viewW, pan.x, pan.y, zoom, centroid.x, centroid.y))
                            }
                        }
                    }
                    .semantics { contentDescription = "Photo crop. Drag to move, pinch to zoom." },
            ) {
                val p = MediaCrop.placement(item.bitmap.width, item.bitmap.height, frame, item.crop, size.width)
                drawImage(
                    image,
                    dstOffset = IntOffset(p[0].toInt(), p[1].toInt()),
                    dstSize = IntSize(p[2].toInt().coerceAtLeast(1), p[3].toInt().coerceAtLeast(1)),
                )
                if (touching) {
                    // Thirds, while moving: a guide for framing.
                    val line = guide
                    for (k in 1..2) {
                        val x = size.width * k / 3f
                        val y = size.height * k / 3f
                        drawLine(line, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                }
            }
        }
    }
}

/** Runs [block] and reports through [onTouch] whether a finger is down, for the framing guide. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.awaitTouches(
    onTouch: (Boolean) -> Unit,
    block: suspend androidx.compose.ui.input.pointer.PointerInputScope.() -> Unit,
) {
    kotlinx.coroutines.coroutineScope {
        launch {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    onTouch(e.changes.any { it.pressed })
                }
            }
        }
        block()
    }
}

private val THUMB = 72.dp
private val GAP = 8.dp

/** The photos in order: tap one to frame it, hold and drag to reorder, × to remove, + to add more. */
@Composable
private fun MediaStrip(
    state: ComposeState,
    pickers: ImagePickers,
    onRemove: (Long) -> Unit,
    onMove: (Int, Int) -> Unit,
    onSelect: (Long) -> Unit,
) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    val stepPx = with(LocalDensity.current) { (THUMB + GAP).toPx() }
    val items by rememberUpdatedState(state.media)
    var dragKey by remember { mutableStateOf<Long?>(null) }
    var dragDx by remember { mutableFloatStateOf(0f) }
    val selected = state.selectedItem?.key
    LazyRow(
        Modifier.fillMaxWidth().testTag("media-strip"),
        contentPadding = PaddingValues(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(GAP),
    ) {
        itemsIndexed(state.media, key = { _, m -> m.key }) { i, m ->
            val dragging = m.key == dragKey
            Box(
                Modifier
                    .then(if (dragging) Modifier.zIndex(1f) else Modifier.animateItem())
                    .graphicsLayer {
                        if (dragging) {
                            translationX = dragDx
                            scaleX = 1.08f
                            scaleY = 1.08f
                        }
                    }
                    .size(THUMB)
                    .pointerInput(m.key) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragKey = m.key; dragDx = 0f; haptics.longPress() },
                            onDrag = { change, amount ->
                                change.consume()
                                dragDx += amount.x
                                val from = items.indexOfFirst { it.key == m.key }
                                if (from >= 0) {
                                    val (to, left) = Reorder.step(from, items.size, dragDx, stepPx)
                                    if (to != from) {
                                        onMove(from, to)
                                        dragDx = left
                                        haptics.select()
                                    }
                                }
                            },
                            onDragEnd = { dragKey = null; dragDx = 0f },
                            onDragCancel = { dragKey = null; dragDx = 0f },
                        )
                    }
                    .testTag("media-thumb-$i"),
            ) {
                val bmp = remember(m.bitmap) { m.bitmap.asImageBitmap() }
                val shape = RoundedCornerShape(10.dp)
                Image(
                    bmp, "Photo ${i + 1}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape)
                        .border(if (m.key == selected) 2.dp else 1.dp, if (m.key == selected) c.text else c.hairline, shape)
                        .clickable { onSelect(m.key) },
                )
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(HopTheme.colors.mediaScrim)
                        .clickable { haptics.select(); onRemove(m.key) }
                        .semantics { contentDescription = "Remove photo ${i + 1}" }
                        .testTag("remove-photo-$i"),
                    contentAlignment = Alignment.Center,
                ) { Icon(HopIcons.Close, null, Modifier.size(12.dp), tint = HopTheme.colors.onStage) }
            }
        }
        if (state.roomForMedia > 0) {
            item("add") {
                Box(
                    Modifier
                        .animateItem()
                        .size(THUMB)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, c.hairline, RoundedCornerShape(10.dp))
                        .clickable { pickers.pick(state.roomForMedia) }
                        .semantics { contentDescription = "Add photos" }
                        .testTag("add-more"),
                    contentAlignment = Alignment.Center,
                ) { Icon(HopIcons.Plus, null, Modifier.size(22.dp), tint = c.secondary) }
            }
            item("camera") {
                Box(
                    Modifier
                        .animateItem()
                        .size(THUMB)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, c.hairline, RoundedCornerShape(10.dp))
                        .clickable { pickers.takePhoto() }
                        .semantics { contentDescription = "Take a photo" }
                        .testTag("add-camera"),
                    contentAlignment = Alignment.Center,
                ) { Icon(HopIcons.Camera, null, Modifier.size(22.dp), tint = c.secondary) }
            }
        }
    }
}
