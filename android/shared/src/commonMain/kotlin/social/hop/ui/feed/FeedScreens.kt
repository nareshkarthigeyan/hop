package social.hop.ui.feed

import social.hop.platform.DeviceWords
import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotEmptyState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.feed.Draft
import social.hop.data.feed.FeedLocalState
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.PostListViewModel
import social.hop.ui.common.PostList
import social.hop.ui.common.PostPager
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberPostActions
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.EmptyState
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import social.hop.util.rememberHaptics

// ---- Bookmarks ---------------------------------------------------------------------

class BookmarksViewModel(container: AppContainer) : PostListViewModel(container) {
    /** One page holds every bookmark: they are few, and read from this phone. */
    val pager = PostPager(viewModelScope, pageSize = 1_000) { _, before ->
        if (before != null) {
            emptyList()
        } else {
            container.feedLocal.state.value.bookmarks.mapNotNull { id -> runCatching { backend.thread(id).post }.getOrNull() }
        }
    }

    override fun pagers() = listOf(pager)

    init {
        pager.start()
        viewModelScope.launch {
            container.feedLocal.state.map { it.bookmarks }.distinctUntilChanged().drop(1).collect { pager.reloadSilently() }
        }
        viewModelScope.launch {
            backend.events.filter { it is HopEvent.TimelineChanged }.collect { pager.reloadSilently() }
        }
    }
}

@Composable
fun BookmarksScreen() {
    val vm = hopViewModel { BookmarksViewModel(it) }
    val state by vm.pager.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background)) {
        HopTopBar("Bookmarks", onBack = nav::back)
        PostList(
            state = state,
            actions = rememberPostActions(vm),
            onRefresh = vm.pager::refresh,
            onLoadMore = {},
            onRetry = vm.pager::retry,
            testTag = "bookmarks-list",
            empty = {
                MascotEmptyState(
                    MascotPose.LookingAround,
                    title = "No bookmarks yet",
                    body = "Tap the bookmark on a post to keep it here. Bookmarks stay on ${DeviceWords.thisDevice}; nobody is told.",
                )
            },
        )
    }
}

// ---- Local lists (drafts, muted words, blocked accounts) -----------------------------

class FeedListsViewModel(private val container: AppContainer) : ViewModel() {
    val local: StateFlow<FeedLocalState> = container.feedLocal.state
    private val _blocked = MutableStateFlow<List<Pair<FeedId, Profile?>>>(emptyList())
    /** Blocked accounts with their profiles when this phone still has them. */
    val blocked = _blocked.asStateFlow()

    init {
        viewModelScope.launch {
            local.map { it.blocked }.distinctUntilChanged().collect { feeds ->
                _blocked.value = feeds.sorted().map { f -> f to runCatching { container.backend.profile(f) }.getOrNull() }
                    .sortedBy { (f, p) -> p?.name?.lowercase() ?: f }
            }
        }
    }

    fun deleteDraft(d: Draft) {
        container.feedLocal.deleteDraft(d.id)
        if (d.doodle) container.doodleDrafts.delete(d.id)
        container.toast("Draft deleted")
    }

    fun addMuted(word: String): Boolean {
        val ok = container.feedLocal.addMutedWord(word)
        if (!ok && word.isNotBlank()) container.toast("That's already muted")
        return ok
    }

    fun removeMuted(word: String) = container.feedLocal.removeMutedWord(word)

    fun unblock(feed: FeedId, name: String) {
        container.feedLocal.unblock(feed)
        container.toast("Unblocked $name")
    }
}

