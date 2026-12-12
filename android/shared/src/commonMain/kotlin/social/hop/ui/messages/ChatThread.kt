package social.hop.ui.messages

import social.hop.platform.DeviceWords
import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import social.hop.data.withOutbox
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import social.hop.media.asBitmap
import social.hop.platform.applicationContext
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.ChatIds
import social.hop.data.model.ChatItem
import social.hop.data.model.ChatLimits
import social.hop.data.model.ChatMedia
import social.hop.data.model.ChatMediaInput
import social.hop.data.model.ChatMediaKind
import social.hop.data.model.ChatReaction
import social.hop.data.model.ChatSend
import social.hop.data.model.ChatTick
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.data.model.SharedPost
import social.hop.media.ImageCodec
import social.hop.media.VoicePlayer
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.opensProfile
import social.hop.ui.components.HopIcons
import social.hop.ui.components.LocalNow
import social.hop.ui.components.ThinSpinner
import social.hop.ui.compose.MentionSuggest
import social.hop.ui.compose.MentionSuggestions
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

// ---- Timeline rows ---------------------------------------------------------------

/**
 * One row of a chat timeline. Call history will add a `CallLogRow` here (a call
 * placed or missed, at its time); the timeline renders rows by type, so it slots
 * in without touching messages.
 */
sealed interface ChatRow {
    val key: String
    val ts: Long

    /** A message (mine or theirs). [pending]: sent from this screen, not back from the store yet. */
    data class Message(val item: ChatItem, val pending: Boolean = false) : ChatRow {
        override val key get() = item.id
        override val ts get() = item.ts
    }

    /** A group membership line ("Maya added Kenji"). */
    data class System(val item: ChatItem) : ChatRow {
        override val key get() = item.id
        override val ts get() = item.ts
    }

    /** A call with this person or group, from this phone's call history. */
    data class Call(val entry: social.hop.call.CallLogEntry) : ChatRow {
        override val key get() = "call-" + entry.id
        override val ts get() = entry.startedAt
    }

    /** jam: a Jam's chat, saved on this phone when it ended. */
    data class Jam(val log: social.hop.jam.JamLog) : ChatRow {
        override val key get() = "jam-" + log.id
        override val ts get() = log.endedAt
    }

    /**
     * jam: Jams that are over, as one quiet centred line: their invites (only a live Jam shows
     * as a card) and any chats saved from them, consecutive ones merged.
     */
    data class JamsEnded(val invites: List<ChatItem>, val logs: List<social.hop.jam.JamLog>) : ChatRow {
        override val key get() = "jams-ended-" + (invites.firstOrNull()?.id ?: logs.first().id)
        override val ts get() = maxOf(invites.maxOfOrNull { it.ts } ?: 0L, logs.maxOfOrNull { it.endedAt } ?: 0L)
    }

    /** #124: pings on one game, consecutive ones folded into one line that counts up. */
    data class GamePings(val card: String, val type: social.hop.data.GameType, val pings: List<GameNotice>) : ChatRow {
        override val key get() = "pings-" + pings.first().key
        override val ts get() = pings.maxOf { it.ts }
    }

    /** #124: someone left (or resigned) a game. */
    data class GameLeft(val leave: GameLeave) : ChatRow {
        override val key get() = leave.key
        override val ts get() = leave.ts
    }

    companion object {
        /**
         * #124: consecutive [GamePings] (nothing else between them) folded into one line per game,
         * each where its newest ping is.
         */
        fun foldPings(rows: List<ChatRow>): List<ChatRow> {
            if (rows.none { it is GamePings }) return rows
            val out = ArrayList<ChatRow>(rows.size)
            val run = LinkedHashMap<String, GamePings>()
            fun flush() {
                out += run.values.sortedBy { it.ts }
                run.clear()
            }
            for (r in rows) {
                if (r is GamePings) {
                    run[r.card] = run[r.card]?.let { it.copy(pings = it.pings + r.pings) } ?: r
                } else {
                    flush()
                    out += r
                }
            }
            flush()
            return out
        }

        /** [rows] with ended Jams' invites and saved Jam chats folded into [JamsEnded] lines. */
        fun foldEndedJams(rows: List<ChatRow>): List<ChatRow> {
            val out = ArrayList<ChatRow>(rows.size)
            for (r in rows) {
                val invite = (r as? Message)?.item?.takeIf { it.jam?.ended == true && !it.removed }
                val log = (r as? Jam)?.log
                if (invite == null && log == null) {
                    out += r
                    continue
                }
                val prev = out.lastOrNull() as? JamsEnded
                val merged = JamsEnded(
                    (prev?.invites.orEmpty()) + listOfNotNull(invite),
                    (prev?.logs.orEmpty()) + listOfNotNull(log),
                )
                if (prev != null) out[out.lastIndex] = merged else out += merged
            }
            return out
        }
    }
}

// ---- State -----------------------------------------------------------------------

data class ChatThreadState(
    val items: List<ChatItem> = emptyList(),
    val pending: List<ChatItem> = emptyList(),
    val draft: String = "",
    val replyTo: ChatItem? = null,
    val editing: ChatItem? = null,
    val sendingMedia: Int = 0,
    val loading: Boolean = true,
    val error: String? = null,
    val searchOpen: Boolean = false,
    val query: String = "",
    /** Index into [matches]; 0 is the newest match. */
    val matchIndex: Int = 0,
    /** A message to flash (a reply's original, a search match). */
    val highlight: String? = null,
    /** Calls with this person or group, kept on this phone. */
    val calls: List<social.hop.call.CallLogEntry> = emptyList(),
    /** My read receipts setting (mutual: off, I see nobody's). */
    val receiptsOn: Boolean = true,
    /** Message info open for one of my messages. */
    val info: MessageInfoState? = null,
    /** jam: saved Jam chats in this conversation. */
    val jamLogs: List<social.hop.jam.JamLog> = emptyList(),
    /** chat: feeds of the people typing now, first to start first (empty with the setting off). */
    val typing: List<String> = emptyList(),
    /** Goes up whenever [draft] is set from here rather than typed (sent, editing, cancelled): the field then takes it. */
    val draftVersion: Int = 0,
) {
    /** Key of the newest row: when it changes, the list scrolls to it. */
    val newestKey: String? get() = rows.lastOrNull()?.key

    /** My newest message, where a group shows "Seen by N". */
    val lastMineId: String? get() = items.lastOrNull { it.fromMe && it.event == null && !it.removed }?.id

    /** My newest message they have seen: the only one that says "Seen" (#124). */
    val lastSeenMineId: String? get() = lastSeenMine(items)

    val rows: List<ChatRow> get() {
        // #124: game pings (records, or 0.9's texts) and leaves read as quiet lines.
        val (pings, legacyPings) = GameNotices.pings(items)
        val leaves = GameNotices.leaves(items)
        val messages = (items + pending.filter { p -> items.none { it.id == p.id } }).map { item ->
            val legacy = legacyPings[item.id]
            when {
                legacy != null -> ChatRow.GamePings(legacy.card, legacy.type, listOf(legacy))
                item.event != null || item.nudge -> ChatRow.System(item)
                else -> ChatRow.Message(item, pending = item.id.startsWith("pending-"))
            }
        }
        val extra = calls.map { ChatRow.Call(it) } + jamLogs.map { ChatRow.Jam(it) } +
            pings.map { ChatRow.GamePings(it.card, it.type, listOf(it)) } + leaves.map { ChatRow.GameLeft(it) }
        if (extra.isEmpty()) return ChatRow.foldPings(ChatRow.foldEndedJams(messages))
        // Stable sort: messages keep their order; calls, saved Jams and game lines slot in at their time.
        return ChatRow.foldPings(ChatRow.foldEndedJams((messages + extra).sortedBy { it.ts }))
    }

    /** Ids of messages whose text contains [query], newest first. */
    val matches: List<String> get() {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return items.filter { it.event == null && !social.hop.data.ViewOnce.isViewOnce(it) && it.text?.contains(q, ignoreCase = true) == true }.map { it.id }.asReversed()
    }

    val canSend: Boolean get() {
        val t = draft.trim()
        return t.isNotEmpty() && t.hopLength() <= Limits.DM_MAX_CHARS
    }
}

/** My newest plain message (not a card, event or nudge) that they have seen, if any. */
internal fun lastSeenMine(items: List<ChatItem>): String? =
    items.lastOrNull { it.fromMe && it.tick == ChatTick.Seen && it.event == null && !it.nudge && !it.removed && it.appCard == null }?.id

/** The double-tap reaction. */
internal const val HEART = "❤️"

/** Items a chat loads; a quote of something older loads up to [DEEP_WINDOW] (the core's most). */
private const val WINDOW = 500
private const val DEEP_WINDOW = 2_000

class ChatThreadViewModel(private val container: AppContainer, val chat: String) : ViewModel() {
    private val _state = MutableStateFlow(ChatThreadState())
    val state = _state.asStateFlow()
    /** One load at a time; see [ChatRefresh] for why. */
    private val reloads = SerialReload(viewModelScope) { loadNow() }
    /** Ask the screen to scroll a message into view. */
    val scrollTo = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private var me: Profile? = null
    val isGroup = ChatIds.isGroup(chat)
    /** chat: who's typing here, and when I last told them I am. */
    private val typing = social.hop.data.TypingTracker()
    private val typingOut = social.hop.data.TypingThrottle()
    private var typingExpiry: kotlinx.coroutines.Job? = null

