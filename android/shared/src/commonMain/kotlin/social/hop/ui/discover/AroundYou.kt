package social.hop.ui.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.FeedFilter
import social.hop.data.GroupJoinState
import social.hop.data.PublicGroup
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.links.LinkText
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.groups.GroupMonogram
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** profile (#97): a post friends liked or reposted this week. */
data class PopularPost(val post: Post, val likedBy: List<Profile>, val repostedBy: List<Profile>)

/** profile (#97): a link a friend shared, with the post it came in. */
data class SharedLink(val url: String, val post: Post)

/**
 * profile (#97): Discover as "around you". Everything comes from friends and friends of friends, and every item says
 * why it's there. The rules and the words live here, apart from the screen, so they can be tested.
 */
object AroundYou {
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

    /** "Liked by Maya", "Liked by Maya and Theo", "Liked by 4 friends", "Reposted by Theo", "Liked and reposted by 3 friends". */
    fun popularLabel(likedBy: List<Profile>, repostedBy: List<Profile>): String {
        val friends = (likedBy + repostedBy).distinctBy { it.feed }
        val verb = when {
            repostedBy.isEmpty() -> "Liked"
            likedBy.isEmpty() -> "Reposted"
            else -> "Liked and reposted"
        }
        val first = { p: Profile -> p.name.substringBefore(' ') }
        return when (friends.size) {
            0 -> verb
            1 -> "$verb by ${first(friends[0])}"
            2 -> "$verb by ${first(friends[0])} and ${first(friends[1])}"
            else -> "$verb by ${friends.size} friends"
        }
    }

    /**
     * Recent media from friends and friends of friends: what shows in Home's Media filter (so never a photo shared
     * quietly, and private profiles' photos only when they're open to me), not mine, not reposts, newest first.
     */
    fun networkPhotos(posts: List<Post>, max: Int = 9): List<Post> =
        posts.asSequence()
            .filter { it.repostedBy == null && !it.deleted && it.images.isNotEmpty() && it.author.hop != 0 && FeedFilter.Photos.keep(it) }
            .distinctBy { it.id }
            .sortedByDescending { it.ts }
            .take(max)
            .toList()

    /** Links friends shared this week, one per address, newest first. */
    fun sharedLinks(posts: List<Post>, now: Long, max: Int = 4): List<SharedLink> =
        posts.asSequence()
            .filter { it.repostedBy == null && !it.deleted && it.author.hop == 1 && now - it.ts <= WEEK_MS }
            .sortedByDescending { it.ts }
            .mapNotNull { p -> LinkText.firstUrl(p.text)?.let { SharedLink(it, p) } }
            .distinctBy { it.url.trimEnd('/').lowercase() }
            .take(max)
            .toList()

    /** Under a public group's name: its size and who runs it. */
    fun groupLine(g: PublicGroup): String {
        val size = if (g.memberCount == 1) "1 member" else "${g.memberCount} members"
        val by = g.listedBy.name.substringBefore(' ')
        return when (g.listedBy.hop) {
            0 -> "$size · Yours"
            1 -> "$size · Run by $by"
            else -> "$size · Run by $by, a friend of a friend"
        }
    }

    /** A public group's button. */
    fun groupButton(g: PublicGroup): String = when (g.state) {
        GroupJoinState.Member -> "Open"
        GroupJoinState.Requested -> "Requested"
        GroupJoinState.None -> if (g.approval) "Ask" else "Join"
    }

    /** Under "Around you": "12 friends · 3 online now", "1 friend", "No friends yet". */
    fun headerLine(friends: Int, online: Int): String {
        val f = when (friends) {
            0 -> "No friends yet"
            1 -> "1 friend"
            else -> "$friends friends"
        }
        return if (online > 0) "$f · $online online now" else f
    }

    /** On a person card: how many of my friends they know. */
    fun mutualLine(n: Int): String = when (n) {
        0 -> "Friend of a friend"
        else -> "$n mutual"
    }

    /** Too little around to fill the page: show the mascot and what to do. */
    fun isSparse(friends: Int, sections: Int): Boolean = friends < 2 && sections < 2

    /** How many person cards "People you may know" shows at once. */
    const val PEOPLE_CARDS = 10

    /** How long an X on "People you may know" keeps it quiet, even once new people turn up. */
    const val PEOPLE_QUIET_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * The person cards to show: everyone suggested that I haven't put away. Putting a card away is
     * remembered, so the ones behind it move up rather than the same faces coming back.
     */
    fun peopleToShow(suggestions: List<Suggestion>, away: Set<String>, max: Int = PEOPLE_CARDS): List<Suggestion> =
        suggestions.filter { it.person.feed !in away }.take(max)

    /**
     * Does "People you may know" show at all? Only with a card left to show, and not while an X on
     * the whole section is still fresh: a week of quiet, after which it takes a face I have never
     * put away to bring it back. [toShow] comes from [peopleToShow], so clearing every card hides
     * the section, header and all.
     */
    fun showPeople(toShow: List<Suggestion>, hiddenAt: Long, now: Long): Boolean =
        toShow.isNotEmpty() && (hiddenAt <= 0L || now - hiddenAt >= PEOPLE_QUIET_MS)

    /** Under "Online now". */
    fun onlineLine(n: Int): String = if (n == 1) "1 friend is connected to you right now." else "$n friends are connected to you right now."

    /** A link's address without the scheme, `www.` and a trailing slash, for a one-line row. */
    fun shortUrl(url: String): String =
        url.substringAfter("://").removePrefix("www.").trimEnd('/')
}

@Composable
internal fun SectionTitle(title: String, subtitle: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.title, color = c.text)
            if (subtitle != null) Text(subtitle, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        trailing()
    }
}

