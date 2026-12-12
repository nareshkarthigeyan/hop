package social.hop.ui.compose

import social.hop.platform.DeviceWords
import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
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
import social.hop.data.hopLength
import social.hop.data.model.ImageInput
import social.hop.data.model.Limits
import social.hop.data.model.PollLimits
import social.hop.data.feed.Draft
import social.hop.data.feed.PollDraft
import androidx.compose.ui.backhandler.BackHandler
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost
import social.hop.media.ImageCodec
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CharacterRing
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.ImageShape
import social.hop.ui.components.PillButton
import social.hop.ui.components.QuoteCard
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

data class ComposeState(
    val text: String = "",
    val me: Profile? = null,
    val replyTo: Post? = null,
    val quote: Post? = null,
    val sending: Boolean = false,
    val sent: Boolean = false,
    val images: List<Attachment> = emptyList(),
    /** Caret position in [text]. */
    val cursor: Int = text.length,
    /** People who can be tagged: follows and followers. */
    val people: List<Profile> = emptyList(),
    /** Set while writing a poll: [text] is its question. */
    val poll: PollDraft? = null,
    /** The draft this compose resumes or was saved as. */
    val draftId: String? = null,
    /** Saved drafts, offered from an empty composer. */
    val draftCount: Int = 0,
    /** Auto-thread: posts after the first, each sent as a reply to the one before. */
    val more: List<String> = emptyList(),
    /** Which post of the thread has the caret (0 = the first), and where; [focusTick] re-asks for focus. */
    val focusPart: Int = 0,
    val partCursor: Int = 0,
    val focusTick: Int = 0,
    /** Post or Media; [switchable] is false for replies and quotes, which are posts only. */
    val mode: ComposeMode = ComposeMode.Post,
    val switchable: Boolean = true,
    /** Media mode: the photos in order, the one being cropped, and the post's shape. [text] is the caption. */
    val media: List<MediaItem> = emptyList(),
    val selected: Long? = null,
    val ratio: social.hop.ui.photo.PhotoRatio = social.hop.ui.photo.PhotoRatio.Original,
    /** Media mode: the album to put it in (blank for none), the ones I already have, and "share quietly". */
    val album: String = "",
    val albums: List<String> = emptyList(),
    val quiet: Boolean = false,
    /** profile: my profile is private (#76), so media goes to friends only. */
    val privateProfile: Boolean = false,
    /** #124: the doodle canvas is open. */
    val doodling: Boolean = false,
    /** karma: the longest post I may write, which grows with my tier. */
    val postLimit: Int = Limits.POST_MAX_CHARS,
    /** karma: my tier, for what to say when I run out of room. */
    val tier: social.hop.data.model.KarmaTier = social.hop.data.model.KarmaTier.Bronze,
) {
    /** #124: the doodle attached to the post, if any (one at a time). */
    val doodle: Attachment? get() = images.firstOrNull { it.doodle }
    /** A doodle goes on a new post, a reply or a quote, as one of its pictures (not with a poll). */
    val canDoodle: Boolean get() = !isMedia && poll == null && (roomForImages > 0 || doodle != null)

    val parts: List<String> get() = listOf(text) + more
    val isMedia: Boolean get() = mode == ComposeMode.Media
    /** Threads are for plain posts and replies; a poll stays one post, and a caption is one post. */
    val canThread: Boolean get() = poll == null && !isMedia
    val mention: ActiveMention? get() = MentionSuggest.active(text, cursor)
    val suggestions: List<Profile>
        get() = mention?.let { MentionSuggest.rank(people, it.query, first = replyTo?.author?.feed) } ?: emptyList()

    val length: Int get() = text.trim().hopLength()
    val encoding: Boolean get() = images.any { it.input == null }
    val limit: Int get() = if (poll != null && !isMedia) PollLimits.QUESTION_MAX else postLimit

    /**
     * karma: what to say when the room runs out, if more can be earned. Only
     * once they are at the limit, and never for a poll question, whose limit
     * is the poll's own.
     */
    val roomHint: String?
        get() = if (poll != null && !isMedia || length < limit) null
        else social.hop.data.model.KarmaMath.roomHint(tier)
    val pollReady: Boolean
        get() = poll != null && poll.options.size in PollLimits.MIN_OPTIONS..PollLimits.MAX_OPTIONS &&
            poll.options.all { it.isNotBlank() && it.trim().hopLength() <= PollLimits.OPTION_MAX }
    val canSend: Boolean
        get() = if (isMedia) !sending && media.isNotEmpty() && text.trim().hopLength() <= limit else canSendPost
    private val canSendPost: Boolean
        get() = !sending && !encoding && text.trim().hopLength() <= limit && more.all { it.trim().hopLength() <= limit } &&
            if (poll != null) text.isNotBlank() && pollReady else (text.isNotBlank() || images.isNotEmpty())
    /** Polls are for new posts, not replies or quotes. */
    val canPoll: Boolean get() = replyTo == null && quote == null && images.isEmpty()
    val roomForImages: Int get() = Limits.IMAGES_PER_POST - images.size
    val roomForMedia: Int get() = Limits.IMAGES_PER_POST - media.size
    val selectedItem: MediaItem? get() = media.firstOrNull { it.key == selected } ?: media.firstOrNull()

    /** Picked pictures that switching to [to] would leave behind (they can't move between the two modes). */
    fun leftBehind(to: ComposeMode): Int = when {
        to == mode -> 0
        to == ComposeMode.Media -> images.size
        else -> media.size
    }
}