    init {
        load()
        viewModelScope.launch {
            val history = container.calls.history
            (if (isGroup) history.forGroup(chat) else history.forPeer(chat)).collect { calls ->
                _state.update { it.copy(calls = calls) }
            }
        }
        viewModelScope.launch { container.jam.logs.forChat(chat).collect { l -> _state.update { it.copy(jamLogs = l) } } }
        viewModelScope.launch { ChatApps.changed.collect { if (it == chat) load() } } // chat lane
        viewModelScope.launch {
            container.backend.events.collect { e ->
                val mine = ChatRefresh.concerns(chat, e) { _state.value.items.flatMapTo(HashSet()) { i -> i.media.map { it.hash } } }
                if (mine) {
                    load()
                    _state.value.info?.let { loadInfo(it.item) }
                }
                if (e is HopEvent.Typing && e.chat == chat && container.chatPrefs.typing.value) {
                    val newest = _state.value.items.lastOrNull { it.author.feed == e.fromFeed }?.id
                    typing.onTyping(e.fromFeed, container.clock(), newest)
                    publishTyping()
                }
            }
        }
        // With the setting off, nobody shows as typing.
        viewModelScope.launch {
            container.chatPrefs.typing.collect { on -> if (!on) { typing.clear(); publishTyping() } }
        }
        viewModelScope.launch {
            runCatching { container.backend.readReceipts() }.onSuccess { on -> _state.update { it.copy(receiptsOn = on) } }
        }
    }

    /** Count of messages from others last loaded: when it grows, the chat was just read. */
    private var fromOthers = -1

    /** How far back the chat loads; a quote of something older loads further ([jumpTo]). */
    private var window = WINDOW

    /** A quoted message to show once a deeper load has it. */
    private var jumpAfterLoad: String? = null

    /** Reloads the chat (coalesced with any reload already waiting). */
    fun load() = reloads.request()

    private suspend fun loadNow() {
        if (me == null) me = runCatching { container.backend.me() }.getOrNull()
        runCatching { container.backend.chatMessages(chat, window) }
            .onSuccess { m ->
                _state.update { it.copy(items = m, loading = false, error = null) }
                jumpAfterLoad?.let { id ->
                    jumpAfterLoad = null
                    if (m.any { it.id == id }) jumpTo(id) else container.toast("That message isn't on ${DeviceWords.thisDevice}")
                }
                // Someone whose message just arrived has stopped typing.
                if (_state.value.typing.isNotEmpty()) {
                    typing.onItems(m.filter { !it.fromMe }.associate { it.author.feed to it.id })
                    publishTyping()
                }
                // Opening the chat marked it read: unread badges refresh (debounced there).
                val others = m.count { !it.fromMe }
                if (others != fromOthers) {
                    fromOthers = others
                    container.chatsRead.tryEmit(chat)
                }
            }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
    }

    fun onDraft(text: String) {
        _state.update { it.copy(draft = text) }
        // chat: "typing…" for the others, at most every few seconds, never while editing a sent message.
        if (_state.value.editing == null && container.chatPrefs.typing.value && typingOut.onDraft(text, container.clock())) {
            viewModelScope.launch { runCatching { container.backend.chatTyping(chat) } }
        }
    }

    /** Shows who's typing now and wakes up when the next of them lapses. */
    private fun publishTyping() {
        val now = container.clock()
        val active = typing.active(now)
        _state.update { if (it.typing == active) it else it.copy(typing = active) }
        typingExpiry?.cancel()
        val next = typing.nextExpiry() ?: return
        typingExpiry = viewModelScope.launch {
            delay((next - now).coerceAtLeast(50))
            publishTyping()
        }
    }

    fun reply(item: ChatItem) = _state.update { it.copy(replyTo = item, editing = null) }

    fun startEdit(item: ChatItem) = _state.update { it.copy(editing = item, replyTo = null, draft = item.text.orEmpty(), draftVersion = it.draftVersion + 1) }

    fun cancelStrip() = _state.update { s -> s.copy(replyTo = null, editing = null, draft = if (s.editing != null) "" else s.draft, draftVersion = s.draftVersion + 1) }

    /**
     * Sends what's in the box. [typed] is the field's own text at the moment Send was tapped: the draft
     * copy can lag a keystroke behind, and the last letters must not be lost.
     */
    fun send(typed: String? = null) {
        if (typed != null && typed != _state.value.draft) _state.update { it.copy(draft = typed) }
        val s = _state.value
        if (!s.canSend) return
        val text = s.draft.trim()
        s.editing?.let { target ->
            _state.update { it.copy(editing = null, draft = "", draftVersion = it.draftVersion + 1) }
            viewModelScope.launch {
                runCatching { container.backend.chatEdit(chat, target.id, text) }
                    .onFailure { e -> _state.update { it.copy(draft = text, editing = target, draftVersion = it.draftVersion + 1) }; container.toast(e.friendly()) }
            }
            return
        }
        typingOut.reset()
        submit(ChatSend(text, replyTo = s.replyTo?.id), text)
    }

    private fun submit(input: ChatSend, restoreDraft: String?) {
        val author = me
        val reply = _state.value.replyTo
        val temp = author?.let {
            ChatItem(
                id = "pending-${System.nanoTime()}",
                author = it,
                fromMe = true,
                ts = container.clock(),
                text = input.text,
                reply = reply?.let { r -> social.hop.data.model.ChatReply(r.id, r.author, r.text, r.removed) },
                tick = ChatTick.Pending,
            )
        }
        _state.update { it.copy(draft = if (restoreDraft != null) "" else it.draft, draftVersion = if (restoreDraft != null) it.draftVersion else it.draftVersion + 1, replyTo = null, pending = it.pending + listOfNotNull(temp)) }
        viewModelScope.launch {
            runCatching { container.backend.chatSend(chat, input) }
                .onSuccess { sent ->
                    _state.update { st ->
                        st.copy(pending = st.pending - listOfNotNull(temp).toSet(), items = if (st.items.any { it.id == sent.id }) st.items else st.items + sent)
                    }
                }
                .onFailure { e ->
                    // Put the failed text back only if nothing new has been typed since; never overwrite it.
                    _state.update {
                        val restore = restoreDraft != null && it.draft.isBlank()
                        it.copy(pending = it.pending - listOfNotNull(temp).toSet(), draft = if (restore) restoreDraft!! else it.draft, draftVersion = if (restore) it.draftVersion + 1 else it.draftVersion, replyTo = reply)
                    }
                    container.toast(e.friendly())
                }
        }
    }

    /** chat lane (#121): a view-once photo: encoded like any photo, sealed by the core, never kept in the clear. */
    fun sendViewOnce(bitmap: Bitmap) {
        _state.update { it.copy(sendingMedia = it.sendingMedia + 1) }
        viewModelScope.launch {
            runCatching {
                val img = withContext(Dispatchers.Default) { ImageCodec.postImage(bitmap) }
                val item = container.backend.viewOnceSend(chat, img.data, social.hop.data.ViewOnce.details(social.hop.data.ViewOnce.PHOTO, img.width, img.height))
                img.data.fill(0)
                container.viewOnce.sent(item)
            }.onSuccess { load() }.onFailure { container.toast(it.friendly()) }
            _state.update { s -> s.copy(sendingMedia = s.sendingMedia - 1) }
        }
    }

    /** Photos picked: encoded like post images (WebP, ≤ 200 KB) and sent as one message. */
    fun sendPhotos(bitmaps: List<Bitmap>) {
        if (bitmaps.isEmpty()) return
        val reply = _state.value.replyTo
        _state.update { it.copy(sendingMedia = it.sendingMedia + 1, replyTo = null) }
        viewModelScope.launch {
            val inputs = runCatching {
                withContext(Dispatchers.Default) {
                    bitmaps.take(ChatLimits.MEDIA_PER_MESSAGE).map {
                        val img = ImageCodec.postImage(it)
                        ChatMediaInput(ChatMediaKind.IMAGE, img.data, img.mime, img.width, img.height, preview = img.preview)
                    }
                }
            }.getOrElse {
                _state.update { s -> s.copy(sendingMedia = s.sendingMedia - 1) }
                container.toast("Couldn't prepare that photo")
                return@launch
            }
            runCatching { container.backend.chatSend(chat, ChatSend("", replyTo = reply?.id, media = inputs)) }
                .onSuccess { load() }
                .onFailure { e -> container.toast(e.friendly()) }
            _state.update { s -> s.copy(sendingMedia = s.sendingMedia - 1) }
        }
    }

    /**
     * A moving picture (a GIF from the gallery or the keyboard): sent as an animated WebP within the
     * photo limits, so it keeps moving. One that can't be made small enough goes as a still photo.
     */
    fun sendAnimated(bytes: ByteArray) {
        val reply = _state.value.replyTo
        _state.update { it.copy(sendingMedia = it.sendingMedia + 1, replyTo = null) }
        viewModelScope.launch {
            val input = withContext(Dispatchers.Default) {
                runCatching {
                    social.hop.platform.prepareAnimated(bytes, ChatLimits.MEDIA_MAX_BYTES)?.let { ChatMediaInput(ChatMediaKind.IMAGE, it.data, it.mime, it.width, it.height, preview = it.preview) }
                        ?: ImageCodec.decodeBytes(bytes, 1600)?.let { still ->
                            val img = ImageCodec.postImage(still)
                            ChatMediaInput(ChatMediaKind.IMAGE, img.data, img.mime, img.width, img.height, preview = img.preview)
                        }
                }.getOrNull()
            }
            if (input == null) {
                container.toast("Couldn't prepare that GIF")
            } else {
                runCatching { container.backend.chatSend(chat, ChatSend("", replyTo = reply?.id, media = listOf(input))) }
                    .onSuccess { load() }
                    .onFailure { e -> container.toast(e.friendly()) }
            }
            _state.update { s -> s.copy(sendingMedia = s.sendingMedia - 1) }
        }
    }

    /** Pictures from the keyboard (GIFs, stickers) or pasted: bytes already read. Moving ones keep moving. */
    fun sendReceived(pictures: List<ByteArray>) {
        val (moving, still) = pictures.partition { social.hop.platform.isAnimatedPicture(it) }
        moving.forEach(::sendAnimated)
        if (still.isEmpty()) return
        viewModelScope.launch {
            val bitmaps = withContext(Dispatchers.Default) { still.mapNotNull { ImageCodec.decodeBytes(it, 1600) } }
            if (bitmaps.isEmpty()) container.toast("Couldn't open that picture") else sendPhotos(bitmaps)
        }
    }

