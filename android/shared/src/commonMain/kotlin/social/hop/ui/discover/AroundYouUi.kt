package social.hop.ui.discover

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.FriendRules
import social.hop.data.GroupJoinState
import social.hop.data.PublicGroup
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.mascot.Mascot
import social.hop.ui.mascot.MascotPose
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Motion
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import java.security.MessageDigest
import kotlin.math.abs

/*
 * profile (#97): Discover's "around you" layout. Light, with the mascot where it helps: big friendly heads for people,
 * small clusters for groups, one mascot for an empty page. Motion is gentle and stops with reduced motion.
 */

private val CardShape = RoundedCornerShape(20.dp)

/** Fades and lifts a block in once, [index] steps after the page appears. Still with reduced motion. */
@Composable
internal fun Modifier.entrance(index: Int): Modifier {
    if (HopTheme.reducedMotion) return this
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(60L * index.coerceAtMost(8))
        p.animateTo(1f, tween(380))
    }
    val lift = with(LocalDensity.current) { 16.dp.toPx() }
    return this.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * lift
    }
}

/** A number that counts up to [value] the first time it shows (at once with reduced motion). */
@Composable
private fun countUp(value: Int): Int {
    if (HopTheme.reducedMotion) return value
    var started by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }
    val shown by animateIntAsState(if (started) value else 0, tween(700), label = "count")
    return shown
}

/** The page's header: "Around you", who's around, my own head, and search behind an icon. */
@Composable
internal fun AroundYouHeader(
    me: Profile?,
    friends: Int,
    online: Int,
    onSearch: () -> Unit,
    onMe: () -> Unit,
) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(start = Space.page, end = Space.s, top = Space.m, bottom = Space.s).testTag("around-header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (me != null) {
            Box(Modifier.clip(social.hop.ui.avatar.AvatarOutline).clickable(onClick = onMe).testTag("around-me")) { Avatar(me, 48.dp) }
            Spacer(Modifier.width(Space.m))
        }
        Column(Modifier.weight(1f)) {
            Text("Around you", style = HopTheme.type.title, color = c.text)
            val f = countUp(friends)
            val o = countUp(online)
            Text(
                AroundYou.headerLine(f, o),
                style = HopTheme.type.caption,
                color = c.secondary,
                maxLines = 1,
                modifier = Modifier.testTag("around-count"),
            )
        }
        HopIconButton(HopIcons.Search, "Search", onSearch, modifier = Modifier.testTag("discover-search"))
    }
}

/** Section heading, a little bigger than a settings label; [trailing] for a small action. */
@Composable
internal fun AroundTitle(title: String, subtitle: String?, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            if (subtitle != null) Text(subtitle, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        trailing()
    }
}

// ---- Live now ------------------------------------------------------------------------------------

/** One card per live thing (a group call, a Jam), all the same size, sliding in one after another. */
@Composable
internal fun LiveCarousel(
    items: List<LiveItem>,
    onOpen: (LiveItem) -> Unit,
    onJoin: (LiveItem) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth().testTag("live-carousel"),
        contentPadding = PaddingValues(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        itemsIndexed(items, key = { _, it -> it.key }) { i, item ->
            SlideIn(i) { LiveCard(item, { onOpen(item) }, { onJoin(item) }) }
        }
    }
}

@Composable
private fun SlideIn(index: Int, content: @Composable () -> Unit) {
    if (HopTheme.reducedMotion) return content()
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(70L * index.coerceAtMost(6))
        p.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow))
    }
    val dx = with(LocalDensity.current) { 48.dp.toPx() }
    Box(Modifier.graphicsLayer { alpha = p.value.coerceIn(0f, 1f); translationX = (1f - p.value) * dx }) { content() }
}

