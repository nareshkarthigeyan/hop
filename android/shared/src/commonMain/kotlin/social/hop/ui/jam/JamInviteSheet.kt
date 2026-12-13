package social.hop.ui.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.JamInviteLinks
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.platform.LocalPlatformContext
import social.hop.jam.JamInviteModel
import social.hop.jam.JamInviteRow
import social.hop.jam.JamInviteStatus
import social.hop.jam.JamManager
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.common.shareText
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.messages.ChatTarget
import social.hop.ui.messages.GroupFace
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/*
 * #130: inviting people to a Jam (friends, private chats and groups get its card, or anyone gets
 * its link), and who can join it: public, or private.
 */

/** The top of the People panel: Invite, and who can join (the switch for people with control). */
@Composable
internal fun JamPeopleTop(m: JamManager, j: Jam) {
    var inviting by rememberSaveable { mutableStateOf(false) }
    Spacer(Modifier.height(8.dp))
    PillButton("Invite", { inviting = true }, Modifier.fillMaxWidth().testTag("jam-people-invite"), style = ButtonStyle.Outline, leading = HopIcons.PersonAdd)
    Spacer(Modifier.height(14.dp))
    JamVisibility(j) { m.command(JamCommand.SetPrivate(it)) }
    Spacer(Modifier.height(14.dp))
    if (inviting) JamInviteSheet(m, j) { inviting = false }
}

