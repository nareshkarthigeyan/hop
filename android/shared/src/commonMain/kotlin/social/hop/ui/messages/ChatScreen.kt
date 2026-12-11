package social.hop.ui.messages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.hopLength
import social.hop.data.model.ChatMessage
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.LocalNow
import social.hop.ui.components.opensProfile
import social.hop.ui.compose.MentionSuggest
import social.hop.ui.compose.MentionSuggestions
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

data class ChatState(
    val peer: Profile? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

/** The person on the other side; the timeline itself is [ChatThreadViewModel]. */
class ChatViewModel(private val container: AppContainer, private val feed: String) : ViewModel() {
    private val _state = MutableStateFlow(ChatState())
    val state = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            container.backend.events
                .filter { (it is HopEvent.ProfilesChanged && feed in it.feeds) || it is HopEvent.TimelineChanged }
                .collect { load() }
        }
    }

    fun load() {
        viewModelScope.launch {
            runCatching { container.backend.profile(feed) }
                .onSuccess { p -> _state.update { it.copy(peer = p, loading = false, error = null) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }
}

@Composable
fun ChatScreen(feed: String) {
    val vm = hopViewModel(key = "chat-$feed") { ChatViewModel(it, feed) }
    val thread = hopViewModel(key = "chat-thread-$feed") { ChatThreadViewModel(it, feed) }
    val state by vm.state.collectAsStateWithLifecycle()
    val ts by thread.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors

    val startCall = social.hop.ui.call.rememberCallStarter()
    ChatScaffold(header = {
        if (ts.searchOpen) {
            ChatSearchBar(ts, thread::onQuery, onOlder = { thread.step(older = true) }, onNewer = { thread.step(older = false) }, onClose = thread::closeSearch)
        } else {
            ChatHeader(
                state.peer,
                typing = ts.typing.isNotEmpty(),
                onBack = nav::back,
                onProfile = { state.peer?.let { nav.go(Routes.chatInfo(it.feed)) } },
                onCall = { video -> state.peer?.let { startCall(it, video) } },
                onSearch = thread::openSearch,
            )
        }
    }) {
        if (state.loading || ts.loading) {
            Box(Modifier.weight(1f)) { CenteredLoader() }
        } else {
            ChatThread(
                thread,
                ts,
                enabled = state.peer?.reachable == true,
                modifier = Modifier.weight(1f),
                intro = { state.peer?.let { ChatIntro(it) } },
                peerName = state.peer?.name,
            )
        }
    }
}

@Composable
private fun ChatHeader(peer: Profile?, typing: Boolean, onBack: () -> Unit, onProfile: () -> Unit, onCall: (Boolean) -> Unit, onSearch: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.background(c.background).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HopIconButton(HopIcons.Back, "Back", onBack)
            if (peer != null) {
                // The person opens their profile (36dp tall, reaching into the bar's padding to 48dp).
                Row(
                    Modifier
                        .weight(1f)
                        .opensProfile(peer, outsetTop = 6.dp, outsetBottom = 6.dp, onOpen = onProfile)
                        .testTag("chat-peer"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(peer, 32.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(peer.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        // chat: "typing…" while they type (and I have the setting on).
                        if (typing) {
                            Text(social.hop.data.ChatTyping.label(listOf(peer.name), group = false)!!, style = HopTheme.type.caption, color = c.accentText, maxLines = 1, modifier = Modifier.testTag("chat-typing"))
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(HopIcons.Lock, null, Modifier.size(11.dp), tint = c.secondary)
                                Spacer(Modifier.width(4.dp))
                                Text("Private to you two", style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
                            }
                        }
                    }
                }
                ChatMoreButton(peer.feed, onSearch)
                if (peer.reachable && !peer.blocked) {
                    social.hop.ui.jam.JamHeaderButton(peer.feed, Modifier.testTag("chat-jam-top"))
                    HopIconButton(HopIcons.Phone, "Voice call", { onCall(false) }, modifier = Modifier.testTag("chat-call"))
                    HopIconButton(HopIcons.Video, "Video call", { onCall(true) }, modifier = Modifier.testTag("chat-video"))
                }
            }
        }
        Hairline()
    }
}

@Composable
private fun ChatIntro(peer: Profile) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Avatar(peer, 64.dp)
        Spacer(Modifier.size(10.dp))
        Text(peer.name, style = HopTheme.type.title, color = c.text)
        Text("@${peer.handle}" + (Format.hops(peer.hop)?.let { " · $it" } ?: ""), style = HopTheme.meta(HopTheme.type.callout), color = c.secondary)
        Spacer(Modifier.size(12.dp))
        Text(
            if (peer.reachable) "Sealed with ${peer.name.substringBefore(' ')}'s key. Phones in between carry it but can't open it."
            else "${peer.name} is more than two hops away, so a message can't reach them.",
            style = HopTheme.type.caption,
            color = c.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 280.dp),
        )
    }
}

@Composable
internal fun TimeDivider(ts: Long) {
    Text(
        Format.chat(ts, LocalNow.current),
        style = HopTheme.type.caption,
        color = HopTheme.colors.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    )
}

@Composable
internal fun Composer(
    draft: String,
    enabled: Boolean,
    canSend: Boolean,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
    /** People who can be tagged with `@`. Empty (the default) turns suggestions off. */
    members: List<Profile> = emptyList(),
) {
    val c = HopTheme.colors
    // The field keeps its own selection and IME composition; reset only when the draft
    // changes from outside (sent, or a tag was picked).
    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
    val cursor = field.selection.end
    val suggestions = remember(members, draft, cursor) {
        if (members.isEmpty()) emptyList() else MentionSuggest.active(draft, cursor)?.let { MentionSuggest.rank(members, it.query) } ?: emptyList()
    }
    Column(Modifier.background(c.background).windowInsetsPadding(WindowInsets.navigationBars)) {
        Hairline()
        if (suggestions.isNotEmpty()) {
            MentionSuggestions(suggestions) { person ->
                val (text, at) = MentionSuggest.insert(draft, MentionSuggest.active(draft, cursor)!!, cursor, person.handle)
                field = TextFieldValue(text, TextRange(at))
                onDraft(text)
            }
            Hairline()
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .background(c.raised, RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (draft.isEmpty()) {
                    Text(if (enabled) "Message" else "Out of reach", style = HopTheme.type.body, color = c.tertiary)
                }
                BasicTextField(
                    value = field,
                    onValueChange = { field = it; onDraft(it.text) },
                    enabled = enabled,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().testTag("chat-field"),
                )
            }
            Spacer(Modifier.width(8.dp))
            val bg by animateColorAsState(if (canSend) c.accent else c.raised, label = "send")
            Box(
                Modifier
                    .size(40.dp)
                    .background(bg, CircleShape)
                    .clickable(remember { MutableInteractionSource() }, ripple(bounded = false, radius = 20.dp), enabled = canSend, onClick = onSend)
                    .semantics { contentDescription = "Send" }
                    .testTag("chat-send"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(HopIcons.Send, null, Modifier.size(20.dp), tint = if (canSend) c.onAccent else c.tertiary)
            }
        }
    }
}
