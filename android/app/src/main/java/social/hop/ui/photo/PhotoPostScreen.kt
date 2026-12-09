package social.hop.ui.photo

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits
import social.hop.media.ImageCodec
import social.hop.ui.LocalNavigator
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** The shapes a photo post can take. [value] is width over height; null keeps each photo as it is. */
enum class PhotoRatio(val label: String, val value: Float?) {
    Original("Original", null),
    Square("Square", 1f),
    Portrait("Portrait 4:5", 0.8f),
    Landscape("Landscape 16:9", 16f / 9f),
}

object PhotoCrop {
    /** The largest centred rectangle of [ratio] (width / height) inside a [w] x [h] image: x, y, width, height. */
    fun centerRect(w: Int, h: Int, ratio: Float): IntArray {
        if (w <= 0 || h <= 0 || ratio <= 0f) return intArrayOf(0, 0, w.coerceAtLeast(0), h.coerceAtLeast(0))
        val cw: Int
        val ch: Int
        if (w.toFloat() / h > ratio) {
            ch = h
            cw = (h * ratio).toInt().coerceIn(1, w)
        } else {
            cw = w
            ch = (w / ratio).toInt().coerceIn(1, h)
        }
        return intArrayOf((w - cw) / 2, (h - ch) / 2, cw, ch)
    }

    /** Crops to [ratio] around the centre; null keeps the photo whole. */
    fun apply(src: Bitmap, ratio: Float?): Bitmap {
        if (ratio == null) return src
        val r = centerRect(src.width, src.height, ratio)
        return Bitmap.createBitmap(src, r[0], r[1], r[2], r[3])
    }
}

data class Picked(val key: Long, val bitmap: Bitmap)

data class PhotoPostState(
    val picked: List<Picked> = emptyList(),
    val ratio: PhotoRatio = PhotoRatio.Original,
    val caption: String = "",
    /** The album to put the photo in (blank for none), and the ones I already have. */
    val album: String = "",
    val albums: List<String> = emptyList(),
    /** Profile only: not in followers' Home. */
    val quiet: Boolean = false,
    val sharing: Boolean = false,
    val shared: Boolean = false,
) {
    val room: Int get() = Limits.IMAGES_PER_POST - picked.size
    val canShare: Boolean get() = picked.isNotEmpty() && !sharing
}

class PhotoPostViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(PhotoPostState())
    val state = _state.asStateFlow()
    private var nextKey = 0L

    init {
        viewModelScope.launch {
            runCatching { container.backend.photoAlbums(container.backend.me().feed) }
                .onSuccess { list -> _state.update { it.copy(albums = list.map { a -> a.name }) } }
        }
    }

    fun add(bitmaps: List<Bitmap>) = _state.update { s ->
        s.copy(picked = s.picked + bitmaps.take(s.room.coerceAtLeast(0)).map { Picked(nextKey++, ImageCodec.scaleToFit(it, PREVIEW_EDGE)) })
    }

    fun remove(key: Long) = _state.update { s -> s.copy(picked = s.picked.filterNot { it.key == key }) }
    fun ratio(r: PhotoRatio) = _state.update { it.copy(ratio = r) }
    fun caption(v: String) = _state.update { it.copy(caption = v.take(Limits.POST_MAX_CHARS)) }
    fun quiet(on: Boolean) = _state.update { it.copy(quiet = on) }
    fun album(v: String) = _state.update { it.copy(album = v.replace("\n", "").take(Limits.ALBUM_NAME_MAX)) }
    fun toast(msg: String) = container.toast(msg)

    fun share() {
        val s = _state.value
        if (!s.canShare) return
        _state.update { it.copy(sharing = true) }
        viewModelScope.launch {
            runCatching {
                val inputs: List<ImageInput> = withContext(Dispatchers.Default) {
                    s.picked.map { ImageCodec.postImage(PhotoCrop.apply(it.bitmap, s.ratio.value)) }
                }
                container.backend.postPhoto(s.caption.trim(), inputs, s.quiet)
            }
                .onSuccess { post ->
                    val album = social.hop.ui.profile.cleanAlbumName(s.album)
                    val filed = album == null || runCatching { container.backend.setPhotoAlbum(post.id, album) }.isSuccess
                    _state.update { it.copy(sharing = false, shared = true) }
                    container.toast(if (filed) "Shared" else "Shared, but it couldn't be added to the album")
                }
                .onFailure { e -> _state.update { it.copy(sharing = false) }; container.toast(e.friendly()) }
        }
    }

    private companion object {
        const val PREVIEW_EDGE = 1600
    }
}