@Composable
fun DraftsScreen() {
    val vm = hopViewModel { FeedListsViewModel(it) }
    val local by vm.local.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val now = LocalNow.current
    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("Drafts", onBack = nav::back)
        if (local.drafts.isEmpty()) {
            MascotEmptyState(MascotPose.Sleeping, "No drafts", "When you leave a post unsent, it waits here. Drafts stay on ${DeviceWords.thisDevice}.")
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding().testTag("drafts-list")) {
            items(local.drafts, key = { it.id }) { d ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, ripple()) { nav.go(Routes.compose(draft = d.id)) }
                        .padding(start = Space.page, end = 4.dp, top = 12.dp, bottom = 12.dp)
                        .testTag("draft-${d.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            d.text.ifBlank { "No text yet" },
                            style = HopTheme.type.body,
                            color = if (d.text.isBlank()) c.tertiary else c.text,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            listOfNotNull(
                                d.poll?.let { "Poll · ${it.options.size} options" },
                                "Doodle".takeIf { d.doodle },
                                "Reply".takeIf { d.replyTo != null },
                                "Quote".takeIf { d.quote != null },
                                Format.relative(d.updatedAt, now),
                            ).joinToString(" · "),
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    HopIconButton(HopIcons.Trash, "Delete draft", { vm.deleteDraft(d) }, tint = c.secondary, size = 20.dp)
                }
                Hairline()
            }
        }
    }
}

@Composable
fun MutedWordsScreen() {
    val vm = hopViewModel { FeedListsViewModel(it) }
    val local by vm.local.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    var text by remember { mutableStateOf("") }
    val add = {
        if (vm.addMuted(text)) {
            haptics.tick()
            text = ""
        }
    }
    Column(Modifier.fillMaxSize().background(c.background).imePadding()) {
        HopTopBar("Muted words", onBack = nav::back)
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding().testTag("muted-list")) {
            item("intro") {
                Text(
                    "Posts with these words or phrases are hidden from your feeds, threads and notifications. Case doesn't matter and only whole words match. Your own posts are never hidden. The list stays on ${DeviceWords.thisDevice}.",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.padding(Space.page),
                )
            }
            item("add") {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 11.dp)) {
                        if (text.isEmpty()) Text("Word or phrase", style = HopTheme.type.callout, color = c.tertiary)
                        BasicTextField(
                            text,
                            { text = it.replace("\n", " ") },
                            singleLine = true,
                            textStyle = HopTheme.type.callout.copy(color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { add() }),
                            modifier = Modifier.fillMaxWidth().testTag("muted-field"),
                        )
                    }
                    Spacer(Modifier.width(Space.s))
                    PillButton("Mute", { add() }, small = true, enabled = text.isNotBlank(), modifier = Modifier.testTag("muted-add"))
                }
                Spacer(Modifier.size(Space.s))
            }
            if (local.mutedWords.isEmpty()) {
                item("none") { Text("Nothing muted.", style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.padding(Space.page)) }
            }
            items(local.mutedWords, key = { it }) { w ->
                Row(Modifier.fillMaxWidth().padding(start = Space.page, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(w, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HopIconButton(HopIcons.Close, "Unmute $w", { vm.removeMuted(w) }, tint = c.secondary, size = 18.dp)
                }
                Hairline(Modifier.padding(start = Space.page))
            }
        }
    }
}

@Composable
fun BlockedScreen() {
    val vm = hopViewModel { FeedListsViewModel(it) }
    val blocked by vm.blocked.collectAsStateWithLifecycle()
    val local by vm.local.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("Blocked accounts", onBack = nav::back)
        if (local.blocked.isEmpty()) {
            EmptyState("Nobody blocked", "Block someone from the menu on their profile. They aren't told.")
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize().navigationBarsPadding().testTag("blocked-list")) {
            item("intro") {
                Text(
                    "You don't see their posts, replies or notifications, and their messages and calls don't reach you. Blocking is kept on ${DeviceWords.thisDevice} and nobody is told.",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.padding(Space.page),
                )
            }
            items(blocked, key = { it.first }) { (feed, p) ->
                val name = p?.name ?: feed.take(14) + "…"
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp).testTag("blocked-$feed"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (p != null) Avatar(p, 40.dp) else Box(Modifier.size(40.dp).background(c.raised, RoundedCornerShape(20.dp)))
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        p?.let { Text("@${it.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    PillButton("Unblock", { vm.unblock(feed, name) }, style = ButtonStyle.Outline, small = true)
                }
            }
        }
    }
}
