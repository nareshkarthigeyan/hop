package social.hop.ui.profile

import social.hop.platform.DeviceWords
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.launch
import social.hop.data.Birthday
import social.hop.data.BirthdayRules
import social.hop.data.FriendBirthday
import social.hop.data.MyBirthday
import social.hop.ui.LocalNavigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** Edit profile's line for the birthday row. */
internal fun birthdayLine(b: MyBirthday?): String = when {
    b == null -> "Friends get a reminder. Never the year."
    b.shown -> "${b.date.label()} · Friends see it"
    else -> "${b.date.label()} · Only you"
}

/** Edit profile → Birthday: the day and month, an optional year (never shared), and who sees it. */
@Composable
fun BirthdaySheet(onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val repo = container.birthdays
    val current by repo.mine.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    val scope = rememberCoroutineScope()
    val start = current?.date ?: Birthday(1, 1)
    var month by remember { mutableStateOf(start.month) }
    var day by remember { mutableStateOf(start.day) }
    var year by remember { mutableStateOf(current?.year?.toString().orEmpty()) }
    var shown by remember { mutableStateOf(current?.shown ?: true) }
    var reminders by remember { mutableStateOf(repo.store.remindersOn) }
    var saving by remember { mutableStateOf(false) }
    val maxDay = Month.of(month).maxLength()
    if (day > maxDay) day = maxDay
    val yearValue = year.toIntOrNull()
    val yearOk = year.isEmpty() || (yearValue != null && BirthdayRules.age(yearValue, repo.now().toLocalDate()) != null)

    fun save(value: MyBirthday?) {
        saving = true
        scope.launch {
            runCatching { repo.setMine(value) }
                .onSuccess {
                    onDismiss()
                    container.toast(
                        when {
                            value == null -> "Birthday removed"
                            value.shown -> "Saved. Friends will see ${value.date.label()}."
                            else -> "Saved on ${DeviceWords.thisDevice} only"
                        },
                    )
                }
                .onFailure { e -> saving = false; container.toast(e.friendly()) }
        }
    }

    HopSheet(onDismiss, tag = "birthday-sheet") {
        Text("Birthday", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(Space.m))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Wheel(
                items = (1..maxDay).map { it.toString() },
                selected = day - 1,
                onSelect = { day = it + 1 },
                tag = "birthday-day",
                modifier = Modifier.weight(0.35f),
            )
            Wheel(
                items = Month.entries.map { it.getDisplayName(TextStyle.FULL, Locale.getDefault()) },
                selected = month - 1,
                onSelect = { month = it + 1 },
                tag = "birthday-month",
                modifier = Modifier.weight(0.65f),
            )
        }
        Spacer(Modifier.height(Space.m))
        Box(Modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(10.dp)).padding(12.dp)) {
            if (year.isEmpty()) Text("Year (optional)", style = HopTheme.type.body, color = c.tertiary)
            BasicTextField(
                year, { v -> year = v.filter(Char::isDigit).take(4) },
                singleLine = true,
                textStyle = HopTheme.type.body.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("birthday-year"),
            )
        }
        Text(
            if (yearOk) "The year stays on ${DeviceWords.thisDevice}. Nobody sees it." else "That year doesn't look right",
            style = HopTheme.type.caption,
            color = if (yearOk) c.secondary else c.danger,
            modifier = Modifier.padding(top = Space.xs),
        )
        Spacer(Modifier.height(Space.l))
        Choice("Friends", "Your friends see the day and month, and get a reminder. Nobody else can read it.", shown, "birthday-shown") { shown = true }
        Hairline()
        Choice("Only me", "Kept on ${DeviceWords.thisDevice}. Nobody sees it or gets reminded.", !shown, "birthday-private") { shown = false }
        Hairline()
        Row(
            Modifier.fillMaxWidth().clickable { reminders = !reminders; repo.store.remindersOn = reminders }.padding(vertical = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Remind me of friends' birthdays", style = HopTheme.type.body, color = c.text)
                Text("The day before and on the day.", style = HopTheme.type.caption, color = c.secondary)
            }
            Switch(
                checked = reminders,
                onCheckedChange = { reminders = it; repo.store.remindersOn = it },
                colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent),
                modifier = Modifier.testTag("birthday-reminders"),
            )
        }
        Spacer(Modifier.height(Space.l))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (current != null) {
                Text(
                    "Remove",
                    style = HopTheme.type.label,
                    color = c.danger,
                    modifier = Modifier.clip(CircleShape).clickable(enabled = !saving) { save(null) }.padding(horizontal = 8.dp, vertical = 10.dp).testTag("birthday-remove"),
                )
            }
            Spacer(Modifier.weight(1f))
            PillButton(
                "Save",
                { save(MyBirthday(Birthday(day, month), yearValue.takeIf { year.isNotEmpty() }, shown)) },
                style = ButtonStyle.Ink,
                enabled = !saving && yearOk,
                modifier = Modifier.testTag("birthday-save"),
            )
        }
    }
}

@Composable
private fun Choice(title: String, body: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = Space.m).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.body, color = c.text)
            Text(body, style = HopTheme.type.caption, color = c.secondary)
        }
        Spacer(Modifier.width(Space.m))
        Box(
            Modifier.size(20.dp).clip(CircleShape).border(if (selected) 6.dp else 1.5.dp, if (selected) c.accent else c.tertiary, CircleShape),
        )
    }
}

private val ITEM = 40.dp