/** Photo-first posting: pick up to four photos, crop them all to one shape, add a caption, share. */
@Composable
fun PhotoPostScreen() {
    val vm = hopViewModel { PhotoPostViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.shared) { if (state.shared) nav.back() }
    val pickers = rememberImagePickers(maxEdge = Limits.IMAGE_LONG_EDGE * 2, onImages = vm::add, onError = vm::toast)

    Column(Modifier.fillMaxSize().background(c.background).imePadding()) {
        HopTopBar("New photo", onBack = nav::back, actions = {
            PillButton(
                if (state.sharing) "Sharing" else "Share", vm::share,
                small = true, style = ButtonStyle.Accent, enabled = state.canShare,
                modifier = Modifier.padding(end = 8.dp).testTag("share-photo"),
            )
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (state.picked.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Share a photo", style = HopTheme.type.title, color = c.text)
                    Text(
                        "Up to ${Limits.IMAGES_PER_POST}, cropped to one shape. It appears in the Photos tab of your profile.",
                        style = HopTheme.type.callout, color = c.secondary,
                        modifier = Modifier.padding(top = 6.dp, bottom = Space.l),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        PillButton("Choose photos", { pickers.pick(state.room) }, style = ButtonStyle.Ink, leading = HopIcons.Photo, modifier = Modifier.testTag("pick-photos"))
                        PillButton("Take photo", pickers.takePhoto, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.testTag("take-photo"))
                    }
                }
            } else {
                Preview(state, onRemove = vm::remove)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.page, vertical = Space.m),
                    horizontalArrangement = Arrangement.spacedBy(Space.s),
                ) {
                    PhotoRatio.entries.forEach { r ->
                        PillButton(
                            r.label, { vm.ratio(r) }, small = true,
                            style = if (state.ratio == r) ButtonStyle.Ink else ButtonStyle.Outline,
                            modifier = Modifier.testTag("ratio-${r.name.lowercase()}"),
                        )
                    }
                    if (state.room > 0) {
                        PillButton("Add", { pickers.pick(state.room) }, small = true, style = ButtonStyle.Quiet, leading = HopIcons.Plus, modifier = Modifier.testTag("add-more"))
                    }
                }
                Hairline()
                Box(Modifier.fillMaxWidth().padding(Space.page)) {
                    if (state.caption.isEmpty()) Text("Write a caption…", style = HopTheme.type.body, color = c.tertiary)
                    BasicTextField(
                        state.caption, vm::caption,
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().height(96.dp).testTag("photo-caption"),
                    )
                }
                Hairline()
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s)) {
                    Box {
                        if (state.album.isEmpty()) Text("Album (optional)", style = HopTheme.type.callout, color = c.tertiary)
                        BasicTextField(
                            state.album, vm::album,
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
                                PillButton(name, { vm.album(name) }, small = true, style = if (state.album == name) ButtonStyle.Ink else ButtonStyle.Outline, modifier = Modifier.testTag("album-suggest-$name"))
                            }
                        }
                    }
                }
                Hairline()
                social.hop.ui.settings.SettingsSwitchRow(
                    "Share quietly",
                    "Only on your profile, not in your followers' Home. They still see it on your profile, or with Home set to Photos.",
                    checked = state.quiet,
                    tag = "photo-quiet",
                    onChange = vm::quiet,
                )
                if (state.caption.length > Limits.POST_MAX_CHARS * 0.8) {
                    Text(
                        "${Limits.POST_MAX_CHARS - state.caption.length}",
                        style = HopTheme.type.numeric, color = c.secondary,
                        modifier = Modifier.align(Alignment.End).padding(end = Space.page),
                    )
                }
            }
        }
    }
}

@Composable
private fun Preview(state: PhotoPostState, onRemove: (Long) -> Unit) {
    val c = HopTheme.colors
    val pager = rememberPagerState { state.picked.size }
    // Original: the box takes the first photo's shape (kept within 1:2 to 2:1) and photos are shown whole.
    val first = state.picked.firstOrNull()?.bitmap
    val boxRatio = state.ratio.value ?: ((first?.let { it.width.toFloat() / it.height } ?: 1f).coerceIn(0.5f, 2f))
    val scale = if (state.ratio.value == null) ContentScale.Fit else ContentScale.Crop
    Box(Modifier.fillMaxWidth().aspectRatio(boxRatio).background(c.raised)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { state.picked.getOrNull(it)?.key ?: it }) { page ->
            val p = state.picked.getOrNull(page) ?: return@HorizontalPager
            Box(Modifier.fillMaxSize()) {
                // Crop matches PhotoCrop.centerRect: the same centred window the encoder cuts.
                Image(
                    p.bitmap.asImageBitmap(), "Photo ${page + 1}",
                    contentScale = scale, modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .size(32.dp)
                        .background(Color(0x99111214), CircleShape)
                        .clickable { onRemove(p.key) }
                        .semantics { contentDescription = "Remove photo ${page + 1}" }
                        .testTag("remove-photo-$page"),
                    contentAlignment = Alignment.Center,
                ) { Icon(HopIcons.Close, null, Modifier.size(16.dp), tint = Color.White) }
            }
        }
        if (state.picked.size > 1) {
            Text(
                "${pager.currentPage + 1}/${state.picked.size}",
                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(10.dp)
                    .background(Color(0x99111214), CircleShape)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}