/** Public or private: a switch for people with control, the rule for everyone. */
@Composable
internal fun JamVisibility(j: Jam, onPrivate: (Boolean) -> Unit) {
    val c = HopTheme.colors
    if (j.canControl) {
        Text("Who can join", style = HopTheme.type.label, color = c.text)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().background(c.raised, CircleShape).padding(3.dp)) {
            for (private in listOf(false, true)) {
                val on = private == j.isPrivate
                Row(
                    Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (on) c.background else Color.Transparent)
                        .clickable { if (!on) onPrivate(private) }
                        .padding(vertical = 8.dp)
                        .semantics { selected = on }
                        .testTag(if (private) "jam-visibility-private" else "jam-visibility-public"),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (private) {
                        Icon(HopIcons.Lock, null, Modifier.size(14.dp), tint = if (on) c.text else c.secondary)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(if (private) "Private" else "Public", style = HopTheme.type.label, color = if (on) c.text else c.secondary)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    Row(Modifier.testTag("jam-visibility-line"), verticalAlignment = Alignment.CenterVertically) {
        if (j.isPrivate) {
            Icon(HopIcons.Lock, "Private", Modifier.size(14.dp), tint = c.secondary)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            if (j.isPrivate) "Hidden. Only people here and people you invite can join." else "Friends see it. Anyone with an invite or the link can join.",
            style = HopTheme.type.caption,
            color = c.secondary,
        )
    }
}

/** The lock by a private Jam's name. */
@Composable
internal fun JamPrivateLock(modifier: Modifier = Modifier) {
    Icon(HopIcons.Lock, "Private", modifier.size(14.dp).testTag("jam-private-lock"), tint = HopTheme.colors.secondary)
}

/** On a chat's Jam card, instead of Join: it went private, so it can't be joined from here. */
@Composable
internal fun JamCardPrivate() {
    Row(Modifier.testTag("jam-card-private"), verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.Lock, null, Modifier.size(14.dp), tint = HopTheme.colors.secondary)
        Spacer(Modifier.width(4.dp))
        Text("Private", style = HopTheme.type.label, color = HopTheme.colors.secondary)
    }
}

/** What the Invite sheet shows. [link]: the Jam's link code, null while it loads or when there's none. */
internal data class JamInviteUi(
    val jam: Jam,
    val model: JamInviteModel,
    val invited: Set<String>,
    val sending: Boolean = false,
    val link: String? = null,
    val linkError: String? = null,
    /** A short line under Invite ("2 invites sent"). */
    val sentNote: String? = null,
    /** A short line under the link ("Link copied"). */
    val linkNote: String? = null,
    /** On a linked device: Jam links can't be made here yet (they're signed by the account). */
    val linked: Boolean = false,
)

internal class JamInviteActions(
    val search: (String) -> Unit = {},
    val toggle: (JamInviteRow) -> Unit = {},
    val send: () -> Unit = {},
    val share: () -> Unit = {},
    val copy: () -> Unit = {},
    val newLink: () -> Unit = {},
    val makePublic: () -> Unit = {},
)

@Composable
internal fun JamInviteSheet(m: JamManager, j: Jam, onDismiss: () -> Unit) {
    val context = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    val sent by m.invites.sent.collectAsStateWithLifecycle()
    val sending by m.invites.sending.collectAsStateWithLifecycle()
    var model by remember { mutableStateOf(JamInviteModel()) }
    var link by remember { mutableStateOf<String?>(null) }
    var linkError by remember { mutableStateOf<String?>(null) }
    var sentNote by remember { mutableStateOf<String?>(null) }
    var linkNote by remember { mutableStateOf<String?>(null) }
    val backend = social.hop.ui.common.LocalAppContainer.current.backend
    var linked by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { model = model.copy(targets = m.invites.targets()) }
    LaunchedEffect(Unit) { linked = runCatching { backend.isLinkedDevice() }.getOrDefault(false) }
    LaunchedEffect(j.room, j.canShare, linked) {
        link = null
        linkError = null
        if (j.canShare && linked == false) runCatching { m.invites.linkCode(false) }.onSuccess { link = it }.onFailure { linkError = it.friendly() }
    }
    LaunchedEffect(sentNote) {
        if (sentNote == null) return@LaunchedEffect
        delay(NOTE_MS)
        sentNote = null
    }
    LaunchedEffect(linkNote) {
        if (linkNote == null) return@LaunchedEffect
        delay(NOTE_MS)
        linkNote = null
    }
    // The snackbar sits under the sheet's scrim, so the sheet shows the line too.
    fun say(line: String) {
        linkNote = line
        m.messages.tryEmit(line)
    }
    val invited = sent.of(j)
    HopSheet(onDismiss, tag = "jam-invite-sheet") {
        JamInviteContent(
            JamInviteUi(j, model, invited, sending, link, linkError, sentNote, linkNote, linked = linked == true),
            JamInviteActions(
                search = { model = model.copy(query = it.take(100)) },
                toggle = { model = model.toggle(it) },
                // Picks stay: sent ones turn Invited, and any that failed can be sent again.
                send = { m.invites.send(model.toSend(j, invited)) { sentNote = it } },
                share = { link?.let { shareText(context, JamInviteLinks.shareMessage(j.title, it)) } },
                copy = {
                    link?.let {
                        copyText(context, JamInviteLinks.link(it), "Jam link")
                        say("Link copied")
                    }
                },
                newLink = {
                    scope.launch {
                        runCatching { m.invites.linkCode(true) }
                            .onSuccess {
                                link = it
                                say("New link made. The old one doesn't work anymore.")
                            }
                            .onFailure { say(it.friendly()) }
                    }
                },
                makePublic = { m.command(JamCommand.SetPrivate(false)) },
            ),
        )
    }
}

private const val NOTE_MS = 4_000L

/** The Invite sheet's body (its own function so screenshots can draw it without a sheet window). */
@Composable
internal fun ColumnScope.JamInviteContent(ui: JamInviteUi, on: JamInviteActions) {
    val c = HopTheme.colors
    val j = ui.jam
    val rows = ui.model.rows(j, ui.invited)
    val toSend = ui.model.toSend(j, ui.invited).size
    Text("Invite to “${j.title}”", style = HopTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Spacer(Modifier.height(14.dp))
    SearchField(ui.model.query, on.search)
    Spacer(Modifier.height(6.dp))
    // 40% of the window; at least room for four rows should the size not be known yet.
    val listMax = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.4f).toDp() }.coerceAtLeast(240.dp)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = listMax).testTag("jam-invite-list")) {
        val people = rows.filter { it.target is ChatTarget.Person }
        val groups = rows.filter { it.target is ChatTarget.InGroup }
        when {
            ui.model.targets == null -> item { Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { ThinSpinner(20.dp, c.secondary) } }
            ui.model.targets.isEmpty() -> item { ListNote("No friends or groups yet. Share the link instead.") }
            rows.isEmpty() -> item { ListNote("Nobody matches “${ui.model.query.trim()}”.") }
        }
        if (people.isNotEmpty()) item { Section("People") }
        items(people, key = { it.chat }) { row -> InviteRow(row, enabled = !ui.sending) { on.toggle(row) } }
        if (groups.isNotEmpty()) item { Section("Groups") }
        items(groups, key = { it.chat }) { row -> InviteRow(row, enabled = !ui.sending) { on.toggle(row) } }
    }
    Spacer(Modifier.height(12.dp))
    PillButton(
        when {
            ui.sending -> "Inviting…"
            toSend > 0 -> "Invite $toSend"
            else -> "Invite"
        },
        on.send,
        Modifier.fillMaxWidth().testTag("jam-invite-send"),
        style = ButtonStyle.Accent,
        enabled = toSend > 0 && !ui.sending,
    )
    ui.sentNote?.let {
        Spacer(Modifier.height(8.dp))
        Text(it, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.fillMaxWidth().testTag("jam-invite-sent-note"), textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(20.dp))
    Hairline()
    Spacer(Modifier.height(16.dp))
    ShareLink(ui, on)
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Search, null, Modifier.size(18.dp), tint = c.tertiary)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search friends and groups", style = HopTheme.type.body, color = c.tertiary, maxLines = 1)
            BasicTextField(
                query,
                onQuery,
                Modifier.fillMaxWidth().testTag("jam-invite-search"),
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                singleLine = true,
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = HopTheme.type.label, color = HopTheme.colors.secondary, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp))
}