/** The breathing dot and a word: "Live" for a call, "Jam" for a Jam. */
@Composable
private fun LiveBadge(word: String) {
    val c = HopTheme.colors
    val a = if (HopTheme.reducedMotion) 1f else {
        val t = rememberInfiniteTransition(label = "live")
        t.animateFloat(1f, 0.3f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "live-dot").value
    }
    Row(
        Modifier.background(c.accentSoft, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).alpha(a).background(c.accent, CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(word, style = HopTheme.type.caption, color = c.accentText)
    }
}

/** The face size on every live card: one size, so a person never shows big here and small there. */
private val LiveFace = 36.dp

/**
 * A live thing: who's in it (one row of heads), where (the group's heads, or whose Jam), what it is, and Join.
 * Tapping the card opens the group; Join goes straight in.
 */
@Composable
private fun LiveCard(item: LiveItem, onOpen: () -> Unit, onJoin: () -> Unit) {
    val c = HopTheme.colors
    val tag = when (item) { is LiveItem.Call -> "live-call"; is LiveItem.Jam -> "live-jam" }
    Column(
        Modifier
            .width(256.dp)
            .height(172.dp)
            .clip(CardShape)
            .background(c.surface)
            .border(1.dp, c.hairline, CardShape)
            .clickable(onClick = onOpen)
            .padding(Space.m)
            .testTag(tag),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Faces(item.people, LiveFace, overlap = 12.dp, max = 4)
            Spacer(Modifier.weight(1f))
            LiveBadge(if (item is LiveItem.Jam) LiveNowCopy.badge(item.jam) else "Live")
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (item) {
                is LiveItem.Call -> GroupCluster(item.live.call.groupId, 3, size = 26.dp)
                is LiveItem.Jam -> if (item.jam.kind == social.hop.data.model.LiveJamKind.Group) GroupCluster(item.jam.chatId, 3, size = 26.dp)
            }
            if (item !is LiveItem.Jam || item.jam.kind == social.hop.data.model.LiveJamKind.Group) Spacer(Modifier.width(6.dp))
            Text(
                when (item) { is LiveItem.Call -> item.live.groupName; is LiveItem.Jam -> LiveNowCopy.jamTitle(item.jam) },
                style = HopTheme.type.headline,
                color = c.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            when (item) {
                is LiveItem.Call -> LiveNowCopy.kind(item.live.call)
                is LiveItem.Jam -> LiveNowCopy.nowPlaying(item.jam)
            },
            style = HopTheme.type.caption,
            color = c.secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.height(Space.s))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val action = if (item is LiveItem.Jam) LiveNowCopy.action(item.jam) else "Join"
            PillButton(
                action,
                onJoin,
                small = true,
                style = if (action == "Open") ButtonStyle.Outline else ButtonStyle.Ink,
                modifier = Modifier.testTag(if (action == "Join") "$tag-join" else "$tag-${action.lowercase()}"),
            )
            if (item is LiveItem.Jam) {
                Spacer(Modifier.width(Space.s))
                Text(LiveNowCopy.listening(item.people.size), style = HopTheme.type.caption, color = c.tertiary)
            }
        }
    }
}

/** Friends online who aren't on a card above: a light strip of heads with the green ring, breathing. */
@Composable
internal fun OnlineStrip(people: List<Profile>, onPerson: (Profile) -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = Space.m).testTag("online-strip")) {
        Text(
            if (people.size == 1) "Also online" else "Also online · ${people.size}",
            style = HopTheme.type.caption,
            color = c.secondary,
            modifier = Modifier.padding(horizontal = Space.page),
        )
        LazyRow(
            Modifier.fillMaxWidth().padding(top = Space.s),
            contentPadding = PaddingValues(horizontal = Space.page),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            itemsIndexed(people, key = { _, p -> "on-" + p.feed }) { i, p -> OnlineHead(p, i) { onPerson(p) } }
        }
    }
}

