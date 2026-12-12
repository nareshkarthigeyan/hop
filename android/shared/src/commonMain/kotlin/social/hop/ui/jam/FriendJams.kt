package social.hop.ui.jam

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import social.hop.data.model.FeedId
import social.hop.data.model.FriendJam
import social.hop.data.model.JamLimits
import social.hop.jam.JamManager
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.AvatarStack
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.settings.settingsSwitchColors
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/*
 * #92: friends' personal Jams. "Maya is in a Jam · Song" with Join, on Home (top of Friends),
 * on their profile and in our chat. Only their friends see it (the core opens it sealed).
 */

/** The words of a friend's Jam, kept apart from the drawing (unit-tested). */
object FriendJamCopy {
    /** "Maya", "Maya and Sam", "Maya and 3 others" (the host first; me not counted); "Your Jam" for mine. */
    fun who(f: FriendJam): String {
        if (f.mine) return "Your Jam"
        val others = f.listeners.filter { it.feed != f.host.feed && !it.isMe }
        // With others, first names keep the line short enough to read whole.
        fun first(p: social.hop.data.model.Profile) = p.name.substringBefore(' ')
        return when (others.size) {
            0 -> f.host.name
            1 -> "${first(f.host)} and ${first(others[0])}"
            else -> "${first(f.host)} and ${others.size} others"
        }
    }

    /**
     * "is in a Jam", "are in a Jam", "… with you" once I'm in. Mine: "· you're in it", or, after I
     * left it, who's still in it ("· Maya is in it", "· 3 are in it").
     */
    fun verb(f: FriendJam): String {
        if (f.mine) {
            val others = f.listeners.filter { !it.isMe }
            return when {
                f.joined -> "· you're in it"
                others.size == 1 -> "· ${others[0].name.substringBefore(' ')} is in it"
                others.isNotEmpty() -> "· ${others.size} are in it"
                else -> "· going on"
            }
        }
        val many = f.listeners.count { it.feed != f.host.feed && !it.isMe } > 0
        val base = if (many) "are in a Jam" else "is in a Jam"
        return if (f.joined) "$base with you" else base
    }

    /** What's playing: "Song · Artist", or a word for between songs. */
    fun playing(f: FriendJam): String {
        val t = f.track ?: return "Picking what plays first"
        val line = if (t.artist.isBlank()) t.title else "${t.title} · ${t.artist}"
        return if (f.playing) line else "Paused · $line"
    }

    /**
     * The button: Open (I'm in), Rejoin (mine, which I left, even one friends can't join), Join,
     * or none when they haven't let friends join. The same as Discover's ([social.hop.ui.discover.LiveNowCopy.action]).
     */
    fun action(f: FriendJam): String? = when {
        f.joined -> "Open"
        f.mine -> "Rejoin"
        f.canJoin -> "Join"
        else -> null
    }
}

/** Re-reads friends' Jams while shown: one that goes quiet drops off without an event. */
@Composable
private fun KeepFresh(m: JamManager) {
    if (!m.friendsLive) return
    LaunchedEffect(m) {
        while (true) {
            m.refreshFriends()
            delay(60_000)
        }
    }
}

/** One friend's Jam: who, what's playing, and Join or Open. */
@Composable
fun FriendJamRow(f: FriendJam, busy: Boolean, onJoin: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val action = FriendJamCopy.action(f)
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = action != null && !busy, role = Role.Button) { if (f.joined) onOpen() else onJoin() }
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("friend-jam-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            AvatarStack(f.listeners, 34.dp, max = 3)
            JamLogo(18.dp, Modifier.padding(end = 0.dp), bobbing = f.playing, bpm = rememberJamBpm())
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                headline(f),
                style = HopTheme.type.callout,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                FriendJamCopy.playing(f),
                style = HopTheme.type.caption,
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("friend-jam-playing"),
            )
        }
        Spacer(Modifier.width(10.dp))
        when {
            busy -> ThinSpinner(18.dp, c.accent)
            action == "Open" -> PillButton("Open", onOpen, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("friend-jam-open"))
            action == "Join" -> PillButton("Join", onJoin, small = true, style = ButtonStyle.Accent, modifier = Modifier.testTag("friend-jam-join"))
            action == "Rejoin" -> PillButton("Rejoin", onJoin, small = true, style = ButtonStyle.Accent, modifier = Modifier.testTag("friend-jam-rejoin"))
            else -> Unit
        }
    }
}

@Composable
private fun headline(f: FriendJam): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(FriendJamCopy.who(f)) }
    append(" ")
    append(FriendJamCopy.verb(f))
}

/** Home, top of Friends: the Jams my friends are in now, and mine (none: nothing at all). */
@Composable
fun FriendJamsHome(modifier: Modifier = Modifier) {
    val m = LocalAppContainer.current.jam
    val list by m.friends.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    KeepFresh(m)
    AnimatedVisibility(list.isNotEmpty(), modifier, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column(Modifier.fillMaxWidth().testTag("friend-jams")) {
            list.take(MAX_HOME).forEach { f ->
                FriendJamRow(
                    f,
                    busy = busy == JamManager.friendKey(f.host.feed),
                    onJoin = { m.joinFriend(f.host.feed) },
                    onOpen = { m.expanded.value = true },
                )
            }
            Hairline()
        }
    }
}