/** An image in the composer: shown at once, encoded to WebP in the background. */
data class Attachment(
    val key: Long,
    val thumb: Bitmap,
    val input: ImageInput? = null,
    /** #124: drawn in the composer; tapping it opens the canvas again. */
    val doodle: Boolean = false,
)

class ComposeViewModel(
    private val container: AppContainer,
    replyTo: String?,
    quote: String?,
    draftId: String? = null,
    /** Open in Media mode (the profile's "Share media", Routes.NEW_PHOTO). */
    startInMedia: Boolean = false,
) : ViewModel() {
    private val draft = draftId?.let { container.feedLocal.draft(it) }
    private val replyToId: String? = draft?.replyTo ?: replyTo
    private val quoteId: String? = draft?.quote ?: quote
    private val _state = MutableStateFlow(
        ComposeState(
            text = draft?.text.orEmpty(),
            poll = draft?.poll,
            more = draft?.more.orEmpty(),
            draftId = draft?.id,
            draftCount = container.feedLocal.state.value.drafts.size,
            switchable = replyToId == null && quoteId == null,
            mode = if (startInMedia && replyToId == null && quoteId == null) ComposeMode.Media else ComposeMode.Post,
        ),
    )
    val state = _state.asStateFlow()

    init {
        // growth: a share from another app ("Share to Hop → New post") fills a new post.
        if (replyToId == null && quoteId == null) social.hop.ui.share.ShareDraft.applyTo(container, viewModelScope, ::onText, ::addImages)
        // #124: a saved draft's doodle comes back as its picture.
        if (draft?.doodle == true) {
            viewModelScope.launch {
                val bmp = withContext(Dispatchers.IO) { container.doodleDrafts.load(draft.id) } ?: return@launch
                doodleBase = bmp
                setDoodle(bmp, fromDraft = true)
            }
        }
        viewModelScope.launch {
            val me = runCatching { container.backend.me() }.getOrNull()
            val reply = replyToId?.let { id -> runCatching { container.backend.thread(id).post }.getOrNull() }
            val quote = quoteId?.let { id -> runCatching { container.backend.thread(id).post }.getOrNull() }
            _state.update { it.copy(me = me, replyTo = reply, quote = quote) }
            // karma: how much room my tier gives me to write.
            val limit = runCatching { container.backend.myPostLimit() }.getOrDefault(Limits.POST_MAX_CHARS)
            val tier = if (me == null) social.hop.data.model.KarmaTier.Bronze
            else runCatching { container.backend.karma(me.feed).tier }.getOrDefault(social.hop.data.model.KarmaTier.Bronze)
            _state.update { it.copy(postLimit = limit, tier = tier) }
            // Tagging works on whoever is a follow or follower; the reply's author is always on offer.
            val people = if (me == null) emptyList() else runCatching {
                container.backend.following(me.feed) + container.backend.followers(me.feed)
            }.getOrDefault(emptyList())
            _state.update { s -> s.copy(people = (listOfNotNull(reply?.author) + people).distinctBy { it.feed }) }
            // Album names to suggest in Media mode.
            if (me != null && _state.value.switchable) {
                runCatching { container.backend.photoAlbums(me.feed) }
                    .onSuccess { list -> _state.update { it.copy(albums = list.map { a -> a.name }.filterNot { n -> social.hop.ui.profile.isUnnamedAlbum(n) }) } } // albums without a name have nothing to type
                runCatching { container.backend.profilePrivate(me.feed) }.onSuccess { on -> _state.update { it.copy(privateProfile = on) } } // profile
            }
        }
    }

    // ---- Media mode ------------------------------------------------------------

    /** Switches between Post and Media. The text stays (it becomes the caption); pictures that can't move are dropped. */
    fun setMode(to: ComposeMode) = _state.update { s ->
        if (!s.switchable || s.mode == to) return@update s
        when (to) {
            ComposeMode.Media -> s.copy(mode = to, images = emptyList())
            ComposeMode.Post -> s.copy(mode = to, media = emptyList(), selected = null)
        }
    }

    fun addMedia(bitmaps: List<Bitmap>) = _state.update { s ->
        val added = bitmaps.take(s.roomForMedia.coerceAtLeast(0)).map { MediaItem(nextKey++, ImageCodec.scaleToFit(it, MEDIA_EDGE)) }
        if (added.isEmpty()) s else s.copy(media = s.media + added, selected = added.first().key)
    }

    fun removeMedia(key: Long) = _state.update { s ->
        val i = s.media.indexOfFirst { it.key == key }
        if (i < 0) return@update s
        val left = s.media.filterNot { it.key == key }
        s.copy(media = left, selected = if (s.selected == key) left.getOrNull(i.coerceAtMost(left.lastIndex))?.key else s.selected)
    }

    fun moveMedia(from: Int, to: Int) = _state.update { s -> s.copy(media = Reorder.moved(s.media, from, to)) }
    fun selectMedia(key: Long) = _state.update { it.copy(selected = key) }
    fun setRatio(r: social.hop.ui.photo.PhotoRatio) = _state.update { it.copy(ratio = r) }
    fun setCrop(key: Long, crop: social.hop.media.CropSpec) = _state.update { s ->
        s.copy(media = s.media.map { if (it.key == key) it.copy(crop = crop) else it })
    }
    fun setQuiet(on: Boolean) = _state.update { it.copy(quiet = on) }
    fun setAlbum(v: String) = _state.update { it.copy(album = v.replace("\n", "").take(Limits.ALBUM_NAME_MAX)) }

    private fun shareMedia(s: ComposeState) {
        _state.update { it.copy(sending = true) }
        viewModelScope.launch {
            runCatching {
                // Crop and encode off the main thread.
                val inputs: List<ImageInput> = withContext(Dispatchers.Default) {
                    s.media.map { m ->
                        val ratio = s.ratio.value ?: m.aspect
                        ImageCodec.postImage(ImageCodec.crop(m.bitmap, social.hop.media.MediaCrop.pixels(m.bitmap.width, m.bitmap.height, ratio, m.crop)))
                    }
                }
                container.backend.postPhoto(s.text.trim(), inputs, s.quiet)
            }
                .onSuccess { post ->
                    val album = social.hop.ui.profile.cleanAlbumName(s.album)
                    val filed = album == null || runCatching { container.backend.setPhotoAlbum(post.id, album) }.isSuccess
                    s.draftId?.let(container.feedLocal::deleteDraft)
                    container.toast(if (filed) "Shared" else "Shared, but it couldn't be added to the album")
                    _state.update { it.copy(sending = false, sent = true) }
                }
                .onFailure { e ->
                    _state.update { it.copy(sending = false) }
                    container.toast(e.friendly())
                }
        }
    }

    fun onText(text: String, cursor: Int = text.length, composing: Boolean = false) = onPart(0, text, cursor, composing)

    /**
     * Typing in post [i] of the thread. Past the limit, the overflow flows into the next post
     * (a new one at the end if needed) and the caret follows it, so writing never stops.
     */
    fun onPart(i: Int, text: String, cursor: Int = text.length, composing: Boolean = false) = _state.update { s ->
        val parts = s.parts.toMutableList().also { it[i] = text }
        // Only once the keyboard has finished the word: moving text it is still composing
        // makes it re-type the word in the wrong post.
        val flowing = s.canThread && !composing && cursor >= text.length - 1
        val (out, moved) = if (flowing) AutoThread.flow(parts, s.limit, i) else parts to null
        val next = if (moved != null) {
            val before = s.parts.getOrNull(moved).orEmpty()
            val after = out[moved]
            (if (before.isBlank()) after.length else after.length - before.length - 1).coerceIn(0, after.length)
        } else 0
        val first = out[0]
        s.copy(
            text = first,
            cursor = if (i == 0 && moved == null) cursor.coerceIn(0, first.length) else s.cursor.coerceIn(0, first.length),
            more = out.drop(1),
            focusPart = moved ?: i,
            partCursor = if (moved != null) next else cursor,
            focusTick = if (moved != null) s.focusTick + 1 else s.focusTick,
        )
    }

    fun focusPart(i: Int) = _state.update { if (it.focusPart == i) it else it.copy(focusPart = i) }

    /** "+": a new empty post at the end of the thread, focused. */
    fun addPart() = _state.update { s ->
        if (!s.canThread || s.parts.last().isBlank()) s
        else s.copy(more = s.more + "", focusPart = s.more.size + 1, partCursor = 0, focusTick = s.focusTick + 1)
    }

    /** Removes post [i] (not the first); the caret goes to the end of the one before. */
    fun removePart(i: Int) = _state.update { s ->
        if (i <= 0 || i > s.more.size) return@update s
        val more = s.more.toMutableList().also { it.removeAt(i - 1) }
        val prev = (listOf(s.text) + more)[i - 1]
        s.copy(more = more, focusPart = i - 1, partCursor = prev.length, focusTick = s.focusTick + 1)
    }

    /** Replaces the `@word` being typed with the chosen person's handle. */
    fun tag(person: Profile) = _state.update { s ->
        val m = s.mention ?: return@update s
        val (text, cursor) = MentionSuggest.insert(s.text, m, s.cursor, person.handle)
        s.copy(text = text, cursor = cursor)
    }

    private var nextKey = 0L

    private companion object {
        /** Media mode keeps photos this large for cropping; the crop is encoded down to 1280 px. */
        const val MEDIA_EDGE = 1600
    }

    fun addImages(bitmaps: List<Bitmap>) {
        val room = _state.value.roomForImages
        if (room <= 0) return
        val added = bitmaps.take(room).map { Attachment(nextKey++, ImageCodec.scaleToFit(it, 360), null) to it }
        _state.update { it.copy(images = it.images + added.map { a -> a.first }) }
        added.forEach { (a, full) ->
            viewModelScope.launch {
                runCatching { withContext(Dispatchers.Default) { ImageCodec.postImage(full) } }
                    .onSuccess { input -> _state.update { s -> s.copy(images = s.images.map { if (it.key == a.key) it.copy(input = input) else it }) } }
                    .onFailure {
                        _state.update { s -> s.copy(images = s.images.filterNot { it.key == a.key }) }
                        container.toast("Couldn't prepare that image")
                    }
            }
        }
    }

    /**
     * A GIF from the gallery: attached as an animated WebP within the image limits, so the post's
     * picture keeps moving (older phones show its first frame). Media posts are cropped, so there,
     * and when it can't be made small enough, it goes in as a still.
     */
    fun addAnimated(bytes: ByteArray) {
        viewModelScope.launch {
            val first = withContext(Dispatchers.Default) { runCatching { ImageCodec.decodeBytes(bytes, MEDIA_EDGE) }.getOrNull() }
            if (first == null) {
                container.toast("Couldn't open that image")
                return@launch
            }
            if (_state.value.isMedia) {
                addMedia(listOf(first))
                return@launch
            }
            if (_state.value.roomForImages <= 0) return@launch
            val a = Attachment(nextKey++, ImageCodec.scaleToFit(first, 360), null)
            _state.update { it.copy(images = it.images + a) }
            val input = withContext(Dispatchers.Default) {
                runCatching { social.hop.platform.prepareAnimated(bytes) ?: ImageCodec.postImage(first) }.getOrNull()
            }
            if (input != null) {
                _state.update { s -> s.copy(images = s.images.map { if (it.key == a.key) it.copy(input = input) else it }) }
            } else {
                _state.update { s -> s.copy(images = s.images.filterNot { it.key == a.key }) }
                container.toast("Couldn't prepare that image")
            }
        }
    }

    fun removeImage(key: Long) {
        if (_state.value.doodle?.key == key) {
            doodleHistory.clear()
            doodleBase = null
            doodleFull = null
        }
        _state.update { s -> s.copy(images = s.images.filterNot { it.key == key }) }
    }

    // ---- Doodles (#124) -------------------------------------------------------

    /** The strokes of this post's doodle, so it can be opened again and changed. */
    val doodleHistory = social.hop.data.DoodleHistory()
    /** A doodle from a saved draft: its strokes are gone, so it comes back as the canvas's picture. */
    var doodleBase: Bitmap? = null
        private set
    /** The doodle at full size, kept for a saved draft. */
    private var doodleFull: Bitmap? = null

    /** Steps in [doodleHistory] when the canvas opened: closing it without Done takes back what came after. */
    private var doodleSteps = 0

    fun openDoodle() {
        doodleSteps = doodleHistory.size
        _state.update { s -> if (s.canDoodle) s.copy(doodling = true) else s }
    }

    fun closeDoodle() {
        while (doodleHistory.size > doodleSteps && doodleHistory.undo()) Unit
        _state.update { it.copy(doodling = false) }
    }

    /** The canvas is done: [bitmap] replaces the post's doodle (or is added as a new picture). */
    fun setDoodle(bitmap: Bitmap, fromDraft: Boolean = false) {
        if (!fromDraft) doodleFull = bitmap
        val old = _state.value.doodle
        val a = Attachment(old?.key ?: nextKey++, ImageCodec.scaleToFit(bitmap, 360), null, doodle = true)
        _state.update { s ->
            s.copy(
                doodling = false,
                images = if (old != null) s.images.map { if (it.key == old.key) a else it } else s.images + a,
            )
        }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.Default) { ImageCodec.postImage(bitmap) } }
                .onSuccess { input -> _state.update { s -> s.copy(images = s.images.map { if (it.key == a.key && it.thumb === a.thumb) it.copy(input = input) else it }) } }
                .onFailure {
                    _state.update { s -> s.copy(images = s.images.filterNot { it.key == a.key }) }
                    container.toast("Couldn't prepare the doodle")
                }
        }
    }

    fun toast(msg: String) = container.toast(msg)

    // ---- Polls ---------------------------------------------------------------

    fun togglePoll() = _state.update { s ->
        when {
            s.poll != null -> s.copy(poll = null)
            s.canPoll -> s.copy(poll = PollDraft())
            else -> s
        }
    }

    fun setOption(i: Int, text: String) = _state.update { s ->
        val p = s.poll ?: return@update s
        s.copy(poll = p.copy(options = p.options.mapIndexed { j, o -> if (j == i) text else o }))
    }

    fun addOption() = _state.update { s ->
        val p = s.poll ?: return@update s
        if (p.options.size >= PollLimits.MAX_OPTIONS) s else s.copy(poll = p.copy(options = p.options + ""))
    }

    fun removeOption(i: Int) = _state.update { s ->
        val p = s.poll ?: return@update s
        if (p.options.size <= PollLimits.MIN_OPTIONS) s else s.copy(poll = p.copy(options = p.options.filterIndexed { j, _ -> j != i }))
    }

    fun setDuration(secs: Int) = _state.update { s -> s.poll?.let { s.copy(poll = it.copy(durationSecs = secs)) } ?: s }

    // ---- Drafts --------------------------------------------------------------

    /**
     * Called when leaving without posting: keeps what was written as a draft
     * (or drops a resumed draft that was emptied). Returns a line to confirm it.
     */
    fun keepDraft(): String? {
        val s = _state.value
        if (s.sent || s.sending) return null
        val d = Draft(
            id = s.draftId ?: "d${container.clock()}",
            text = s.text,
            replyTo = replyToId,
            quote = quoteId,
            poll = s.poll,
            updatedAt = container.clock(),
            more = s.more.filter { it.isNotBlank() },
            doodle = s.doodle != null,
        )
        if (d.isEmpty) {
            s.draftId?.let(container.feedLocal::deleteDraft)
            s.draftId?.let(container.doodleDrafts::delete)
            return if (s.draftId != null) "Draft deleted" else null
        }
        // #124: the doodle stays with the draft (other pictures don't).
        val full = doodleFull
        val doodleChanged = full != null || (draft?.doodle == true && !d.doodle)
        val unchanged = draft != null && draft.text == d.text && draft.poll == d.poll && draft.more == d.more && !doodleChanged
        if (unchanged) return null
        if (full != null) {
            val keep = container.feedLocal.state.value.drafts.map { it.id }
            container.scope.launch { container.doodleDrafts.save(d.id, full, keep) }
        } else if (!d.doodle) {
            container.doodleDrafts.delete(d.id)
        }
        container.feedLocal.saveDraft(d)
        val photos = s.images.count { !it.doodle } + s.media.size
        return if (photos > 0) "Saved to drafts. Only doodles are kept with drafts, not photos." else "Saved to drafts"
    }

    fun send() {
        val s = _state.value
        if (!s.canSend) return
        if (s.isMedia) return shareMedia(s)
        _state.update { it.copy(sending = true) }
        viewModelScope.launch {
            runCatching {
                val inputs = s.images.mapNotNull { it.input }
                when {
                    s.poll != null -> container.backend.postPoll(s.text.trim(), s.poll.options.map { it.trim() }, s.poll.durationSecs)
                    inputs.isEmpty() -> container.backend.post(s.text, replyToId, quoteId)
                    else -> container.backend.postWithImages(s.text.trim(), replyToId, quoteId, inputs)
                }.also { first ->
                    // The rest of the thread: each post replies to the one before it.
                    var prev = first
                    for (t in s.more.map { it.trim() }.filter { it.isNotEmpty() }) {
                        prev = container.backend.post(t, prev.id, null)
                    }
                }
            }
                .onSuccess { post ->
                    s.draftId?.let(container.feedLocal::deleteDraft)
                    s.draftId?.let(container.doodleDrafts::delete)
                    container.justPosted.value = post.id
                    val extra = s.more.count { it.isNotBlank() }
                    if (extra > 0) container.toast("Thread of ${extra + 1} posted")
                    else if (replyToId != null) container.toast("Reply sent")
                    _state.update { it.copy(sending = false, sent = true) }
                }
                .onFailure { e ->
                    _state.update { it.copy(sending = false) }
                    container.toast(e.friendly())
                }
        }
    }
}