    fun sendVoice(bytes: ByteArray, durationMs: Long, waveform: ByteArray) {
        val reply = _state.value.replyTo
        _state.update { it.copy(sendingMedia = it.sendingMedia + 1, replyTo = null) }
        viewModelScope.launch {
            val input = ChatMediaInput(ChatMediaKind.VOICE, bytes, "audio/mp4", durationMs = durationMs, preview = waveform)
            runCatching { container.backend.chatSend(chat, ChatSend("", replyTo = reply?.id, media = listOf(input))) }
                .onSuccess { load() }
                .onFailure { e -> container.toast(e.friendly()) }
            _state.update { s -> s.copy(sendingMedia = s.sendingMedia - 1) }
        }
    }

    /**
     * Tapping the emoji I already reacted with removes it. Shown at once (the chip pops),
     * then sent; a failure puts the chat back as it was.
     */
    fun react(item: ChatItem, emoji: String) {
        val current = _state.value.items.firstOrNull { it.id == item.id } ?: item
        val mine = current.reactions.firstOrNull { it.author.isMe }?.emoji
        val next = nextReaction(mine, emoji)
        if (next.isNotEmpty()) container.emojiRecents.used(next)
        val meNow = me
        if (meNow != null) {
            _state.update { s ->
                s.copy(items = s.items.map { i ->
                    if (i.id != item.id) i else i.copy(reactions = i.reactions.filterNot { it.author.isMe } + listOfNotNull(next.takeIf { it.isNotEmpty() }?.let { ChatReaction(it, meNow) }))
                })
            }
        }
        viewModelScope.launch {
            runCatching { container.backend.chatReact(chat, item.id, next) }
                .onSuccess { load() }
                .onFailure { e -> load(); container.toast(e.friendly()) }
        }
    }

    /** Double tap: ❤️ on, or off if it's already my reaction. True when the heart was added. */
    fun toggleHeart(item: ChatItem): Boolean {
        val current = _state.value.items.firstOrNull { it.id == item.id } ?: item
        val adding = current.reactions.firstOrNull { it.author.isMe }?.emoji != HEART
        react(current, HEART)
        return adding
    }

    fun openInfo(item: ChatItem) {
        _state.update { it.copy(info = MessageInfoState(item)) }
        loadInfo(item)
    }

    fun closeInfo() = _state.update { it.copy(info = null) }

    private fun loadInfo(item: ChatItem) {
        viewModelScope.launch {
            runCatching { container.backend.chatReceipts(chat, item.id) }
                .onSuccess { r -> _state.update { s -> if (s.info?.item?.id != item.id) s else s.copy(info = s.info.copy(receipts = r, loading = false, error = if (r == null) "Message info needs a newer Hop core." else null)) } }
                .onFailure { e -> _state.update { s -> if (s.info?.item?.id != item.id) s else s.copy(info = s.info.copy(loading = false, error = e.friendly())) } }
        }
    }