@Composable
private fun OnlineHead(p: Profile, index: Int, onOpen: () -> Unit) {
    val c = HopTheme.colors
    val breathe = if (HopTheme.reducedMotion) 1f else {
        val t = rememberInfiniteTransition(label = "breathe")
        t.animateFloat(1f, 1.05f, infiniteRepeatable(tween(1600 + 170 * (index % 4)), RepeatMode.Reverse), label = "breathe-$index").value
    }
    Column(
        Modifier.width(60.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen).testTag("online-${p.handle}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .graphicsLayer { scaleX = breathe; scaleY = breathe }
                .border(2.dp, OnlineRing, RoundedCornerShape(30))
                .padding(3.dp),
        ) { Avatar(p, 44.dp) }
        Text(
            p.name.substringBefore(' '),
            style = HopTheme.type.caption,
            color = c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** The ring round someone who's online: the calm green of Hop's kind colours. */
private val OnlineRing @Composable get() = HopTheme.colors.kind.quote

/** Nothing live: the mascot looking around, and the way to start something. */
@Composable
internal fun LiveEmpty(onStartJam: () -> Unit) {
    val c = HopTheme.colors
    // #124: the same calm, centred mascot moment as the other empty states, sized for a section.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.page)
            .clip(CardShape)
            .background(c.surface)
            .border(1.dp, c.hairline, CardShape)
            .padding(horizontal = Space.l, vertical = Space.l)
            .testTag("live-empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Mascot(MascotPose.Headphones, width = 168.dp, height = 132.dp, count = 3)
        Spacer(Modifier.height(Space.m))
        Text("Nothing live right now", style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center)
        Text(
            "When friends are on a call or in a Jam, you can drop in from here.",
            style = HopTheme.type.callout,
            color = c.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.m),
        )
        StartJamButton(onStartJam)
    }
}

/** "Start a Jam", with two heads sharing headphones for its icon. */
@Composable
internal fun StartJamButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val haptics = rememberHaptics()
    Row(
        modifier
            .clip(CircleShape)
            .border(1.dp, c.hairline, CircleShape)
            .clickable { haptics.tick(); onClick() }
            .padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp)
            .testTag("discover-start-jam"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        social.hop.ui.jam.JamLogo(28.dp)
        Spacer(Modifier.width(6.dp))
        Text("Start a Jam", style = HopTheme.type.label, color = c.text)
    }
}

/** Up to [max] faces overlapping left to right, each cut out from the one before; "+N" for the rest. */
@Composable
internal fun Faces(people: List<Profile>, size: Dp, overlap: Dp = size / 3, max: Int = 3) {
    val c = HopTheme.colors
    val all = people.distinctBy { it.feed }
    val shown = all.take(max)
    if (shown.isEmpty()) return
    val more = all.size - shown.size
    val step = size - overlap
    val count = shown.size + if (more > 0) 1 else 0
    Box(Modifier.width(size + step * (count - 1)).height(size)) {
        shown.forEachIndexed { i, p ->
            Box(Modifier.offset(x = step * i).size(size).background(c.background, CircleShape).padding(1.5.dp)) {
                Avatar(p, size - 3.dp)
            }
        }
        if (more > 0) {
            Box(
                Modifier.offset(x = step * shown.size).size(size).background(c.background, CircleShape).padding(1.5.dp)
                    .background(c.raised, RoundedCornerShape(30)),
                contentAlignment = Alignment.Center,
            ) { Text("+$more", style = HopTheme.type.caption, color = c.secondary, maxLines = 1) }
        }
    }
}

// ---- Popular -------------------------------------------------------------------------------------

/** Why a post is here, as faces then words: "Liked by Maya and Theo". */
@Composable
internal fun PopularWhy(p: PopularPost, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(modifier.fillMaxWidth().padding(start = Space.page, end = Space.page, top = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Faces(p.likedBy + p.repostedBy, 22.dp, overlap = 8.dp)
        Spacer(Modifier.width(Space.s))
        Text(AroundYou.popularLabel(p.likedBy, p.repostedBy), style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("popular-why"))
    }
}

/** The most popular post, in a card of its own. */
@Composable
internal fun FeaturedPopular(p: PopularPost, row: @Composable () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier
            .padding(horizontal = Space.m)
            .fillMaxWidth()
            .clip(CardShape)
            .border(1.dp, c.hairline, CardShape)
            .background(c.background)
            .testTag("popular-featured"),
    ) {
        PopularWhy(p)
        row()
    }
}

// ---- People you may know -------------------------------------------------------------------------

/** People you may know as cards: swipe one up to put it away for now. */
@Composable
internal fun PeopleCarousel(
    people: List<Suggestion>,
    onPerson: (Profile) -> Unit,
    onAdd: (Profile) -> Unit,
    onDismiss: (Profile) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth().testTag("people-carousel"),
        contentPadding = PaddingValues(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        itemsIndexed(people, key = { _, s -> s.person.feed }) { i, s ->
            Box(Modifier.animateItem()) {
                SlideIn(i) { PersonCard(s, { onPerson(s.person) }, { onAdd(s.person) }, { onDismiss(s.person) }) }
            }
        }
    }
}

@Composable
private fun PersonCard(s: Suggestion, onOpen: () -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val p = s.person
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val gone = with(LocalDensity.current) { 220.dp.toPx() }
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val pop = remember { Animatable(1f) }
    val reduced = HopTheme.reducedMotion
    Column(
        Modifier
            .width(156.dp)
            .graphicsLayer {
                translationY = drag.value
                alpha = (1f - abs(drag.value) / gone).coerceIn(0f, 1f)
            }
            .draggable(
                rememberDraggableState { d -> scope.launch { drag.snapTo((drag.value + d).coerceAtMost(0f)) } },
                Orientation.Vertical,
                onDragStopped = {
                    if (drag.value < -threshold) {
                        haptics.select()
                        drag.animateTo(-gone, tween(180))
                        onDismiss()
                    } else {
                        drag.animateTo(0f, spring())
                    }
                },
            )
            .clip(CardShape)
            .background(c.surface)
            .border(1.dp, c.hairline, CardShape)
            .clickable(onClick = onOpen)
            .padding(Space.m)
            .testTag("person-card-${p.handle}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Avatar(p, 80.dp)
        Spacer(Modifier.height(Space.s))
        Text(p.name, style = HopTheme.type.label, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        Row(Modifier.height(22.dp).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.via.isNotEmpty()) {
                Faces(s.via, 16.dp, overlap = 6.dp)
                Spacer(Modifier.width(4.dp))
            }
            Text(AroundYou.mutualLine(s.via.size), style = HopTheme.type.caption, color = c.secondary, maxLines = 1)
        }
        Spacer(Modifier.height(Space.s))
        val state = FriendRules.state(p.iFollow, p.followsMe, false)
        val label = FriendRules.label(state)
        AnimatedContent(label, transitionSpec = { fadeIn(tween(Motion.FAST)) togetherWith fadeOut(tween(Motion.FAST)) }, label = "add") { text ->
            PillButton(
                text,
                {
                    haptics.tick()
                    scope.launch {
                        if (!reduced) {
                            pop.snapTo(0.86f)
                            pop.animateTo(1f, spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium))
                        }
                    }
                    onAdd()
                },
                small = true,
                style = if (text == "Add friend" || text == "Accept") ButtonStyle.Ink else ButtonStyle.Outline,
                modifier = Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value }.testTag("person-card-add"),
            )
        }
    }
}