@Composable
fun ComposeScreen(replyTo: String?, quote: String?, draft: String? = null, startInMedia: Boolean = false) {
    val vm = hopViewModel(key = "compose-$replyTo-$quote-$draft-$startInMedia") { ComposeViewModel(it, replyTo, quote, draft, startInMedia) }
    val state by vm.state.collectAsStateWithLifecycle()
    // The field keeps its own selection and IME composition; it is reset only when the
    // view model changes the text itself (a tag was picked, the draft was cleared).
    var field by remember { mutableStateOf(TextFieldValue(state.text, TextRange(state.cursor))) }
    if (field.text != state.text) field = TextFieldValue(state.text, TextRange(state.cursor))
    val nav = LocalNavigator.current
    val haptics = rememberHaptics()
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val c = HopTheme.colors
    // Pictures go to whichever mode is showing when they arrive.
    val pickers = rememberImagePickers(
        maxEdge = Limits.IMAGE_LONG_EDGE * 2,
        onImages = { if (vm.state.value.isMedia) vm.addMedia(it) else vm.addImages(it) },
        onError = vm::toast,
        onAnimated = vm::addAnimated,
    )
    var confirmSwitch by remember { mutableStateOf<ComposeMode?>(null) }
    val switchTo: (ComposeMode) -> Unit = { to ->
        if (state.leftBehind(to) > 0) confirmSwitch = to else { haptics.select(); vm.setMode(to) }
    }

    // A post starts with the keyboard up; Media starts with the photos.
    LaunchedEffect(state.isMedia) {
        if (!state.isMedia) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }
    LaunchedEffect(state.focusTick) {
        if (state.focusTick > 0 && state.focusPart == 0) {
            field = TextFieldValue(state.text, TextRange(state.partCursor.coerceIn(0, state.text.length)))
            runCatching { focus.requestFocus() }
        }
    }
    LaunchedEffect(state.sent) {
        if (state.sent) {
            haptics.send()
            keyboard?.hide()
            nav.back()
        }
    }
    // Leaving without posting keeps a draft.
    val exit = {
        keyboard?.hide()
        vm.keepDraft()?.let(vm::toast)
        nav.back()
    }
    BackHandler(enabled = !state.sent) { exit() }

    Column(Modifier.fillMaxSize().background(c.background).windowInsetsPadding(WindowInsets.statusBars).imePadding()) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = Space.page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Cancel",
                style = HopTheme.type.label,
                color = c.text,
                modifier = Modifier
                    .clickable(remember { MutableInteractionSource() }, null) { exit() }
                    .padding(vertical = 8.dp)
                    .testTag("compose-cancel"),
            )
            Spacer(Modifier.weight(1f))
            if (state.switchable) {
                ModeSwitch(state.mode, onPick = switchTo)
                Spacer(Modifier.weight(1f))
            }
            if (!state.isMedia && state.draftCount > 0 && state.draftId == null && state.text.isEmpty() && state.replyTo == null && state.quote == null) {
                Text(
                    "Drafts",
                    style = HopTheme.type.label,
                    color = c.text,
                    modifier = Modifier
                        .clickable(remember { MutableInteractionSource() }, null) { keyboard?.hide(); nav.back(); nav.go(social.hop.ui.Routes.DRAFTS) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("open-drafts"),
                )
            }
            AnimatedVisibility(state.sending, enter = fadeIn(), exit = fadeOut()) {
                HopLoader(Modifier.padding(end = 12.dp), width = 36.dp)
            }
            PillButton(
                text = when {
                    state.isMedia -> if (state.sending) "Sharing" else "Share"
                    state.replyTo != null -> "Reply"
                    else -> "Post"
                },
                onClick = vm::send,
                enabled = state.canSend,
                style = ButtonStyle.Accent,
                small = true,
                modifier = Modifier.testTag(if (state.isMedia) "share-photo" else "send-post"),
            )
        }
        confirmSwitch?.let { to ->
            val n = state.leftBehind(to)
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmSwitch = null },
                containerColor = c.surface,
                title = { Text(if (n == 1) "Leave this picture behind?" else "Leave these $n pictures behind?", style = HopTheme.type.title, color = c.text) },
                text = {
                    Text(
                        if (to == ComposeMode.Media) "Pictures attached to a post don't move to Media. Your text stays." else "Media photos don't move to a post. Your caption stays.",
                        style = HopTheme.type.callout, color = c.secondary,
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = { confirmSwitch = null; haptics.select(); vm.setMode(to) }) {
                        Text("Switch", color = c.danger, style = HopTheme.type.label, modifier = Modifier.testTag("mode-switch-confirm"))
                    }
                },
                dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmSwitch = null }) { Text("Keep", color = c.text, style = HopTheme.type.label) } },
            )
        }
        if (state.isMedia) {
            MediaComposer(
                state = state,
                field = field,
                onField = { field = it; vm.onText(it.text, it.selection.end, it.composition != null) },
                pickers = pickers,
                onRemove = vm::removeMedia,
                onMove = vm::moveMedia,
                onSelect = vm::selectMedia,
                onRatio = vm::setRatio,
                onCrop = vm::setCrop,
                onAlbum = vm::setAlbum,
                onQuiet = vm::setQuiet,
                modifier = Modifier.weight(1f),
            )
            val suggestions = state.suggestions
            if (suggestions.isNotEmpty()) {
                Hairline()
                MentionSuggestions(suggestions, vm::tag)
            }
        } else {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            state.replyTo?.let { ReplyContext(it) }
            Row(Modifier.padding(horizontal = Space.page).padding(top = if (state.replyTo == null) 8.dp else 0.dp)) {
                state.me?.let { Avatar(it, 40.dp) } ?: Spacer(Modifier.size(40.dp))
                Spacer(Modifier.width(Space.m))
                Column(Modifier.weight(1f)) {
                    if (state.replyTo != null) {
                        Text("Replying to @${state.replyTo!!.author.handle}", style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
                    }
                    Box(Modifier.padding(top = 9.dp)) {
                        if (state.text.isEmpty()) {
                            Text(
                                when {
                                    state.poll != null -> "Ask a question"
                                    state.replyTo != null -> "Write your reply"
                                    state.quote != null -> "Add your thoughts"
                                    else -> "What's on your mind?"
                                },
                                style = HopTheme.type.bodyLarge,
                                color = c.tertiary,
                            )
                        }
                        BasicTextField(
                            value = field,
                            onValueChange = { field = it; vm.onText(it.text, it.selection.end, it.composition != null) },
                            textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            modifier = Modifier
                                .fillMaxWidth()
                                // A tall empty field only when nothing hangs below it; with a quote,
                                // pictures or a poll it hugs the text so they sit right under it.
                                .heightIn(min = if (state.quote != null || state.images.isNotEmpty() || state.poll != null || state.more.isNotEmpty()) 0.dp else 120.dp)
                                .focusRequester(focus)
                                .onFocusChanged { if (it.isFocused) vm.focusPart(0) }
                                .testTag("compose-field"),
                        )
                    }
                    state.poll?.let { poll ->
                        PollEditor(poll, onOption = vm::setOption, onAdd = vm::addOption, onRemove = vm::removeOption, onDuration = vm::setDuration)
                    }
                    if (state.images.isNotEmpty()) {
                        Spacer(Modifier.height(Space.m))
                        Attachments(state.images, vm::removeImage, onDoodle = vm::openDoodle)
                    }
                    state.quote?.let { q ->
                        Spacer(Modifier.height(Space.m))
                        QuoteCard(QuotedPost(q.id, q.author, q.text, q.ts, q.images), onClick = {})
                    }
                    if (state.more.isEmpty()) Spacer(Modifier.height(Space.xl))
                }
            }
            state.more.forEachIndexed { j, part ->
                ThreadPart(
                    index = j + 1,
                    text = part,
                    me = state.me,
                    limit = state.limit,
                    focused = state.focusPart == j + 1,
                    cursor = state.partCursor,
                    focusTick = state.focusTick,
                    onText = { t, cur, comp -> vm.onPart(j + 1, t, cur, comp) },
                    onRemove = { vm.removePart(j + 1) },
                    onFocus = { vm.focusPart(j + 1) },
                )
            }
            if (state.more.isNotEmpty()) Spacer(Modifier.height(Space.xl))
        }
        Hairline()
        val suggestions = state.suggestions
        if (suggestions.isNotEmpty()) {
            MentionSuggestions(suggestions, vm::tag)
            Hairline()
        }
        // karma: at the limit, a line of its own says what would earn more room.
        // It gets the full width: the toolbar row would cut the number off.
        state.roomHint?.let { hint ->
            Text(
                hint,
                style = HopTheme.type.caption,
                color = c.text,
                modifier = Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.s).testTag("compose-room-hint"),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 8.dp).navigationBarsPadding(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            val room = state.roomForImages
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = room > 0 && state.poll == null) { pickers.pick(room) }
                    .testTag("add-images"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HopIcons.Photo, "Add images or GIFs", Modifier.size(22.dp), tint = if (room > 0 && state.poll == null) c.text else c.tertiary)
            }
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = room > 0 && state.poll == null) { pickers.takePhoto() }
                    .testTag("add-camera"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HopIcons.Camera, "Take a photo", Modifier.size(22.dp), tint = if (room > 0 && state.poll == null) c.text else c.tertiary)
            }
            if (state.replyTo == null && state.quote == null) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(enabled = state.canPoll || state.poll != null) { haptics.select(); vm.togglePoll() }
                        .testTag("add-poll"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        HopIcons.Poll,
                        if (state.poll != null) "Remove poll" else "Add a poll",
                        Modifier.size(22.dp),
                        tint = when {
                            state.poll != null -> c.accentText
                            state.canPoll -> c.text
                            else -> c.tertiary
                        },
                    )
                }
            }
            if (!state.isMedia) {
                // #124: draw something; it goes on the post as one of its pictures.
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(enabled = state.canDoodle) { haptics.select(); keyboard?.hide(); vm.openDoodle() }
                        .testTag("add-doodle"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        social.hop.ui.messages.ChatIcons.Brush,
                        if (state.doodle != null) "Change the doodle" else "Add a doodle",
                        Modifier.size(22.dp),
                        tint = when {
                            state.doodle != null -> c.accentText
                            state.canDoodle -> c.text
                            else -> c.tertiary
                        },
                    )
                }
            }
            if (state.canThread) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(enabled = state.parts.last().isNotBlank()) { haptics.select(); vm.addPart() }
                        .semantics { contentDescription = "Add to thread" }
                        .testTag("add-thread"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("+", style = HopTheme.type.headline, color = if (state.parts.last().isNotBlank()) c.text else c.tertiary)
                }
            }
            Text(
                audienceLine(state.me, state.replyTo),
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            CharacterRing(state.length, state.limit)
        }
        }
    }
    // #124: the chat's doodle canvas, for a picture on the post.
    if (state.doodling) {
        social.hop.ui.messages.DoodleEditor(
            vm.doodleBase,
            onSend = { vm.setDoodle(it) },
            onDismiss = vm::closeDoodle,
            history = vm.doodleHistory,
            doneLabel = "Done",
        )
    }
}