    fun unsend(item: ChatItem) {
        viewModelScope.launch {
            runCatching { container.backend.chatUnsend(chat, item.id) }
                .onSuccess { load() }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    /** Scrolls to [id] and flashes it; one older than the chat has loaded loads further back first. */
    fun jumpTo(id: String) {
        if (_state.value.items.none { it.id == id }) {
            if (window >= DEEP_WINDOW) return container.toast("That message isn't on ${DeviceWords.thisDevice}")
            window = DEEP_WINDOW
            jumpAfterLoad = id
            load()
            return
        }
        _state.update { it.copy(highlight = id) }
        scrollTo.tryEmit(id)
        viewModelScope.launch {
            delay(1_600)
            _state.update { if (it.highlight == id) it.copy(highlight = null) else it }
        }
    }

    // ---- search ----

    fun openSearch() = _state.update { it.copy(searchOpen = true, query = "", matchIndex = 0) }
    fun closeSearch() = _state.update { it.copy(searchOpen = false, query = "", matchIndex = 0, highlight = null) }

    fun onQuery(q: String) {
        _state.update { it.copy(query = q, matchIndex = 0) }
        _state.value.matches.firstOrNull()?.let(::jumpTo)
    }

    /** [older]: towards the start of the chat. */
    fun step(older: Boolean) {
        val s = _state.value
        val m = s.matches
        if (m.isEmpty()) return
        val i = ((s.matchIndex + if (older) 1 else -1) % m.size + m.size) % m.size
        _state.update { it.copy(matchIndex = i) }
        jumpTo(m[i])
    }
}

// ---- The timeline ----------------------------------------------------------------

/** The message list and composer shared by private and group chats. */
@Composable
fun ChatThread(
    vm: ChatThreadViewModel,
    state: ChatThreadState,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    members: List<Profile> = emptyList(),
    intro: @Composable () -> Unit,
    footer: (@Composable () -> Unit)? = null,
    /** Private chats: the other person's name, for "You nudged Aria". */
    peerName: String? = null,
) {
    val list = rememberLazyListState()
    val rows = state.rows
    val reversed = rows.asReversed()
    val haptics = rememberHaptics()
    val clipboard = LocalClipboardManager.current
    val container = LocalAppContainer.current
    val nav = LocalNavigator.current
    var overlay by remember { mutableStateOf<OverlayTarget?>(null) }
    var pickerFor by remember { mutableStateOf<ChatItem?>(null) }
    var reactorsFor by remember { mutableStateOf<ChatItem?>(null) }
    var remindFor by remember { mutableStateOf<ChatItem?>(null) }
    val reminderBook by rememberReminders().book.collectAsState()
    val callBack = social.hop.ui.call.rememberCallLogCallBack()
    val lastMine = state.lastMineId
    val lastSeen = state.lastSeenMineId
    // chat lane (#99): nudge-war counts and high-five combos, from this chat's own nudges.
    val nudges = remember(state.items) { nudgeStates(state.items) }
    val gameAsk by GameOpen.pending.collectAsState()
    // chat lane (#103): lists and countdowns.
    val names = remember(state.items) { chatNames(state.items) }
    // #124: game lines name people who may not have written here yet.
    val noticeNames = remember(names, members, peerName) {
        members.associate { it.feed to it.name } + (if (!vm.isGroup && peerName != null) mapOf(vm.chat to peerName) else emptyMap()) + names
    }
    val admins = rememberChatAdmins(vm.chat)
    val myFeed = rememberMyFeed()
    // Replies: any item can be quoted; its quote is worked out from the original here.
    val byId = remember(state.items) { state.items.associateBy { it.id } }
    val kinds = remember(myFeed, noticeNames, admins, peerName) {
        ChatKindContext(myFeed, noticeNames, if (vm.isGroup) null else vm.chat, admins, peerName)
    }
    var listFor by remember { mutableStateOf<String?>(null) }
    // money lane (#95): expense and payment cards, and their sheets.
    val moneyPeople = social.hop.ui.money.rememberMoneyPeople(vm.chat, state.items)
    social.hop.ui.money.MoneySheets(vm.chat, state.items)
    // chat lane (#109): doodles (on a photo from the chat) and live canvases.
    var doodleBg by remember { mutableStateOf<social.hop.media.Bitmap?>(null) }
    var doodling by remember { mutableStateOf(false) }
    var canvasFor by remember { mutableStateOf<String?>(null) }
    val drawScope = rememberCoroutineScope()
    val drawOn: (String) -> Unit = { hash ->
        drawScope.launch {
            val bmp = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    container.backend.chatMedia(hash)?.let { social.hop.media.ImageCodec.decodeBytes(it, 1600) }
                }
            }.getOrNull()
            if (bmp == null) container.toast("Couldn't open that photo") else { doodleBg = bmp; doodling = true }
        }
    }
    val doodleAsk by DoodleOpen.pending.collectAsState()
    LaunchedEffect(doodleAsk) {
        val a = doodleAsk ?: return@LaunchedEffect
        if (a.chat == vm.chat) { doodleBg = a.background; doodling = true; DoodleOpen.clear() }
    }
    if (doodling) {
        DoodleEditor(doodleBg, onSend = { bmp -> doodling = false; doodleBg = null; vm.sendPhotos(listOf(bmp)) }, onDismiss = { doodling = false; doodleBg = null })
    }
    LaunchedEffect(gameAsk, state.items) {
        val a = gameAsk ?: return@LaunchedEffect
        val item = state.items.firstOrNull { it.id == a.second && a.first == vm.chat } ?: return@LaunchedEffect
        if (item.appCard == social.hop.data.model.ChatAppKind.CANVAS) { canvasFor = item.id; GameOpen.clear() }
    }
    canvasFor?.let { id ->
        val live = state.items.firstOrNull { it.id == id }
        if (live == null) canvasFor = null else LiveCanvasScreen(vm.chat, live, myFeed, onSave = { bmp -> vm.sendPhotos(listOf(bmp)); container.toast("Saved to the chat") }, onDismiss = { canvasFor = null })
    }
    // chat lane (#104): the game open full screen (from its card, or just started).
    var gameFor by remember { mutableStateOf<String?>(null) }
    // fix091: moves on their way, and cards started twice (each opens the game it continues in).
    val gameOutbox by container.gameOutbox.entries.collectAsState()
    val gameDups = remember(state.items) { social.hop.data.GameSessions.duplicates(gameCards(state.items)) }
    LaunchedEffect(gameAsk, state.items) {
        val a = gameAsk ?: return@LaunchedEffect
        if (a.first == vm.chat && state.items.any { it.id == a.second && it.appCard == social.hop.data.model.ChatAppKind.GAME }) { gameFor = a.second; GameOpen.clear() }
    }
    gameFor?.let { asked ->
        val id = gameDups[asked] ?: asked
        val live = state.items.firstOrNull { it.id == id }
        if (live == null) gameFor = null else GameScreen(vm.chat, live, state.items, myFeed, noticeNames, onDismiss = { gameFor = null })
    }
    listFor?.let { id ->
        val live = state.items.firstOrNull { it.id == id }
        if (live == null) listFor = null else ListSheet(vm.chat, live, names, onDismiss = { listFor = null })
    }
    // A tapped quote: the original scrolls into view and flashes; a game or poll that is out of
    // view opens instead, since what matters there is where it stands now.
    val openQuote: (String) -> Unit = { id ->
        val original = byId[id]
        val inView = list.layoutInfo.visibleItemsInfo.any { it.key == id }
        val poll = original?.sharedPost?.takeIf { ChatPolls.question(it.text) != null }
        when {
            original == null || inView -> vm.jumpTo(id)
            original.appCard == social.hop.data.model.ChatAppKind.GAME -> gameFor = id
            poll != null -> nav.thread(poll.id)
            else -> vm.jumpTo(id)
        }
    }
    // The newest row changing (not the count: a capped thread keeps its size) brings it into view.
    LaunchedEffect(state.newestKey) { if (rows.isNotEmpty() && state.highlight == null) list.animateScrollToItem(0) }
    // Coming back to the chat catches up on anything missed meanwhile.
    androidx.lifecycle.compose.LifecycleResumeEffect(vm) {
        vm.load()
        onPauseOrDispose { }
    }
    // A message asked for from elsewhere (the info page, a reminder) comes into view once loaded.
    val jump by ChatJump.pending.collectAsState()
    LaunchedEffect(jump, state.loading) {
        if (!state.loading && state.items.isNotEmpty()) ChatJump.take(vm.chat)?.let { id -> delay(120); vm.jumpTo(id) }
    }
    LaunchedEffect(vm) {
        vm.scrollTo.collect { id ->
            val i = vm.state.value.rows.asReversed().indexOfFirst { it.key == id }
            if (i >= 0) list.animateScrollToItem(i)
        }
    }
    // chat: this chat's wallpaper behind the messages (the composer keeps the plain background).
    val wallpaper = rememberChatWallpaper(vm.chat)
    val colors = HopTheme.colors
    Column(modifier) {
        // jam: the chat's live Jam stays in reach above the messages.
        social.hop.ui.jam.JamChatBar(vm.chat, state.items)
        CountdownBar(vm.chat, state.items, myFeed) // chat lane (#103)
        // jam (#92): or a friend here is in a personal Jam I can see (one bar at a time).
        val chatJam = remember(state.items) { social.hop.jam.JamChats.active(state.items) }
        if (chatJam == null) {
            val feeds = remember(vm.chat, members) { if (vm.isGroup) members.filterNot { it.isMe }.map { it.feed } else listOf(vm.chat) }
            social.hop.ui.jam.FriendJamBar(feeds)
        }
        Box(Modifier.weight(1f).chatWallpaper(wallpaper, colors)) {
            LazyColumn(
                Modifier.fillMaxSize().testTag("chat"),
                state = list,
                reverseLayout = true,
                contentPadding = PaddingValues(horizontal = Space.page, vertical = 12.dp),
            ) {
                itemsIndexed(reversed, key = { _, r -> r.key }) { i, row ->
                    val older = reversed.getOrNull(i + 1)
                    val newer = reversed.getOrNull(i - 1)
                    val showTime = older == null || row.ts - older.ts > 30 * 60_000
                    Column(Modifier.fillMaxWidth().animateItem()) {
                        if (showTime) TimeDivider(row.ts)
                        val replyTo = row.replyTarget(byId)
                        ReplySwipe(row.key, if (enabled && replyTo != null) ({ haptics.threshold(); vm.reply(replyTo) }) else null, state.highlight == row.key) {
                            when (row) {
                                is ChatRow.System -> if (row.item.nudge) {
                                    val (war, combo) = nudges[row.item.id] ?: (1 to false)
                                    NudgeSticker(row.item, peerName, war, combo, lifted = overlay?.item?.id == row.item.id) { bounds -> haptics.longPress(); overlay = OverlayTarget(row.item, bounds) }
                                } else {
                                    SystemNote(row.item.event.orEmpty())
                                }
                                is ChatRow.Call -> social.hop.ui.call.CallLogRow(row.entry, callBack)
                                is ChatRow.Jam -> social.hop.ui.jam.JamLogRow(row.log)
                                is ChatRow.JamsEnded -> social.hop.ui.jam.JamsEndedRow(row.invites.size.coerceAtLeast(row.logs.size), row.ts, row.logs)
                                is ChatRow.GamePings -> GameNoticeLine(pingText(row.pings, myFeed, noticeNames, if (vm.isGroup) null else vm.chat), row.type, "game-pings") { gameFor = row.card }
                                is ChatRow.GameLeft -> GameNoticeLine(leaveText(row.leave, myFeed, noticeNames), row.leave.type, "game-left") { gameFor = row.leave.card }
                                is ChatRow.Message -> {
                                    val m = row.item
                                    fun same(o: ChatRow?) = o is ChatRow.Message && o.item.author.feed == m.author.feed && abs(o.ts - m.ts) <= 10 * 60_000
                                    // chat lane: cards (lists, countdowns); a card that doesn't read shows its text.
                                    val cardLongPress = { b: androidx.compose.ui.geometry.Rect -> if (!row.pending && !m.removed) { haptics.longPress(); overlay = OverlayTarget(m, b) } }
                                    val list = if (m.appCard == social.hop.data.model.ChatAppKind.LIST) m.sharedList() else null
                                    val countdown = if (m.appCard == social.hop.data.model.ChatAppKind.COUNTDOWN) m.countdown(admins) else null
                                    val game = if (m.appCard == social.hop.data.model.ChatAppKind.GAME) m.withOutbox(gameOutbox, myFeed).game() else null
                                    val canvas = if (m.appCard == social.hop.data.model.ChatAppKind.CANVAS) m.canvasStrokes() else null
                                    if (moneyPeople.inFileBurst(m.id)) {
                                        // money lane (#94): drawn in the grouped card of the files sent with it.
                                    } else if (social.hop.ui.money.moneyCardReads(m)) { // money lane (#95): expenses and payments
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { social.hop.ui.money.MoneyCard(vm.chat, m, moneyPeople) }
                                    } else if (social.hop.data.ViewOnce.of(m) != null) {
                                        val once = social.hop.data.ViewOnce.of(m)!!
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) {
                                            ViewOnceCardFor(vm.chat, m, once, myFeed, names, if (vm.isGroup) members.count { !it.isMe } else 1)
                                        }
                                    } else if (social.hop.jam.PlaylistCards.of(m) != null) { // jam (#125): a shared playlist
                                        val card = social.hop.jam.PlaylistCards.of(m)!!
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { social.hop.ui.jam.PlaylistCardFor(vm.chat, m, card) }
                                    } else if (canvas != null) {
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { CanvasCard(canvas) { canvasFor = m.id } }
                                    } else if (game != null) {
                                        val winner = gameDups[m.id]
                                        if (winner != null) {
                                            DuplicateGameNote(game.card.type) { gameFor = winner }
                                        } else {
                                            val delivery = social.hop.data.GameDelivery.mine(m.id, m.apps, gameOutbox)
                                            CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { GameCardView(m, game, myFeed, noticeNames, if (vm.isGroup) null else vm.chat, delivery) { gameFor = m.id } }
                                        }
                                    } else if (list != null) {
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { ListCard(vm.chat, m, list, names) { listFor = m.id } }
                                    } else if (countdown != null) {
                                        CardRow(m, vm.isGroup && !m.fromMe, cardLongPress) { CountdownCard(vm.chat, m, countdown, myFeed, admins) }
                                    } else MessageRow(
                                        m,
                                        showAuthor = vm.isGroup && !m.fromMe,
                                        startsGroup = !same(older),
                                        endsGroup = !same(newer),
                                        pending = row.pending,
                                        lifted = overlay?.item?.id == m.id,
                                        query = if (state.searchOpen) state.query.trim() else "",
                                        seenBy = if (vm.isGroup && m.id == lastMine && state.receiptsOn) m.seenBy else 0,
                                        seenLabel = m.id == lastSeen,
                                        quote = m.reply?.let { r -> r.preview(byId[r.id], kinds) },
                                        onLongPress = { bounds -> if (!row.pending && !m.removed) { haptics.longPress(); overlay = OverlayTarget(m, bounds) } },
                                        onDoubleTap = if (enabled && !row.pending && !m.removed) {
                                            { vm.toggleHeart(m).also { added -> if (added) haptics.tick() } }
                                        } else {
                                            null
                                        },
                                        onQuote = openQuote,
                                        onReactions = { reactorsFor = m },
                                        onReact = { e -> haptics.tick(); vm.react(m, e) },
                                        onAuthor = { nav.profile(m.author.feed) },
                                        reminderAt = reminderBook.forMessage(vm.chat, m.id)?.at,
                                        onReminder = { remindFor = m },
                                    )
                                }
                            }
                        }
                    }
                }
                item("intro") { intro() }
            }
        }
        if (footer != null) {
            footer()
        } else {
            ChatComposer(vm, state, enabled, members, kinds)
        }
    }
    overlay?.let { target ->
        val item = state.items.firstOrNull { it.id == target.item.id } ?: target.item
        val mine = item.fromMe
        // chat lane: a card is reacted to, replied to and reminded about, never copied, edited or forwarded as text.
        val cardList = if (item.appCard == social.hop.data.model.ChatAppKind.LIST) item.sharedList() else null
        val cardCountdown = if (item.appCard == social.hop.data.model.ChatAppKind.COUNTDOWN) item.countdown(admins) else null
        val cardGame = if (item.appCard == social.hop.data.model.ChatAppKind.GAME) item.game() else null
        val cardCanvas = if (item.appCard == social.hop.data.model.ChatAppKind.CANVAS) item.canvasStrokes() else null
        // chat lane (#121): a view-once photo is never copied, forwarded or drawn on; a reply quotes only "View-once photo".
        val viewOnce = social.hop.data.ViewOnce.isViewOnce(item)
        val cardMoney = social.hop.ui.money.moneyCardReads(item) // money lane (#95)
        val cardPlaylist = social.hop.jam.PlaylistCards.of(item) != null // jam (#125)
        // A nudge too: it has no words to copy, edit or forward.
        val isCard = cardList != null || cardCountdown != null || cardGame != null || cardCanvas != null || viewOnce || cardMoney || cardPlaylist || item.nudge
        MessageOverlay(
            target.copy(item = item),
            OverlayActions(
                onReact = { e -> haptics.tick(); vm.react(item, e) },
                onMoreEmoji = { pickerFor = item },
                onReply = if (enabled) ({ vm.reply(item) }) else null,
                onCopy = if (!isCard && !item.text.isNullOrEmpty()) ({ clipboard.setText(AnnotatedString(item.text)); container.toast("Copied") }) else null,
                onInfo = if (mine) ({ vm.openInfo(item) }) else null,
                onEdit = if (!isCard && mine && (item.sharedPost == null || !item.text.isNullOrEmpty())) ({ vm.startEdit(item) }) else null,
                onUnsend = if (mine) ({ vm.unsend(item) }) else null,
                onForward = if (!isCard && social.hop.data.ChatForward.canForward(item)) ({ nav.go(Routes.forward(vm.chat, item.id)) }) else null,
                onRemind = { remindFor = item },
                onDraw = item.media.firstOrNull { it.kind == ChatMediaKind.IMAGE && it.available }?.takeIf { !isCard }?.let { m -> { drawOn(m.hash) } },
            ),
            onDismiss = { overlay = null },
        ) {
            when {
                item.nudge -> nudges[item.id].let { n -> NudgeSticker(item, peerName, n?.first ?: 1, n?.second == true, lifted = false) {} }
                cardMoney -> social.hop.ui.money.MoneyCard(vm.chat, item, moneyPeople)
                cardList != null -> ListCard(vm.chat, item, cardList, names) {}
                cardGame != null -> GameCardView(item, cardGame, myFeed, names) {}
                cardCanvas != null -> CanvasCard(cardCanvas) {}
                cardCountdown != null -> CountdownCard(vm.chat, item, cardCountdown, myFeed, admins)
                viewOnce -> social.hop.data.ViewOnce.of(item)?.let { ViewOnceBubble(item, if (item.fromMe) ViewOnceLook.Sent else ViewOnceLook.Opened, emptyList(), 1, emptyList()) {} }
                else -> Bubble(item, startsGroup = true, endsGroup = true, pending = false, query = "", onQuote = {}, interactive = false)
            }
        }
    }
    pickerFor?.let { item ->
        val fresh = state.items.firstOrNull { it.id == item.id } ?: item
        EmojiPickerSheet(
            current = fresh.reactions.firstOrNull { it.author.isMe }?.emoji,
            onPick = { e -> haptics.tick(); vm.react(fresh, e); pickerFor = null },
            onDismiss = { pickerFor = null },
        )
    }
    reactorsFor?.let { item ->
        val fresh = state.items.firstOrNull { it.id == item.id } ?: item
        ReactorsSheet(
            fresh.reactions,
            onDismiss = { reactorsFor = null },
            onRemoveMine = { fresh.reactions.firstOrNull { it.author.isMe }?.let { vm.react(fresh, it.emoji) }; reactorsFor = null },
        )
    }
    remindFor?.let { item -> RemindSheet(vm.chat, item) { remindFor = null } }
    state.info?.let { info -> MessageInfoSheet(info, vm.isGroup, state.receiptsOn, onDismiss = vm::closeInfo) }
}