// ---- Photos --------------------------------------------------------------------------------------

/** One big tile and small ones beside and below it. */
@Composable
internal fun PhotoMosaic(photos: List<Post>, onOpen: (Post) -> Unit) {
    if (photos.isEmpty()) return
    val gap = 3.dp
    val shown = photos.take(6)
    // One "Tap to load" for the photos this phone hasn't downloaded (auto-download rules stay as they are);
    // the tiles themselves just show their soft preview.
    val store = social.hop.ui.common.LocalAppContainer.current.images
    val arrived by store.arrived.collectAsStateWithLifecycle()
    val fetching by store.fetching.collectAsStateWithLifecycle()
    val missing = shown.mapNotNull { it.images.firstOrNull() }.filter { !it.available && it.hash !in arrived }
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.m).clip(RoundedCornerShape(16.dp)).testTag("photo-mosaic")) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Tile(shown[0], Modifier.weight(2f).aspectRatio(1f), onOpen)
                if (shown.size > 1) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                        Tile(shown[1], Modifier.fillMaxWidth().aspectRatio(1f), onOpen)
                        shown.getOrNull(2)?.let { Tile(it, Modifier.fillMaxWidth().aspectRatio(1f), onOpen) }
                            ?: Spacer(Modifier.fillMaxWidth().aspectRatio(1f))
                    }
                }
            }
            val rest = shown.drop(3)
            if (rest.isNotEmpty()) {
                Spacer(Modifier.height(gap))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (i in 0 until 3) {
                        val p = rest.getOrNull(i)
                        if (p == null) Spacer(Modifier.weight(1f)) else Tile(p, Modifier.weight(1f).aspectRatio(1f), onOpen)
                    }
                }
            }
        }
        if (missing.isNotEmpty()) {
            val loading = missing.any { it.hash in fetching }
            Box(
                Modifier.align(Alignment.BottomCenter).padding(bottom = Space.m).clip(CircleShape)
                    .clickable(enabled = !loading) { missing.forEach { store.fetch(it.hash) } }
                    .testTag("mosaic-load"),
            ) {
                social.hop.ui.components.LoadPill(loading, if (missing.size == 1) "Tap to load 1 photo" else "Tap to load ${missing.size} photos")
            }
        }
    }
}