/**
 * [feeds]' Jam, if one of them is in a friend's Jam I can see: on their profile and in our
 * chat. Nothing otherwise.
 */
@Composable
fun FriendJamBar(feeds: Collection<FeedId>, modifier: Modifier = Modifier, divider: Boolean = true) {
    val m = LocalAppContainer.current.jam
    val list by m.friends.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    // The host counts even before their own join reaches this phone (listeners come from the relay).
    val f = remember(list, feeds) { list.firstOrNull { j -> j.host.feed in feeds || j.listeners.any { it.feed in feeds } } }
    var shown by remember { mutableStateOf(f) }
    if (f != null) shown = f
    AnimatedVisibility(f != null, modifier, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val j = shown ?: return@AnimatedVisibility
        Column(Modifier.fillMaxWidth().testTag("friend-jam-bar")) {
            FriendJamRow(
                j,
                busy = busy == JamManager.friendKey(j.host.feed),
                onJoin = { m.joinFriend(j.host.feed) },
                onOpen = { m.expanded.value = true },
            )
            if (divider) Hairline()
        }
    }
}

/**
 * Starts a personal Jam: a name, "Friends can join", and a word on who sees it ("Show my Jams to
 * friends" in Settings).
 */
@Composable
fun JamPersonalSheet(onDismiss: () -> Unit) {
    HopSheet(onDismiss, tag = "jam-personal") { JamPersonalSheetContent(onDismiss) }
}

/** [JamPersonalSheet]'s content (screenshots draw it without the sheet). */
@Composable
fun JamPersonalSheetContent(onDismiss: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val m = container.jam
    val jam by m.jam.collectAsStateWithLifecycle()
    val busy by m.busy.collectAsStateWithLifecycle()
    val settings by container.prefs.settings.collectAsStateWithLifecycle(social.hop.data.AppSettings())
    val haptics = rememberHaptics()
    var title by rememberSaveable { mutableStateOf("") }
    var canJoin by rememberSaveable { mutableStateOf(true) }
    // #125: start with one of my playlists.
    val library by container.music.state.collectAsStateWithLifecycle()
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val playlist = picked?.let { library.playlist(it) }
    val go = {
        haptics.tick()
        m.startPersonal(title.ifBlank { playlist?.name?.take(JamLimits.TITLE_MAX_CHARS) ?: "Jam" }, canJoin, playlist?.songs?.inputs().orEmpty())
        onDismiss()
    }
    run {
        Row(verticalAlignment = Alignment.CenterVertically) {
            JamLogo(44.dp, bobbing = true)
            Spacer(Modifier.width(12.dp))
            Column {
                Text("Start a Jam", style = HopTheme.type.title, color = c.text)
                Text("Listen and watch, and let friends drop in", style = HopTheme.type.caption, color = c.secondary)
            }
        }
        Spacer(Modifier.height(18.dp))
        val current = jam
        if (current != null) {
            Text("You're in “${current.title}”.", style = HopTheme.type.body, color = c.text)
            Spacer(Modifier.height(14.dp))
            PillButton("Open my Jam", { m.expanded.value = true; onDismiss() }, Modifier.fillMaxWidth(), style = ButtonStyle.Accent)
            return@Column
        }
        Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (title.isEmpty()) Text("Name it (optional)", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                title,
                { if (it.length <= JamLimits.TITLE_MAX_CHARS) title = it.replace('\n', ' ') },
                Modifier.fillMaxWidth().testTag("jam-personal-title"),
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Switch, enabled = settings.jamShowFriends) { canJoin = !canJoin }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Friends can join", style = HopTheme.type.callout, color = if (settings.jamShowFriends) c.text else c.tertiary)
                Text(
                    if (canJoin) "Any friend can hop in from Home, your profile or your chat" else "Friends see what you're playing, and that's it",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = canJoin && settings.jamShowFriends,
                onCheckedChange = { canJoin = it },
                enabled = settings.jamShowFriends,
                colors = settingsSwitchColors(),
                modifier = Modifier.testTag("jam-personal-can-join"),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (settings.jamShowFriends) {
                "Only your friends see it, end-to-end encrypted. It goes away when the Jam ends."
            } else {
                "\"Show my Jams to friends\" is off in Settings: nobody sees this one. Invite people from a chat."
            },
            style = HopTheme.type.caption,
            color = c.secondary,
        )
        StartWithPlaylist(library.playlists, picked, { picked = it }, Modifier.padding(top = 14.dp))
        Spacer(Modifier.height(16.dp))
        PillButton(
            if (busy == JamManager.PERSONAL) "Starting…" else if (playlist != null) "Start with ${songCountShort(playlist.songs.size)}" else "Start",
            go,
            Modifier.fillMaxWidth().testTag("jam-personal-go"),
            style = ButtonStyle.Accent,
            enabled = busy == null,
            leading = HopIcons.Jam,
        )
    }
}

private const val MAX_HOME = 3