@Composable
internal fun SystemNote(text: String) {
    Text(
        text,
        style = HopTheme.type.caption,
        color = HopTheme.colors.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("system-line"),
    )
}

/**
 * Swipe right to reply, on any row that quotes something ([onReply] null: none): the row slides,
 * the reply arrow shows behind it, and letting go past the mark replies. A row asked for from a
 * quote or a search ([highlighted]) flashes.
 */
@Composable
private fun ReplySwipe(key: String, onReply: (() -> Unit)?, highlighted: Boolean, content: @Composable () -> Unit) {
    val c = HopTheme.colors
    val threshold = with(LocalDensity.current) { 64.dp.toPx() }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var armed by remember { mutableStateOf(false) }
    val flash = remember { Animatable(0f) }
    val reply by androidx.compose.runtime.rememberUpdatedState(onReply)
    LaunchedEffect(highlighted) {
        if (highlighted) {
            flash.snapTo(1f)
            flash.animateTo(0f, tween(1_400))
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .background(c.accent.copy(alpha = 0.16f * flash.value), RoundedCornerShape(12.dp))
            .pointerInput(key, onReply != null) {
                if (reply == null) return@pointerInput
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (armed) reply?.invoke()
                        armed = false
                        scope.launch { drag.animateTo(0f, tween(180)) }
                    },
                    onDragCancel = { armed = false; scope.launch { drag.animateTo(0f) } },
                ) { _, dx ->
                    val next = (drag.value + dx).coerceIn(0f, threshold * 1.4f)
                    scope.launch { drag.snapTo(next) }
                    val nowArmed = next >= threshold
                    if (nowArmed && !armed) haptics.select()
                    armed = nowArmed
                }
            },
    ) {
        // The reply arrow appears behind the row as it slides right.
        if (drag.value > 4f) {
            Icon(
                HopIcons.Reply,
                null,
                Modifier.align(Alignment.CenterStart).padding(start = 4.dp).size(20.dp),
                tint = (if (armed) c.accent else c.secondary).copy(alpha = (drag.value / threshold).coerceIn(0f, 1f)),
            )
        }
        Box(Modifier.fillMaxWidth().offset { IntOffset(drag.value.roundToInt(), 0) }) { content() }
    }
}