@Composable
private fun Tile(p: Post, modifier: Modifier, onOpen: (Post) -> Unit) {
    val first = p.images.firstOrNull() ?: return
    Box(modifier.background(HopTheme.colors.raised).testTag("mosaic-${p.id}")) {
        social.hop.ui.components.ImageTile(first, Modifier.fillMaxSize(), 0, protect = p.isPhoto, loadPill = false) { onOpen(p) }
    }
}

// ---- Groups --------------------------------------------------------------------------------------

/** A group's face: two or three small mascot heads, from the group's id (the same group, the same heads). */
@Composable
internal fun GroupCluster(groupId: String, members: Int, size: Dp = 48.dp) {
    val n = members.coerceIn(2, 3)
    val head = size * 0.62f
    val c = HopTheme.colors
    val seeds = remember(groupId, n) {
        (0 until n).map { i -> MessageDigest.getInstance("SHA-256").digest("hop-group-face/$groupId/$i".toByteArray()) }
    }
    Box(Modifier.size(size).testTag("group-cluster")) {
        val spots = if (n == 2) listOf(0f to 0.38f, 0.38f to 0f) else listOf(0f to 0.38f, 0.38f to 0.38f, 0.19f to 0f)
        seeds.forEachIndexed { i, seed ->
            val (x, y) = spots[i]
            Box(Modifier.offset(x = size * x, y = size * y).size(head).background(c.background, CircleShape).padding(1.5.dp)) {
                Avatar(seed, head - 3.dp)
            }
        }
    }
}

/** A public group with its line and button. */
@Composable
internal fun PublicGroupCard(g: PublicGroup, onOpen: () -> Unit, onJoin: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = Space.page, vertical = Space.s).testTag("public-group"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupCluster(g.groupId, g.memberCount)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(g.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Avatar(g.listedBy, 16.dp)
                Spacer(Modifier.width(Space.xs))
                Text(AroundYou.groupLine(g), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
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

// ---- Graph ---------------------------------------------------------------------------------------

/** The people graph, drifting slowly while it sits on the page. */
@Composable
internal fun DriftingGraph(modifier: Modifier = Modifier) {
    val drift = if (HopTheme.reducedMotion) 0f else {
        val t = rememberInfiniteTransition(label = "drift")
        t.animateFloat(-1f, 1f, infiniteRepeatable(tween(9000), RepeatMode.Reverse), label = "drift-x").value
    }
    val px = with(LocalDensity.current) { 6.dp.toPx() }
    Box(modifier.graphicsLayer { translationX = drift * px; translationY = -drift * px * 0.6f }) {
        social.hop.ui.discover.graph.InlinePeopleGraph(Modifier.fillMaxSize())
    }
}

// ---- Empty ---------------------------------------------------------------------------------------

/** A new phone, or a quiet network: the mascot looks around, with what to do next. */
@Composable
internal fun LookingAround(onInvite: () -> Unit, onJoinGroup: () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = Space.xl).testTag("discover-looking-around"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Mascot(MascotPose.LookingAround, width = 220.dp, height = 190.dp, count = 2)
        Spacer(Modifier.height(Space.l))
        Text("Looking around", style = HopTheme.type.title, color = c.text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(
            "Discover fills up with your friends and their friends: who's on, what they like, groups to join.",
            style = HopTheme.type.callout,
            color = c.secondary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.xl))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton("Invite a friend", onInvite, modifier = Modifier.weight(1f).testTag("around-invite"))
            PillButton("Join a group", onJoinGroup, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("around-join-group"))
        }
    }
}

// ---- Pull to refresh -----------------------------------------------------------------------------

/** Pull to refresh with the mascot peeking over the top. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun MascotRefreshBox(refreshing: Boolean, onRefresh: () -> Unit, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    val state = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    val haptics = rememberHaptics()
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.distanceFraction >= 1f }.collect { if (it) haptics.threshold() }
    }
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        state = state,
        indicator = {
            social.hop.ui.mascot.MascotRefresh(state.distanceFraction, refreshing, Modifier.align(Alignment.TopCenter))
        },
        content = content,
    )
}