@Composable
private fun ListNote(text: String) {
    Text(text, style = HopTheme.type.callout, color = HopTheme.colors.secondary, modifier = Modifier.padding(vertical = 16.dp))
}

/** A person or group: face, name, handle or size, and in the Jam, invited, or a tick box. */
@Composable
private fun InviteRow(row: JamInviteRow, enabled: Boolean, onToggle: () -> Unit) {
    val c = HopTheme.colors
    val t = row.target
    val status = when (row.status) {
        JamInviteStatus.InJam -> "In the Jam"
        JamInviteStatus.Invited -> "Invited"
        JamInviteStatus.Open -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(row.picked, enabled = enabled && row.status == JamInviteStatus.Open, role = Role.Checkbox) { onToggle() }
            .then(if (status != null) Modifier.semantics { stateDescription = status } else Modifier)
            .padding(vertical = 8.dp)
            .testTag("jam-invite-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (t) {
            is ChatTarget.Person -> Avatar(t.profile, 40.dp)
            is ChatTarget.InGroup -> GroupFace(t.group, 40.dp)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when (t) {
                    is ChatTarget.Person -> t.profile.atHandle
                    is ChatTarget.InGroup -> "${t.group.members.size} people"
                },
                style = HopTheme.type.caption,
                color = c.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(Space.s))
        when (row.status) {
            JamInviteStatus.InJam -> Text("In the Jam", style = HopTheme.type.caption, color = c.secondary)
            JamInviteStatus.Invited -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.secondary)
                Spacer(Modifier.width(4.dp))
                Text("Invited", style = HopTheme.type.caption, color = c.secondary)
            }
            JamInviteStatus.Open -> Box(
                Modifier
                    .size(22.dp)
                    .then(if (row.picked) Modifier.background(c.text, CircleShape) else Modifier.border(1.5.dp, c.tertiary, CircleShape)),
                contentAlignment = Alignment.Center,
            ) {
                if (row.picked) Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.background)
            }
        }
    }
}

/** The Jam's link: Share, Copy and New link; or why there's none. */
@Composable
private fun ShareLink(ui: JamInviteUi, on: JamInviteActions) {
    val c = HopTheme.colors
    val j = ui.jam
    Text("Share a link", style = HopTheme.type.headline, color = c.text)
    Spacer(Modifier.height(8.dp))
    when {
        ui.linked && j.canShare -> Text(
            "Jam links can't be made on a linked device yet. Invite friends from the list above instead: they get the Jam in your chat.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.testTag("jam-invite-link-linked"),
        )
        j.canShare -> {
            Row(
                Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HopIcons.Link, null, Modifier.size(16.dp), tint = c.tertiary)
                Spacer(Modifier.width(8.dp))
                when {
                    ui.link != null -> Text(
                        JamInviteLinks.link(ui.link),
                        style = HopTheme.type.callout,
                        color = c.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("jam-invite-link-text"),
                    )
                    ui.linkError != null -> Text(ui.linkError, style = HopTheme.type.callout, color = c.danger, modifier = Modifier.weight(1f).testTag("jam-invite-link-error"))
                    else -> Text("Making a link…", style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("Anyone with the link can join, and becomes your friend on Hop if they aren't yet.", style = HopTheme.type.caption, color = c.secondary)
            Spacer(Modifier.height(12.dp))
            val ready = ui.link != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Share", on.share, Modifier.weight(1f).testTag("jam-invite-share"), style = ButtonStyle.Outline, enabled = ready, small = true, leading = HopIcons.Share)
                PillButton("Copy", on.copy, Modifier.weight(1f).testTag("jam-invite-copy"), style = ButtonStyle.Outline, enabled = ready, small = true, leading = HopIcons.Copy)
                PillButton("New link", on.newLink, Modifier.weight(1f).testTag("jam-invite-newlink"), style = ButtonStyle.Quiet, enabled = ready, small = true)
            }
            ui.linkNote?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("jam-invite-note"))
            }
        }
        j.isPrivate -> {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("jam-invite-link-off")) {
                Icon(HopIcons.Lock, null, Modifier.size(14.dp), tint = c.secondary)
                Spacer(Modifier.width(6.dp))
                Text("Links are off while the Jam is private.", style = HopTheme.type.callout, color = c.secondary)
            }
            if (j.canControl) {
                Spacer(Modifier.height(12.dp))
                PillButton("Make it public", on.makePublic, Modifier.fillMaxWidth().testTag("jam-invite-make-public"), style = ButtonStyle.Outline, small = true)
            }
        }
        else -> Text(
            "Only people who can control the Jam can share a link.",
            style = HopTheme.type.callout,
            color = c.secondary,
            modifier = Modifier.testTag("jam-invite-link-off"),
        )
    }
}