@Composable
private fun MessageRow(
    m: ChatItem,
    showAuthor: Boolean,
    startsGroup: Boolean,
    endsGroup: Boolean,
    pending: Boolean,
    lifted: Boolean,
    query: String,
    seenBy: Int,
    /** The newest of my messages they have seen: it alone says "Seen". */
    seenLabel: Boolean,
    /** The quote on a reply, worked out from the original. */
    quote: ReplyPreview?,
    onLongPress: (Rect) -> Unit,
    /** Toggles ❤️; true when it was added (the heart pops). */
    onDoubleTap: (() -> Boolean)?,
    onQuote: (String) -> Unit,
    onReactions: () -> Unit,
    onReact: (String) -> Unit,
    /** groups: the sender's avatar or name was tapped (opens their profile). */
    onAuthor: () -> Unit,
    /** chat: when this phone will remind me about the message, if it will. */
    reminderAt: Long? = null,
    onReminder: () -> Unit = {},
) {
    val longPress by androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val doubleTap by androidx.compose.runtime.rememberUpdatedState(onDoubleTap)
    val c = HopTheme.colors
    var heart by remember { mutableIntStateOf(0) }
    var bubbleBounds by remember { mutableStateOf(Rect.Zero) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (startsGroup) 8.dp else 2.dp),
        horizontalArrangement = if (m.fromMe) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom,
    ) {
        if (showAuthor) {
            Box(Modifier.width(28.dp)) {
                // A 48dp target, reaching more up (the empty column beside the bubble) than down (the next row).
                if (endsGroup) {
                    Avatar(
                        m.author,
                        28.dp,
                        Modifier
                            .opensProfile(m.author, outsetX = 10.dp, outsetTop = 12.dp, outsetBottom = 8.dp, bounded = false, onOpen = onAuthor)
                            .testTag("sender-avatar"),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        Column(horizontalAlignment = if (m.fromMe) Alignment.End else Alignment.Start) {
            if (showAuthor && startsGroup) {
                Text(
                    m.author.name,
                    style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.secondary,
                    modifier = Modifier
                        // Up into the row's top padding only: the message above keeps its taps.
                        .opensProfile(m.author, outsetTop = 8.dp, outsetBottom = 0.dp, onOpen = onAuthor)
                        .padding(start = 12.dp, end = 8.dp, bottom = 3.dp)
                        .testTag("sender-name"),
                )
            }
            Box(
                Modifier
                    .onGloballyPositioned { bubbleBounds = Rect(it.positionOnScreen(), it.size.toSize()) }
                    // Hidden while the overlay shows its lifted copy.
                    .graphicsLayer { alpha = if (lifted) 0f else 1f }
                    .bubbleGestures(
                        m.id,
                        onLongPress = { longPress(bubbleBounds) },
                        onDoubleTap = if (onDoubleTap != null) ({ _ -> if (doubleTap?.invoke() == true) heart++ }) else null,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Bubble(m, startsGroup, endsGroup, pending, query, onQuote, quote)
                HeartPop(heart)
            }
            if (m.reactions.isNotEmpty()) ReactionChips(m.id, m.reactions, onToggle = onReact, onOpen = onReactions)
            if (reminderAt != null) ReminderChip(reminderAt, onReminder)
            if (m.fromMe && (endsGroup || seenLabel)) MetaLine(m, pending, seenBy, seenLabel)
            else if (m.edited && endsGroup) Text("edited", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        }
    }
}

@Composable
private fun Bubble(
    m: ChatItem,
    startsGroup: Boolean,
    endsGroup: Boolean,
    pending: Boolean,
    query: String,
    onQuote: (String) -> Unit,
    /** The quote on a reply, worked out from the original (null: the core's summary). */
    quote: ReplyPreview? = null,
    /** False for the copy in the long-press overlay: nothing inside reacts to touch. */
    interactive: Boolean = true,
) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val big = 20.dp
    val small = 6.dp
    val shape = if (m.fromMe) {
        RoundedCornerShape(topStart = big, topEnd = if (startsGroup) big else small, bottomEnd = if (endsGroup) big else small, bottomStart = big)
    } else {
        RoundedCornerShape(topStart = if (startsGroup) big else small, topEnd = big, bottomEnd = big, bottomStart = if (endsGroup) big else small)
    }
    val ink = if (m.fromMe) c.onBubbleMine else c.onBubbleTheirs
    val fill = if (m.fromMe) c.bubbleMine.copy(alpha = if (pending) 0.6f else 1f) else c.bubbleTheirs
    if (m.removed) {
        Text(
            "Message removed",
            style = HopTheme.type.body.copy(fontStyle = FontStyle.Italic),
            color = c.secondary,
            modifier = Modifier
                .widthIn(max = 290.dp)
                .border(1.dp, c.hairline, shape)
                .padding(horizontal = 14.dp, vertical = 9.dp)
                .testTag("bubble-removed"),
        )
        return
    }
    m.jam?.let { social.hop.ui.jam.JamInviteCard(m, it, interactive); return }
    val onlyMedia = m.text.isNullOrEmpty() && m.reply == null && m.sharedPost == null && m.media.any { it.kind == ChatMediaKind.IMAGE }
    Column(
        Modifier
            .widthIn(max = 290.dp)
            .clip(shape)
            .background(if (onlyMedia) Color.Transparent else fill)
            .then(if (interactive) Modifier else Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } })
            .padding(if (onlyMedia) 0.dp else 4.dp)
            .testTag(if (!interactive) "bubble-lifted" else if (m.fromMe) "bubble-me" else "bubble-them"),
    ) {
        if (m.forwarded) ForwardedLabel(ink, padded = onlyMedia)
        m.reply?.let { r ->
            ReplyQuote(r.author?.name, quote ?: r.preview(null, ChatKindContext()), ink, onClick = { onQuote(r.id) })
        }
        m.media.forEach { media ->
            when (media.kind) {
                ChatMediaKind.IMAGE -> ChatPhoto(media, if (onlyMedia) shape else RoundedCornerShape(16.dp))
                ChatMediaKind.VOICE -> VoiceNote(media, ink)
                else -> Text("An attachment this version can't open", style = HopTheme.type.caption, color = ink.copy(alpha = 0.7f), modifier = Modifier.padding(10.dp))
            }
        }
        m.sharedPost?.let { SharedPostCard(it, ink, onOpen = { nav.thread(it.id) }, onAuthor = { nav.profile(it.author.feed) }) }
        if (!m.text.isNullOrEmpty()) {
            // links: mentions by display name, links open the in-app browser, the first link gets a card
            // (a page preview, a YouTube video that plays in place, or the picture), in DMs and groups.
            val names = social.hop.ui.components.rememberMentionNames(m.text)
            val cardUrl = remember(m.text) { if (m.media.isEmpty() && m.sharedPost == null) social.hop.links.LinkText.firstUrl(m.text) else null }
            val shown = remember(m.text, cardUrl) { social.hop.links.LinkText.withoutTrailingUrl(m.text, cardUrl) }
            val text = remember(shown, query, ink, names) { highlightQuery(chatLinkify(shown, ink, names), query, c.accent) }
            if (shown.isNotEmpty()) {
                ChatText(
                    text,
                    style = HopTheme.type.body,
                    color = ink,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp).testTag("bubble-text"),
                    onLink = { nav.browser(it) },
                    onMention = { nav.search("@$it") },
                )
            }
            cardUrl?.let { social.hop.ui.components.LinkCard(it, Modifier.padding(2.dp).widthIn(min = 220.dp).testTag("chat-link-card")) }
        }
    }
}

/** chat: the small "Forwarded" line at the top of a forwarded message. */
@Composable
private fun ForwardedLabel(ink: Color, padded: Boolean) {
    Row(
        Modifier.padding(start = if (padded) 4.dp else 8.dp, end = 8.dp, top = if (padded) 2.dp else 4.dp, bottom = 2.dp).testTag("bubble-forwarded"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Forward, null, Modifier.size(12.dp), tint = ink.copy(alpha = 0.65f))
        Spacer(Modifier.width(4.dp))
        Text("Forwarded", style = HopTheme.type.caption.copy(fontStyle = FontStyle.Italic), color = ink.copy(alpha = 0.65f))
    }
}

private fun highlightQuery(text: AnnotatedString, query: String, color: Color): AnnotatedString {
    if (query.isEmpty()) return text
    val b = AnnotatedString.Builder(text)
    var from = 0
    val s = text.text
    while (true) {
        val i = s.indexOf(query, from, ignoreCase = true)
        if (i < 0) break
        b.addStyle(androidx.compose.ui.text.SpanStyle(background = color.copy(alpha = 0.35f)), i, i + query.length)
        from = i + query.length
    }
    return b.toAnnotatedString()
}

@Composable
private fun ReplyQuote(author: String?, quote: ReplyPreview, ink: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(bottom = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(ink.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("reply-quote"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(2.dp).height(28.dp).background(ink.copy(alpha = 0.5f), RoundedCornerShape(1.dp)))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(author ?: "Earlier message", style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1)
            Text(
                quote.line,
                style = HopTheme.type.caption,
                color = ink.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("reply-quote-text"),
            )
        }
    }
}

@Composable
private fun MetaLine(m: ChatItem, pending: Boolean, seenBy: Int, seenLabel: Boolean) {
    val c = HopTheme.colors
    val tick = if (pending) ChatTick.Pending else m.tick ?: ChatTick.Pending
    // An older message they've seen says nothing: "Seen" sits under the newest one only (#124).
    if (tick == ChatTick.Seen && !seenLabel) {
        if (m.edited) Text("edited", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        return
    }
    Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (m.edited) Text("edited · ", style = HopTheme.type.caption, color = c.tertiary)
        Ticks(tick)
        // Groups: who has read my newest message so far.
        if (seenBy > 0 && tick != ChatTick.Seen) {
            Text(" · Seen by $seenBy", style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.tertiary, modifier = Modifier.testTag("seen-by"))
        }
    }
}

/** One tick: a pub has it. Two: their phone has it (every member's). Two in accent: seen (by everyone). */
@Composable
internal fun Ticks(tick: ChatTick, modifier: Modifier = Modifier, seenText: Boolean = true) {
    val c = HopTheme.colors
    val label = when (tick) {
        ChatTick.Pending -> "Sending"
        ChatTick.Sent -> "Sent"
        ChatTick.Delivered -> "Delivered"
        ChatTick.Seen -> "Seen"
    }
    Row(modifier.semantics { contentDescription = label }.testTag("tick-${tick.name.lowercase()}"), verticalAlignment = Alignment.CenterVertically) {
        when (tick) {
            ChatTick.Pending -> Canvas(Modifier.size(10.dp)) {
                drawCircle(c.tertiary, radius = size.minDimension / 2 - 1.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx()))
            }
            ChatTick.Sent -> Icon(HopIcons.Check, null, Modifier.size(13.dp), tint = c.tertiary)
            ChatTick.Delivered, ChatTick.Seen -> {
                val tint = if (tick == ChatTick.Seen) c.accent else c.tertiary
                Box(Modifier.width(18.dp).height(13.dp)) {
                    Icon(HopIcons.Check, null, Modifier.size(13.dp), tint = tint)
                    Icon(HopIcons.Check, null, Modifier.size(13.dp).offset(x = 5.dp), tint = tint)
                }
            }
        }
        if (tick == ChatTick.Seen && seenText) Text(" Seen", style = HopTheme.type.caption, color = c.tertiary)
    }
}

// ---- Attachments -----------------------------------------------------------------

/** Decrypted attachment bytes; asks peers for it when it isn't on this phone. */
@Composable
private fun rememberChatMedia(media: ChatMedia): ByteArray? {
    val container = LocalAppContainer.current
    val bytes by produceState<ByteArray?>(null, media.hash, media.available) {
        value = runCatching { container.backend.chatMedia(media.hash) }.getOrNull()
        if (value == null) runCatching { container.backend.fetchChatMedia(media.hash) }
    }
    return bytes
}

@Composable
private fun ChatPhoto(media: ChatMedia, shape: RoundedCornerShape) {
    val c = HopTheme.colors
    val store = LocalAppContainer.current.images
    val cached = remember(media.hash) { store.cachedChatPhoto(media.hash) }
    // Bytes are only read when the photo isn't decoded already, or when it moves (a GIF).
    val bytes = if (cached == null || social.hop.ui.common.AnimatedPictures.known(media.hash)) rememberChatMedia(media) else null
    val moving = social.hop.ui.common.rememberAnimatedPainter(media.hash, bytes)
    // Decoded off the main thread, so scrolling a chat full of photos doesn't stutter.
    val decoded by produceState(cached, media.hash, bytes) {
        if (value == null && bytes != null) value = store.chatPhoto(media.hash, bytes)
    }
    val bitmap = decoded?.asBitmap()
    val preview = remember(media.preview) { if (media.preview.isNotEmpty()) ImageCodec.decodeBytes(media.preview, 64) else null }
    val reduced = HopTheme.reducedMotion
    val reveal = remember(media.hash) { Animatable(if (cached != null) 1f else 0f) }
    LaunchedEffect(decoded) {
        if (decoded != null && reveal.value < 1f) {
            if (reduced) reveal.snapTo(1f) else reveal.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
        }
    }
    // The spinner waits a moment: a photo that loads quickly never flashes one.
    var slow by remember(media.hash) { mutableStateOf(false) }
    LaunchedEffect(media.hash) { delay(500); slow = true }
    val ratio = if (media.width > 0 && media.height > 0) (media.width.toFloat() / media.height).coerceIn(0.6f, 1.8f) else 1f
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier
            .width(240.dp)
            .aspectRatio(ratio)
            .padding(vertical = 1.dp)
            .clip(shape)
            .background(c.raised)
            .clickable(enabled = bitmap != null) { open = true }
            .testTag("chat-photo"),
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null && reveal.value < 1f) {
            Image(preview.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        decoded?.let {
            Image(it, "Photo", Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }, contentScale = ContentScale.Crop)
        }
        // A GIF plays over its first frame once its frames are ready.
        moving?.let { Image(it, "GIF", Modifier.fillMaxSize().testTag("chat-gif"), contentScale = ContentScale.Crop) }
        if (decoded == null && slow) ThinSpinner(18.dp, HopTheme.colors.onStage)
    }
    if (open && bitmap != null) {
        Dialog(onDismissRequest = { open = false }, properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
        )) {
            Box(
                Modifier.fillMaxSize().background(HopTheme.colors.stage).clickable { open = false }.testTag("chat-photo-viewer"),
                contentAlignment = Alignment.Center,
            ) {
                if (moving != null) {
                    Image(moving, "GIF", Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)), contentScale = ContentScale.Fit)
                } else {
                    Image(bitmap.asImageBitmap(), "Photo", Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
                }
            }
        }
    }
}

