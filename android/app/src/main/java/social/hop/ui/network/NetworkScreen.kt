package social.hop.ui.network

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent
import social.hop.data.model.NetworkHealth
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.components.ReachDiagram
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

data class NetworkState(
    val health: NetworkHealth? = null,
    val me: Profile? = null,
    val error: String? = null,
)

class NetworkViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(NetworkState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.update { it.copy(me = runCatching { container.backend.me() }.getOrNull()) }
        }
        // The screen is a live view: poll while it is open, and refresh on status changes.
        viewModelScope.launch {
            while (true) {
                refresh()
                delay(POLL_MS)
            }
        }
        viewModelScope.launch {
            container.backend.events
                .filter { it is HopEvent.StatusChanged || it is HopEvent.TimelineChanged }
                .collect { refresh() }
        }
    }

    private suspend fun refresh() {
        runCatching { container.backend.networkHealth() }
            .onSuccess { h -> _state.update { it.copy(health = h, error = null) } }
            .onFailure { e -> _state.update { it.copy(error = e.friendly()) } }
    }

    private companion object {
        const val POLL_MS = 3_000L
    }
}

@Composable
fun NetworkScreen() {
    val vm = hopViewModel { NetworkViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    // Recomposes with every refresh (a few seconds), so "synced 40 s ago" stays current.
    val now = social.hop.ui.common.LocalAppContainer.current.clock()
    val c = HopTheme.colors

    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("How reachable am I", onBack = nav::back)
        val h = state.health
        if (h == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val error = state.error
                if (error != null) Text(error, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(Space.page))
                else HopLoader()
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            val summary = ReachText.summary(h)
            val up = h.online || h.peers > 0
            Row(Modifier.padding(Space.page).testTag("network-summary"), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 9.dp).size(10.dp).background(if (up) c.accent else c.tertiary, CircleShape))
                Spacer(Modifier.width(Space.m))
                Column {
                    Text(summary.title, style = HopTheme.type.title, color = c.text)
                    Text(summary.body, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = Space.xs))
                }
            }

            Section("Pubs")
            Explain("A pub is an always-on Hop peer that keeps a copy of your posts, so friends get them even while your phone sleeps. Anyone can run one, and you can use several.")
            if (h.pubs.isEmpty()) {
                Text("You're not using any pubs.", style = HopTheme.type.callout, color = c.text, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s))
                PillButton(
                    "Add a pub in Settings",
                    { nav.back() },
                    style = ButtonStyle.Outline,
                    small = true,
                    modifier = Modifier.padding(horizontal = Space.page),
                )
            }
            val latestSeq = h.latestPostSeq
            h.pubs.forEach { p ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp).testTag("network-pub"), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 7.dp).size(7.dp).background(if (p.connected) c.accent else c.tertiary, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(ReachText.pubName(p), style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (p.auto) Text("  Automatic", style = HopTheme.type.caption, color = c.tertiary)
                        }
                        Text(ReachText.pubSync(p, now), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary, modifier = Modifier.padding(top = 2.dp))
                        if (latestSeq != null && p.mySeq >= latestSeq) {
                            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.text)
                                Spacer(Modifier.width(4.dp))
                                Text("Has your latest post", style = HopTheme.type.caption, color = c.text)
                            }
                        }
                    }
                }
            }

            Section("Right now")
            Stat("Connected peers", h.peers.toString(), dot = if (h.peers > 0) c.accent else c.tertiary, tag = "network-peers")
            Explain(
                if (h.peers == 0) "${ReachText.peers(0)}. Your phone connects directly to friends' phones and pubs whenever both sides are online."
                else "Phones and pubs your phone is talking to directly, with no server in between. Each one can pass posts along.",
            )

            Section("Your network")
            val reach = ReachText.reach(h.following, h.friendsOfFriends)
            state.me?.let { me ->
                ReachDiagram(
                    me.avatarSeed,
                    h.following,
                    h.friendsOfFriends,
                    modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s),
                    diagramSize = 104.dp,
                    caption = "Two hops: who you follow, and who they follow.",
                )
            }
            Text(reach.title, style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs).testTag("network-reach"))
            Explain(reach.body)
            if (h.following == 0) {
                PillButton("Invite a friend", { nav.go(Routes.INVITE) }, style = ButtonStyle.Accent, small = true, leading = HopIcons.PersonAdd, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s))
            }

            Section("Your latest post")
            val latest = ReachText.latestPost(h, now)
            Text(latest.title, style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(horizontal = Space.page).testTag("network-latest"))
            Explain(latest.body)

            Section("Why this works")
            Explain(
                "Every post is signed with its author's key on their own phone. Any phone or pub can carry it, and nobody along the way can change it or pretend to be you. " +
                    "The more friends and pubs that hold a copy, the harder it is for a post to get lost, and no single company can switch it off.",
            )
            TechnicalDetails(h) // settings
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(Space.l))
    Hairline()
    Text(
        title.uppercase(),
        style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold, letterSpacing = TextUnit(0.06f, TextUnitType.Em)),
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s),
    )
}

@Composable
private fun Explain(text: String) {
    Text(
        text,
        style = HopTheme.type.callout,
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs),
    )
}

@Composable
private fun Stat(label: String, value: String, dot: Color, tag: String) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xs).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
        Box(Modifier.size(7.dp).background(dot, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(value, style = HopTheme.type.numeric.copy(fontWeight = FontWeight.SemiBold), color = c.text)
    }
}

// settings: raw ids and sequence numbers stay folded away under "Technical details".
@Composable
private fun TechnicalDetails(h: NetworkHealth) {
    val c = HopTheme.colors
    var open by rememberSaveable { mutableStateOf(false) }
    Spacer(Modifier.height(Space.l))
    Hairline()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { open = !open }
            .padding(horizontal = Space.page, vertical = Space.m)
            .testTag("network-technical"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Technical details", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
        Icon(HopIcons.Chevron, if (open) "Hide" else "Show", Modifier.size(18.dp).rotate(if (open) 90f else 0f), tint = c.tertiary)
    }
    if (!open) return
    val mono = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace)
    Text("Your latest post: seq ${h.latestPostSeq ?: "none"}", style = mono, color = c.secondary, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs))
    h.pubs.forEach { p ->
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xs)) {
            Text(ReachText.pubName(p), style = HopTheme.type.callout, color = c.text)
            Text(p.feed, style = mono, color = c.secondary)
            Text("holds your feed up to seq ${p.mySeq}", style = mono, color = c.secondary)
        }
    }
}
