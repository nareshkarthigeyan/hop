package social.hop.ui.compose

import android.graphics.Bitmap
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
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
) {
    val mention: ActiveMention? get() = MentionSuggest.active(text, cursor)
    val suggestions: List<Profile>
        get() = mention?.let { MentionSuggest.rank(people, it.query, first = replyTo?.author?.feed) } ?: emptyList()

    val length: Int get() = text.trim().hopLength()
    val encoding: Boolean get() = images.any { it.input == null }
    val canSend: Boolean get() = !sending && !encoding && (text.isNotBlank() || images.isNotEmpty()) && text.trim().hopLength() <= Limits.POST_MAX_CHARS
    val roomForImages: Int get() = Limits.IMAGES_PER_POST - images.size
}

/** An image in the composer: shown at once, encoded to WebP in the background. */
data class Attachment(val key: Long, val thumb: Bitmap, val input: ImageInput? = null)

class ComposeViewModel(
    private val container: AppContainer,
    private val replyToId: String?,
    private val quoteId: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(ComposeState())
    val state = _state.asStateFlow()

    init {
        // growth: a share from another app ("Share to Hop → New post") fills a new post.
        if (replyToId == null && quoteId == null) social.hop.ui.share.ShareDraft.applyTo(container, viewModelScope, ::onText, ::addImages)
        viewModelScope.launch {
            val me = runCatching { container.backend.me() }.getOrNull()
            val reply = replyToId?.let { id -> runCatching { container.backend.thread(id).post }.getOrNull() }
            val quote = quoteId?.let { id -> runCatching { container.backend.thread(id).post }.getOrNull() }
            _state.update { it.copy(me = me, replyTo = reply, quote = quote) }
            // Tagging works on whoever is a follow or follower; the reply's author is always on offer.
            val people = if (me == null) emptyList() else runCatching {
                container.backend.following(me.feed) + container.backend.followers(me.feed)
            }.getOrDefault(emptyList())
            _state.update { s -> s.copy(people = (listOfNotNull(reply?.author) + people).distinctBy { it.feed }) }
        }
    }

    fun onText(text: String, cursor: Int = text.length) = _state.update { it.copy(text = text, cursor = cursor.coerceIn(0, text.length)) }

    /** Replaces the `@word` being typed with the chosen person's handle. */
    fun tag(person: Profile) = _state.update { s ->
        val m = s.mention ?: return@update s
        val (text, cursor) = MentionSuggest.insert(s.text, m, s.cursor, person.handle)
        s.copy(text = text, cursor = cursor)
    }

    private var nextKey = 0L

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

    fun removeImage(key: Long) = _state.update { s -> s.copy(images = s.images.filterNot { it.key == key }) }

    fun toast(msg: String) = container.toast(msg)

    fun send() {
        val s = _state.value
        if (!s.canSend) return
        _state.update { it.copy(sending = true) }
        viewModelScope.launch {
            runCatching {
                val inputs = s.images.mapNotNull { it.input }
                if (inputs.isEmpty()) container.backend.post(s.text, replyToId, quoteId)
                else container.backend.postWithImages(s.text.trim(), replyToId, quoteId, inputs)
            }
                .onSuccess { post ->
                    container.justPosted.value = post.id
                    if (replyToId != null) container.toast("Reply sent")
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
fun ComposeScreen(replyTo: String?, quote: String?) {
    val vm = hopViewModel(key = "compose-$replyTo-$quote") { ComposeViewModel(it, replyTo, quote) }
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
    val pickers = rememberImagePickers(maxEdge = Limits.IMAGE_LONG_EDGE * 2, onImages = vm::addImages, onError = vm::toast)

    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(state.sent) {
        if (state.sent) {
            haptics.send()
            keyboard?.hide()
            nav.back()
        }
    }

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
                    .clickable(remember { MutableInteractionSource() }, null) { keyboard?.hide(); nav.back() }
                    .padding(vertical = 8.dp),
            )
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(state.sending, enter = fadeIn(), exit = fadeOut()) {
                HopLoader(Modifier.padding(end = 12.dp), width = 36.dp)
            }
            PillButton(
                text = if (state.replyTo != null) "Reply" else "Post",
                onClick = vm::send,
                enabled = state.canSend,
                style = ButtonStyle.Accent,
                small = true,
                modifier = Modifier.testTag("send-post"),
            )
        }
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
                            onValueChange = { field = it; vm.onText(it.text, it.selection.end) },
                            textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp)
                                .focusRequester(focus)
                                .testTag("compose-field"),
                        )
                    }
                    if (state.images.isNotEmpty()) {
                        Spacer(Modifier.height(Space.m))
                        Attachments(state.images, vm::removeImage)
                    }
                    state.quote?.let { q ->
                        Spacer(Modifier.height(Space.m))
                        QuoteCard(QuotedPost(q.id, q.author, q.text, q.ts), onClick = {})
                    }
                    Spacer(Modifier.height(Space.xl))
                }
            }
        }
        Hairline()
        val suggestions = state.suggestions
        if (suggestions.isNotEmpty()) {
            MentionSuggestions(suggestions, vm::tag)
            Hairline()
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
                    .clickable(enabled = room > 0) { pickers.pick(room) }
                    .testTag("add-images"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HopIcons.Photo, "Add images", Modifier.size(22.dp), tint = if (room > 0) c.text else c.tertiary)
            }
            Text(
                audienceLine(state.me, state.replyTo),
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            CharacterRing(state.length, Limits.POST_MAX_CHARS)
        }
    }
}

private fun audienceLine(me: Profile?, replyTo: Post?): String {
    if (me == null) return ""
    if (replyTo != null) return "Your reply travels with the post, friend to friend."
    val n = me.followersCount
    return when (n) {
        0 -> "Signed on this phone. It travels when a friend's phone syncs with yours."
        1 -> "Goes to your 1 follower first, then to their friends."
        else -> "Goes to your $n followers first, then to their friends."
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
                Text(" @${p.handle}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Text(" @${post.author.handle}", style = HopTheme.type.callout, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(post.text ?: "This post was deleted.", style = HopTheme.type.body, color = c.text, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Attachments(images: List<Attachment>, onRemove: (Long) -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.horizontalScroll(rememberScrollState()).testTag("attachments"), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        images.forEach { a ->
            key(a.key) {
                val bmp = remember(a.thumb) { a.thumb.asImageBitmap() }
                Box(Modifier.size(96.dp).testTag("attachment")) {
                    Image(
                        bmp,
                        null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(ImageShape)
                            .border(1.dp, c.hairline, ImageShape),
                    )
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
                            .background(Color.Black.copy(alpha = 0.55f))
                            .clickable { onRemove(a.key) }
                            .testTag("remove-attachment"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(HopIcons.Close, "Remove image", Modifier.size(14.dp), tint = Color.White)
                    }
                }
            }
        }
    }
}