@Composable
private fun VoiceNote(media: ChatMedia, ink: Color) {
    val context = LocalPlatformContext.current
    val player = remember { voicePlayer(context) }
    val playing by player.playing.collectAsState()
    val bytes = rememberChatMedia(media)
    val isMine = playing == media.hash
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isMine) {
        while (isMine) {
            progress = player.progress()
            delay(80)
        }
        progress = 0f
    }
    Row(
        Modifier.widthIn(min = 200.dp).padding(horizontal = 6.dp, vertical = 6.dp).testTag("voice-note"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(ink.copy(alpha = 0.12f))
                .clickable(enabled = bytes != null) { if (isMine) player.stop() else player.play(media.hash, bytes!!) }
                .semantics { contentDescription = if (isMine) "Pause" else "Play voice message" },
            contentAlignment = Alignment.Center,
        ) {
            when {
                bytes == null -> ThinSpinner(14.dp, ink)
                isMine -> Canvas(Modifier.size(12.dp)) {
                    drawRect(ink, Offset(0f, 0f), Size(size.width * 0.35f, size.height))
                    drawRect(ink, Offset(size.width * 0.65f, 0f), Size(size.width * 0.35f, size.height))
                }
                else -> Canvas(Modifier.size(12.dp)) {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(size.width * 0.15f, 0f); lineTo(size.width, size.height / 2); lineTo(size.width * 0.15f, size.height); close()
                    }
                    drawPath(p, ink)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Waveform(media.preview, progress, ink, Modifier.weight(1f).height(26.dp))
        Spacer(Modifier.width(10.dp))
        Text(clock(media.durationMs), style = HopTheme.type.caption, color = ink.copy(alpha = 0.75f))
    }
}

private var sharedPlayer: VoicePlayer? = null
private fun voicePlayer(context: social.hop.platform.PlatformContext): VoicePlayer =
    sharedPlayer ?: VoicePlayer(context.applicationContext).also { sharedPlayer = it }

@Composable
private fun Waveform(levels: ByteArray, progress: Float, ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        val bars = if (levels.isEmpty()) ByteArray(32) { 60 } else levels
        val n = bars.size
        val gap = 2.dp.toPx()
        val w = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1.5f)
        for (i in 0 until n) {
            val v = (bars[i].toInt() and 0xff) / 255f
            val h = (size.height * (0.15f + 0.85f * v)).coerceAtLeast(2f)
            val x = i * (w + gap)
            val played = (i + 0.5f) / n <= progress
            drawRoundRect(
                ink.copy(alpha = if (played) 0.95f else 0.35f),
                Offset(x, (size.height - h) / 2),
                Size(w, h),
                CornerRadius(w / 2, w / 2),
            )
        }
    }
}

private fun clock(ms: Long): String = voiceClock(ms)