private fun audienceLine(me: Profile?, replyTo: Post?): String {
    if (me == null) return ""
    if (replyTo != null) return "Your reply travels with the post, friend to friend."
    val n = me.followersCount
    return when (n) {
        0 -> "Signed on ${DeviceWords.thisDevice}. It travels when a friend's phone syncs with yours."
        1 -> "Goes to your 1 friend first, then to their friends."
        else -> "Goes to your $n friends first, then to their friends."
    }
}

/** People matching the `@word` being typed, above the keyboard. Tap one to tag them. */
@Composable
internal fun MentionSuggestions(people: List<Profile>, onPick: (Profile) -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().testTag("mention-suggestions")) {
        people.forEach { p ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onPick(p) }
                    .padding(horizontal = Space.page, vertical = 8.dp)
                    .testTag("mention-suggestion"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(p, 32.dp)
                Spacer(Modifier.width(Space.m))
                Text(p.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                Text(" @${p.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ReplyContext(post: Post) {
    val c = HopTheme.colors
    Row(Modifier.padding(horizontal = Space.page).padding(top = 8.dp).height(IntrinsicSize.Min)) {
        Column(Modifier.width(40.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(post.author, 40.dp)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.width(2.dp).weight(1f).background(c.hairline))
            Spacer(Modifier.height(4.dp))
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f).padding(bottom = 16.dp)) {
            Row {
                Text(post.author.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                Text(" @${post.author.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(post.text ?: "This post was deleted.", style = HopTheme.type.body, color = c.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Attachments(images: List<Attachment>, onRemove: (Long) -> Unit, onDoodle: () -> Unit = {}) {
    val c = HopTheme.colors
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("attachments"), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        images.forEach { a ->
            key(a.key) {
                val bmp = remember(a.thumb) { a.thumb.asImageBitmap() }
                Box(Modifier.size(96.dp).testTag(if (a.doodle) "attachment-doodle" else "attachment")) {
                    Image(
                        bmp,
                        if (a.doodle) "Doodle. Tap to change it" else null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(ImageShape)
                            .border(1.dp, c.hairline, ImageShape)
                            .then(if (a.doodle) Modifier.clickable(onClick = onDoodle) else Modifier),
                    )
                    if (a.doodle) {
                        // #124: a doodle can be opened again and changed.
                        Box(
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(5.dp)
                                .clip(CircleShape)
                                .background(HopTheme.colors.stage.copy(alpha = 0.55f))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) { Text("Edit", style = HopTheme.type.caption, color = HopTheme.colors.onStage) }
                    }
                    if (a.input == null) {
                        Box(Modifier.fillMaxSize().clip(ImageShape).background(c.background.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                            ThinSpinner(18.dp, c.text)
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(HopTheme.colors.stage.copy(alpha = 0.55f))
                            .clickable { onRemove(a.key) }
                            .testTag("remove-attachment"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(HopIcons.Close, "Remove image", Modifier.size(14.dp), tint = HopTheme.colors.onStage)
                    }
                }
            }
        }
    }
}

/** Post [index] + 1 of an auto-thread: its own field, counter and remove button, joined to the one above. */
@Composable
private fun ThreadPart(
    index: Int,
    text: String,
    me: Profile?,
    limit: Int,
    focused: Boolean,
    cursor: Int,
    focusTick: Int,
    onText: (String, Int, Boolean) -> Unit,
    onRemove: () -> Unit,
    onFocus: () -> Unit,
) {
    val c = HopTheme.colors
    val focus = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(cursor.coerceIn(0, text.length)))
    LaunchedEffect(focusTick, focused) {
        if (focused) {
            field = field.copy(selection = TextRange(cursor.coerceIn(0, field.text.length)))
            runCatching { focus.requestFocus() }
        }
    }
    Row(Modifier.padding(horizontal = Space.page).padding(top = Space.s).testTag("thread-part-$index")) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(2.dp).height(10.dp).background(c.hairline))
            me?.let { Avatar(it, 32.dp) } ?: Spacer(Modifier.size(32.dp))
        }
        Spacer(Modifier.width(Space.m + 8.dp))
        Column(Modifier.weight(1f).padding(top = 14.dp)) {
            Box {
                if (text.isEmpty()) Text("Add another post", style = HopTheme.type.bodyLarge, color = c.tertiary)
                BasicTextField(
                    value = field,
                    onValueChange = { field = it; onText(it.text, it.selection.end, it.composition != null) },
                    textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onFocusChanged { if (it.isFocused) onFocus() }
                        .testTag("thread-field-$index"),
                )
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Remove",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                    modifier = Modifier.clickable(onClick = onRemove).padding(vertical = 4.dp).testTag("thread-remove-$index"),
                )
                Spacer(Modifier.weight(1f))
                CharacterRing(text.trim().hopLength(), limit)
            }
        }
    }
}