/** Friends connected right now, as a row of faces. */
@Composable
internal fun OnlineRow(people: List<Profile>, onOpen: (Profile) -> Unit) {
    val c = HopTheme.colors
    LazyRow(
        Modifier.fillMaxWidth().testTag("online-now"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        items(people, key = { it.feed }) { p ->
            Column(Modifier.width(64.dp).clickable { onOpen(p) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    Avatar(p, 56.dp)
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .size(16.dp)
                            .background(c.background, CircleShape)
                            .padding(3.dp)
                            .background(c.accent, CircleShape),
                    )
                }
                Text(
                    p.name.substringBefore(' '),
                    style = HopTheme.type.caption,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = Space.xs),
                )
            }
        }
    }
}

/** Why a popular post is here, above it: faces and "Liked by Maya and Theo". */
@Composable
internal fun PopularLabel(p: PopularPost) {
    val c = HopTheme.colors
    val faces = (p.likedBy + p.repostedBy).distinctBy { it.feed }.take(3)
    Row(Modifier.fillMaxWidth().padding(start = Space.page, end = Space.page, top = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width((18 + 12 * (faces.size - 1).coerceAtLeast(0)).dp)) {
            faces.forEachIndexed { i, f -> Avatar(f, 18.dp, Modifier.offset(x = (12 * i).dp).background(c.background, CircleShape)) }
        }
        Spacer(Modifier.width(Space.s))
        Text(AroundYou.popularLabel(p.likedBy, p.repostedBy), style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("popular-why"))
    }
}

/** A public group with its line and button. */
@Composable
internal fun PublicGroupRow(g: PublicGroup, onOpen: () -> Unit, onJoin: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.page, vertical = Space.s).testTag("public-group"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupMonogram(g.name, 44.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(g.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(AroundYou.groupLine(g), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(Space.s))
        PillButton(
            AroundYou.groupButton(g),
            if (g.state == GroupJoinState.None) onJoin else onOpen,
            small = true,
            style = if (g.state == GroupJoinState.None) ButtonStyle.Ink else ButtonStyle.Outline,
            enabled = g.state != GroupJoinState.Requested,
            modifier = Modifier.testTag("public-group-join"),
        )
    }
}

/** A link a friend shared: the address, and who shared it. */
@Composable
internal fun SharedLinkRow(l: SharedLink, now: Long, onOpen: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.page, vertical = Space.s).testTag("shared-link"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HopIcons.Link, null, Modifier.size(18.dp), tint = c.secondary)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(AroundYou.shortUrl(l.url), style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "Shared by ${l.post.author.name.substringBefore(' ')} · ${social.hop.util.Format.relative(l.post.ts, now)}",
                style = HopTheme.type.caption,
                color = c.secondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun SectionSpacer() = Spacer(Modifier.height(Space.s))