@Composable
private fun SharedPostCard(post: SharedPost, ink: Color, onOpen: () -> Unit, onAuthor: () -> Unit) {
    val container = LocalAppContainer.current
    val clickable = post.inNetwork
    Column(
        Modifier
            .widthIn(min = 220.dp)
            .padding(2.dp)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, ink.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
            .clickable(enabled = clickable) { if (post.held) onOpen() else container.toast("This post hasn't reached ${DeviceWords.yourDevice} yet") }
            .padding(10.dp)
            .testTag(if (post.inNetwork) "shared-post" else "shared-post-outside"),
    ) {
        // Who wrote it opens their profile (when the post is from my network, like the card itself).
        Row(
            if (clickable) Modifier.opensProfile(post.author, outsetTop = 10.dp, outsetBottom = 4.dp, onOpen = onAuthor).testTag("shared-post-author") else Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(post.author, 20.dp)
            Spacer(Modifier.width(6.dp))
            Text(post.author.name, style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
            Text(" @${post.author.handle}", style = HopTheme.meta(HopTheme.type.caption), color = ink.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (post.text.isNotEmpty()) {
            Text(post.text, style = HopTheme.type.callout, color = ink, maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
        if (post.imageCount > 0) {
            Text(if (post.imageCount == 1) "1 photo" else "${post.imageCount} photos", style = HopTheme.type.caption, color = ink.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))
        }
        if (!post.inNetwork) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(HopIcons.Lock, null, Modifier.size(11.dp), tint = ink.copy(alpha = 0.6f))
                Spacer(Modifier.width(4.dp))
                Text("From outside your network", style = HopTheme.type.caption, color = ink.copy(alpha = 0.6f))
            }
        }
    }
}

// ---- Composer --------------------------------------------------------------------

@Composable
private fun ChatComposer(vm: ChatThreadViewModel, state: ChatThreadState, enabled: Boolean, members: List<Profile>, kinds: ChatKindContext) {
    val composerMe = rememberMyFeed()
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    val haptics = rememberHaptics()
    val container = LocalAppContainer.current
    val pickers = rememberImagePickers(maxEdge = 1600, onImages = vm::sendPhotos, onError = container::toast, onAnimated = vm::sendAnimated)
    // The field keeps its own text and selection; the draft follows it. A draft set from the
    // ViewModel (sent, editing, cancelled: draftVersion moves) is put back into the field.
    val field = androidx.compose.foundation.text.input.rememberTextFieldState(state.draft)
    LaunchedEffect(field) {
        androidx.compose.runtime.snapshotFlow { field.text.toString() }.collect { if (it != vm.state.value.draft) vm.onDraft(it) }
    }
    var shownVersion by remember { mutableIntStateOf(state.draftVersion) }
    LaunchedEffect(state.draftVersion) {
        if (state.draftVersion != shownVersion) {
            shownVersion = state.draftVersion
            val draft = vm.state.value.draft
            if (field.text.toString() != draft) field.setTextAndPlaceCursorAtEnd(draft)
        }
    }
    val text = field.text.toString()
    val cursor = field.selection.end
    val suggestions = remember(members, text, cursor) {
        if (members.isEmpty()) emptyList() else MentionSuggest.active(text, cursor)?.let { MentionSuggest.rank(members, it.query) } ?: emptyList()
    }
    // GIFs and stickers from the keyboard (Gboard and others) or pasted pictures: sent like photos, moving ones animated.
    val receiver = remember(vm, enabled) { chatContentReceiver(context, enabled, container::toast, vm::sendReceived) }
    // Desktop: pictures dropped on the window while this chat is open.
    LaunchedEffect(vm, enabled) { ChatDrops.pictures.collect { (chat, pictures) -> if (enabled && chat == vm.chat) vm.sendReceived(pictures) } }
    // Voice notes: hold the mic, release to send, slide left to cancel, slide up to lock (VoiceMic.kt).
    val mic = remember { VoiceMicState() }
    val recording = mic.recording
    // chat lane: the "+" sheet and what it opens.
    val scope = rememberCoroutineScope()
    var plusOpen by remember { mutableStateOf(false) }
    var chessSetup by remember { mutableStateOf(false) }
    if (chessSetup) {
        ChessSetupSheet(
            onStart = { white, tc ->
                chessSetup = false
                scope.launch {
                    runCatching { startGame(container, vm.chat, social.hop.data.GameType.CHESS, white, tc) }
                        .onSuccess { GameOpen.request(vm.chat, it.id) }
                        .onFailure { container.toast(it.friendly()) }
                }
            },
            onDismiss = { chessSetup = false },
        )
    }
    val doodlePicker = rememberImagePickers(maxEdge = 1600, onImages = { b -> b.firstOrNull()?.let { DoodleOpen.request(vm.chat, it) } }, onError = container::toast)
    // chat lane (#121): a view-once photo, previewed with its "1" toggle before it goes.
    var oncePhoto by remember { mutableStateOf<Bitmap?>(null) }
    val oncePicker = rememberImagePickers(maxEdge = 1600, onImages = { b -> oncePhoto = b.firstOrNull() }, onError = container::toast)
    oncePhoto?.let { photo ->
        ViewOncePreviewSheet(
            photo,
            onSend = { once -> oncePhoto = null; if (once) vm.sendViewOnce(photo) else vm.sendPhotos(listOf(photo)) },
            onDismiss = { oncePhoto = null },
        )
    }
    var plusAction by remember { mutableStateOf<PlusAction?>(null) }
    val plusAvailable = remember(vm.isGroup) {
        if (vm.isGroup) {
            setOf(PlusAction.ViewOnce, PlusAction.Game, PlusAction.List, PlusAction.Countdown, PlusAction.Doodle, PlusAction.Canvas, PlusAction.Split)
        } else {
            setOf(PlusAction.ViewOnce, PlusAction.Nudge, PlusAction.Game, PlusAction.List, PlusAction.Countdown, PlusAction.Doodle, PlusAction.Canvas, PlusAction.Split, PlusAction.File)
        }
    }
    if (plusOpen) {
        ChatPlusSheet(vm.chat, vm.isGroup, plusAvailable, onPick = { plusOpen = false; plusAction = it }, onDismiss = { plusOpen = false })
    }
    when (plusAction) {
        PlusAction.Nudge -> {
            val name by androidx.compose.runtime.produceState("them", vm.chat) { value = runCatching { container.backend.profile(vm.chat).name }.getOrDefault("them") }
            val send = rememberNudgeSender()
            NudgeKindSheet(name, container.nudges.wakeUsed(vm.chat), social.hop.ui.profile.rememberNudgeWait(vm.chat), onPick = { k -> plusAction = null; send(vm.chat, name, k) }, onDismiss = { plusAction = null })
        }
        PlusAction.List -> NewListSheet(vm.chat, onDismiss = { plusAction = null })
        PlusAction.ViewOnce -> LaunchedEffect(Unit) { plusAction = null; oncePicker.pick(1) }
        PlusAction.Game -> GamePickerSheet(
            onPick = { t ->
                plusAction = null
                // fix091: one game of each kind per chat. One going opens instead (asking first
                // if it has gone quiet); today's Hop Words is one per chat a day.
                val today = java.time.LocalDate.now().toEpochDay()
                // Today's Hop Words means the one a new card would be: a card of another content
                // set is a different word, so it is a different game and does not stand in.
                val going = social.hop.data.GameSessions.going(gameCards(state.items), t, today, social.hop.data.GameCard.newContent(t))
                // A quiet game I can't abandon (a group game I'm not in) doesn't hold up a new one.
                val existing = going?.takeIf { e ->
                    !e.staleAt(GameClock.now(container)) || state.items.firstOrNull { it.id == e.id }?.game()?.leaveLabel(composerMe, vm.isGroup) != null
                }
                if (existing == null && t == social.hop.data.GameType.CHESS) { chessSetup = true; return@GamePickerSheet }
                if (existing != null) {
                    GameOpen.request(vm.chat, existing.id)
                } else {
                    scope.launch {
                        runCatching { startGame(container, vm.chat, t) }
                            .onSuccess { GameOpen.request(vm.chat, it.id) }
                            .onFailure { container.toast(it.friendly()) }
                    }
                }
            },
            onDismiss = { plusAction = null },
        )
        PlusAction.Countdown -> CountdownEditor(vm.chat, null, onDismiss = { plusAction = null })
        PlusAction.Split -> LaunchedEffect(Unit) { plusAction = null; social.hop.ui.money.MoneyOpen.request(social.hop.ui.money.MoneyOpen.Add(vm.chat)) } // money lane (#95)
        PlusAction.File -> LaunchedEffect(Unit) { plusAction = null; social.hop.ui.money.MoneyOpen.request(social.hop.ui.money.MoneyOpen.Files(vm.chat)) } // money lane (#94): the Files screen
        PlusAction.Doodle -> DoodleStartSheet(
            onBlank = { plusAction = null; DoodleOpen.request(vm.chat, null) },
            onPhoto = { plusAction = null; doodlePicker.pick(1) },
            onDismiss = { plusAction = null },
        )
        PlusAction.Canvas -> {
            LaunchedEffect(Unit) {
                plusAction = null
                runCatching { ChatApps.start(container, vm.chat, social.hop.data.model.ChatAppKind.CANVAS, social.hop.data.LiveCanvas.fallback(ChatApps.myName(container)), social.hop.data.LiveCanvas.card()) }
                    .onSuccess { GameOpen.request(vm.chat, it.id) }
                    .onFailure { container.toast(it.friendly()) }
            }
        }
        else -> Unit
    }

    Column(Modifier.background(c.background).windowInsetsPadding(WindowInsets.navigationBars)) {
        Hairline()
        if (suggestions.isNotEmpty()) {
            MentionSuggestions(suggestions) { person ->
                val (next, at) = MentionSuggest.insert(text, MentionSuggest.active(text, cursor)!!, cursor, person.handle)
                field.edit {
                    replace(0, length, next)
                    selection = TextRange(at)
                }
            }
            Hairline()
        }
        val strip = state.editing ?: state.replyTo
        if (strip != null) {
            Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 4.dp, top = 6.dp).testTag("reply-strip"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(2.dp).height(30.dp).background(c.accent, RoundedCornerShape(1.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        if (state.editing != null) "Editing" else "Replying to ${if (strip.fromMe) "yourself" else strip.author.name}",
                        style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium),
                        color = c.accentText,
                    )
                    Text(strip.kind(kinds).replyPreview().line, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("reply-strip-text"))
                }
                HopIconButton(HopIcons.Close, "Cancel", vm::cancelStrip)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            if (recording) {
                RecordingStrip(mic, onDelete = { mic.onDelete() }, modifier = Modifier.weight(1f))
            } else {
                if (state.editing == null && plusAvailable.isNotEmpty()) {
                    HopIconButton(ChatIcons.Plus, "Start something", { haptics.tick(); plusOpen = true }, enabled = enabled, modifier = Modifier.testTag("chat-plus"))
                }
                if (state.editing == null) {
                    HopIconButton(HopIcons.Photo, "Send a photo or GIF", { pickers.pick(ChatLimits.MEDIA_PER_MESSAGE) }, enabled = enabled && state.sendingMedia == 0, modifier = Modifier.testTag("chat-photo-pick"))
                    // Only while the field is empty: typing gives the text the room.
                    if (text.isEmpty()) HopIconButton(HopIcons.Camera, "Take a photo", pickers.takePhoto, enabled = enabled && state.sendingMedia == 0, modifier = Modifier.testTag("chat-camera"))
                }
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .background(c.raised, RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    if (text.isEmpty()) {
                        Text(
                            when {
                                !enabled -> "Out of reach"
                                state.sendingMedia > 0 -> "Sending…"
                                else -> "Message"
                            },
                            style = HopTheme.type.body,
                            color = c.tertiary,
                        )
                    }
                    BasicTextField(
                        state = field,
                        enabled = enabled,
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth().then(if (receiver != null) Modifier.contentReceiver(receiver) else Modifier)
                            // Desktop: Enter sends (Shift+Enter: new line), pasting a picture sends it.
                            .chatFieldKeys(
                                onSend = {
                                    val typed = field.text.toString()
                                    if (!state.canSend || (typed.isBlank() && state.editing == null)) false else {
                                        if (state.editing == null) field.clearText()
                                        vm.send(typed)
                                        true
                                    }
                                },
                                onPictures = { if (enabled) vm.sendReceived(it) },
                            )
                            .testTag("chat-field"),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            val showSend = state.draft.isNotBlank() || state.editing != null
            if (showSend) {
                Box(
                    Modifier
                        .size(40.dp)
                        .background(if (state.canSend) c.accent else c.raised, CircleShape)
                        .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 20.dp), enabled = state.canSend) {
                            haptics.send()
                            val typed = field.text.toString()
                            if (state.editing == null && typed.isNotBlank()) field.clearText()
                            vm.send(typed)
                        }
                        .semantics { contentDescription = if (state.editing != null) "Save" else "Send" }
                        .testTag("chat-send"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (state.editing != null) HopIcons.Check else HopIcons.Send, null, Modifier.size(20.dp), tint = if (state.canSend) c.onAccent else c.tertiary)
                }
            } else {
                VoiceMicButton(mic, enabled) { bytes, ms, wave -> vm.sendVoice(bytes, ms, wave) }
            }
        }
    }
}

/**
 * Takes pictures the keyboard inserts (Gboard's GIFs and stickers, any keyboard's rich content)
 * or that are pasted, reads them while the keyboard's read grant lasts, and hands the bytes to
 * [onPictures]. Text and anything else goes on to the field as usual.
 */
/** Keys for the chat field on platforms with a keyboard (desktop); nothing on Android. */
internal expect fun Modifier.chatFieldKeys(onSend: () -> Boolean, onPictures: (List<ByteArray>) -> Unit): Modifier

internal expect fun chatContentReceiver(
    context: social.hop.platform.PlatformContext,
    enabled: Boolean,
    onError: (String) -> Unit,
    onPictures: (List<ByteArray>) -> Unit,
): androidx.compose.foundation.content.ReceiveContentListener?


/** One line for [item] away from its chat (reminders, message info, sharing). */
internal fun previewText(item: ChatItem): String = item.kind(ChatKindContext()).replyPreview().line

// ---- Search bar ------------------------------------------------------------------

/** Replaces the chat header while searching; jumps between matches, newest first. */
@Composable
fun ChatSearchBar(state: ChatThreadState, onQuery: (String) -> Unit, onOlder: () -> Unit, onNewer: () -> Unit, onClose: () -> Unit) {
    val c = HopTheme.colors
    val matches = state.matches
    Column(Modifier.background(c.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.Back, "Close search", onClose)
            Box(Modifier.weight(1f).background(c.raised, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 9.dp)) {
                if (state.query.isEmpty()) Text("Search this chat", style = HopTheme.type.body, color = c.tertiary)
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                BasicTextField(
                    value = state.query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("chat-search-field"),
                )
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
            Text(
                when {
                    state.query.isBlank() -> ""
                    matches.isEmpty() -> "0"
                    else -> "${state.matchIndex + 1}/${matches.size}"
                },
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = 8.dp).testTag("chat-search-count"),
            )
            HopIconButton(HopIcons.Chevron, "Older match", onOlder, enabled = matches.size > 1, modifier = Modifier.rotate(-90f).testTag("chat-search-older"))
            HopIconButton(HopIcons.Chevron, "Newer match", onNewer, enabled = matches.size > 1, modifier = Modifier.rotate(90f).testTag("chat-search-newer"))
        }
        Hairline()
    }
}


/** Kept for the time divider used by both chat screens. */
@Composable
internal fun ChatTime(ts: Long) = Text(Format.chat(ts, LocalNow.current), style = HopTheme.meta(HopTheme.type.caption), color = HopTheme.colors.secondary)