/** A short snapping list; the item in the middle band is the choice. Tapping an item picks it too. */
@Composable
private fun Wheel(items: List<String>, selected: Int, onSelect: (Int) -> Unit, tag: String, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val state: LazyListState = rememberLazyListState(initialFirstVisibleItemIndex = selected.coerceIn(0, items.lastIndex))
    val scope = rememberCoroutineScope()
    val centred by remember { derivedStateOf { state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > 0) 1 else 0 } }
    // Settled scrolling picks; a list that shrank (31 → 30 days) is clamped by the caller.
    LaunchedEffect(state, items.size) {
        snapshotFlow { state.isScrollInProgress to centred }.collect { (moving, i) ->
            if (!moving) onSelect(i.coerceIn(0, items.lastIndex))
        }
    }
    LaunchedEffect(selected) { if (!state.isScrollInProgress && centred != selected) state.scrollToItem(selected.coerceIn(0, items.lastIndex)) }
    Box(modifier.height(ITEM * 3).testTag(tag)) {
        Box(Modifier.fillMaxWidth().height(ITEM).align(Alignment.Center).background(c.raised, RoundedCornerShape(10.dp)))
        LazyColumn(
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state),
            contentPadding = PaddingValues(vertical = ITEM),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(items.size) { i ->
                val on = i == selected
                Text(
                    items[i],
                    style = HopTheme.type.body.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (on) c.text else c.tertiary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ITEM)
                        .clickable { onSelect(i); scope.launch { state.animateScrollToItem(i) } }
                        .padding(top = 9.dp)
                        .testTag("$tag-${i + 1}"),
                )
            }
        }
    }
}

/** On a profile: "Birthday 14 March", or "Birthday today 🎂". Only for me and friends who share it. */
@Composable
fun BirthdayLine(date: Birthday, today: Boolean, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(modifier.testTag("profile-birthday"), verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.Cake, null, Modifier.size(15.dp), tint = if (today) c.accentText else c.secondary)
        Spacer(Modifier.width(6.dp))
        Text(
            if (today) "Birthday today 🎂" else "Birthday ${date.label()}",
            style = HopTheme.type.callout,
            color = if (today) c.accentText else c.secondary,
        )
    }
}

/** Home: whose birthday it is today, with "Send wishes" (opens a chat). Dismissed for the day. */
@Composable
fun BirthdayBanner() {
    val repo = LocalAppContainer.current.birthdays
    val nav = LocalNavigator.current
    val today by repo.today.collectAsStateWithLifecycle()
    val day = repo.now().toLocalDate().toString()
    var dismissed by remember(day) { mutableStateOf("banner:$day" in repo.store.sent) }
    AnimatedVisibility(visible = today.isNotEmpty() && !dismissed) {
        BirthdayCard(today, onWish = { nav.chat(it.feed) }, onDismiss = {
            dismissed = true
            repo.store.sent = repo.store.sent + "banner:$day"
        })
    }
}

@Composable
private fun BirthdayCard(people: List<FriendBirthday>, onWish: (FriendBirthday) -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val first = people.first()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.page, vertical = Space.s)
            .clip(RoundedCornerShape(14.dp))
            .background(c.accentSoft)
            .padding(start = Space.l, top = Space.m, bottom = Space.m, end = Space.xs)
            .testTag("birthday-banner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🎂", style = HopTheme.type.title)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(
                if (people.size == 1) "It's ${first.name}'s birthday" else "Birthdays today",
                style = HopTheme.type.headline, color = c.text,
            )
            Text(
                if (people.size == 1) "Today. Say happy birthday." else BirthdayRules.names(people),
                style = HopTheme.type.caption, color = c.secondary,
            )
        }
        PillButton("Send wishes", { onWish(first) }, small = true, style = ButtonStyle.Ink, modifier = Modifier.testTag("birthday-wish"))
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onDismiss).testTag("birthday-banner-close"),
            contentAlignment = Alignment.Center,
        ) { Icon(HopIcons.Close, "Dismiss", Modifier.size(16.dp), tint = c.secondary) }
    }
}

/** On my birthday, once a year: a short burst of confetti over Home. */
@Composable
fun BirthdayConfetti() {
    val container = LocalAppContainer.current
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (container.birthdays.confettiDue()) {
            container.toast("Happy birthday 🎂")
            show = true
        }
    }
    if (!show || HopTheme.reducedMotion) return
    val colors = HopTheme.colors.confetti
    val pieces = remember {
        val r = Random(7)
        List(90) { Piece(r.nextFloat(), -r.nextFloat() * 0.3f, 0.6f + r.nextFloat() * 0.8f, r.nextFloat() * 360f, (r.nextFloat() - 0.5f) * 0.3f, r.nextInt(5)) }
    }
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        t.animateTo(1f, tween(2_600, easing = LinearEasing))
        show = false
    }
    Canvas(Modifier.fillMaxSize().testTag("birthday-confetti")) {
        val p = t.value
        for (piece in pieces) {
            val y = (piece.y + p * piece.speed * 1.3f) * size.height
            val x = (piece.x + piece.drift * p) * size.width
            if (y < -20f || y > size.height + 20f) continue
            rotate(piece.spin + p * 540f, Offset(x, y)) {
                drawRect(colors[piece.color % colors.size].copy(alpha = (1f - p).coerceIn(0f, 1f) * 0.95f), Offset(x - 5f, y - 3f), Size(10f, 6f))
            }
        }
    }
}

private class Piece(val x: Float, val y: Float, val speed: Float, val spin: Float, val drift: Float, val color: Int)
