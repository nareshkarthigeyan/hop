package social.hop.ui.messages

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import social.hop.data.Reminder
import social.hop.data.ReminderTimes
import social.hop.data.model.ChatItem
import social.hop.service.Reminders
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.LocalNow
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** This phone's reminders, kept fresh. */
@Composable
internal fun rememberReminders(): Reminders {
    val context = LocalContext.current
    return remember { Reminders.get(context) }
}

/**
 * "Remind me": In 1 hour, Tonight, Tomorrow morning, or a time picked on a calendar and a clock.
 * A message already set shows its time and Remove.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemindSheet(chat: String, item: ChatItem, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    val context = LocalContext.current
    val container = LocalAppContainer.current
    val reminders = rememberReminders()
    val haptics = rememberHaptics()
    val book by reminders.book.collectAsStateWithLifecycle()
    val now = remember { System.currentTimeMillis() }
    val current = book.forMessage(chat, item.id)
    var picking by remember { mutableStateOf(false) }

    fun set(at: Long) {
        if (!ReminderTimes.valid(at, System.currentTimeMillis())) {
            container.toast("Pick a time later than now")
            return
        }
        reminders.add(
            Reminder(
                id = UUID.randomUUID().toString(),
                chat = chat,
                messageId = item.id,
                author = if (item.fromMe) "You" else item.author.name,
                snippet = Reminder.snippetOf(previewText(item)),
                at = at,
                createdAt = System.currentTimeMillis(),
            ),
        )
        haptics.tick()
        val noNotifications = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        container.toast(
            if (noNotifications) "Reminder set. Turn on notifications for Hop to get it"
            else "I'll remind you " + ReminderTimes.label(at, System.currentTimeMillis()).replaceFirstChar { it.lowercase() },
        )
        onDismiss()
    }

    if (picking) {
        PickTime(onCancel = { picking = false }, onPick = { set(it) })
        return
    }
    HopSheet(onDismiss = onDismiss, tag = "remind-sheet") {
        Text("Remind me", style = HopTheme.type.headline, color = c.text)
        Text(
            (if (item.fromMe) "You" else item.author.name) + ": “" + Reminder.snippetOf(previewText(item)) + "”",
            style = HopTheme.type.caption,
            color = c.secondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp, bottom = Space.s),
        )
        if (current != null) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = Space.s).background(c.raised, RoundedCornerShape(14.dp)).padding(horizontal = Space.l, vertical = Space.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ChatIcons.Alarm, null, Modifier.size(18.dp), tint = c.accentText)
                Spacer(Modifier.width(10.dp))
                Text(ReminderTimes.label(current.at, now), style = HopTheme.type.label, color = c.text, modifier = Modifier.weight(1f))
                Text(
                    "Remove",
                    style = HopTheme.type.label,
                    color = c.danger,
                    modifier = Modifier.clip(CircleShape).clickable { reminders.cancel(current.id); haptics.select(); container.toast("Reminder removed"); onDismiss() }.padding(6.dp).testTag("remind-remove"),
                )
            }
        }
        ReminderTimes.choices(now).forEach { ch ->
            val icon = when (ch.key) {
                "tonight" -> ChatIcons.Moon
                "morning" -> ChatIcons.Sun
                else -> ChatIcons.Alarm
            }
            ChoiceRow(icon, ch.title, ReminderTimes.label(ch.at, now), "remind-${ch.key}") { set(ch.at) }
        }
        ChoiceRow(ChatIcons.Calendar, "Pick a time", null, "remind-pick") { picking = true }
        Spacer(Modifier.size(Space.s))
    }
}

@Composable
private fun ChoiceRow(icon: ImageVector, title: String, detail: String?, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 13.dp, horizontal = 4.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = c.text)
        Spacer(Modifier.width(14.dp))
        Text(title, style = HopTheme.type.body, color = c.text, modifier = Modifier.weight(1f))
        if (detail != null) Text(detail, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary)
    }
}

/** A calendar, then a clock. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PickTime(
    onCancel: () -> Unit,
    onPick: (Long) -> Unit,
    /** chat lane (#103): countdowns reach further, start from their current time and say so. */
    years: Long = 1,
    initial: Long? = null,
    confirm: String = "Set reminder",
) {
    val c = HopTheme.colors
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val start0 = initial?.let { Instant.ofEpochMilli(it).atZone(zone) }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    if (date == null) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (start0?.toLocalDate() ?: today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val d = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                    return !d.isBefore(today) && !d.isAfter(today.plusYears(years))
                }
                override fun isSelectableYear(year: Int) = year in today.year..today.year + years.toInt()
            },
        )
        DatePickerDialog(
            onDismissRequest = onCancel,
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                }, modifier = Modifier.testTag("remind-date-next")) { Text("Next", color = c.accentText) }
            },
            dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = c.text) } },
        ) { DatePicker(state, showModeToggle = false) }
        return
    }
    val start = start0?.toLocalTime() ?: LocalTime.now(zone).plusHours(1).withMinute(0)
    val time = rememberTimePickerState(initialHour = start.hour, initialMinute = start.minute)
    Dialog(onDismissRequest = onCancel) {
        Column(Modifier.background(c.surface, RoundedCornerShape(28.dp)).padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("At what time?", style = HopTheme.type.headline, color = c.text, modifier = Modifier.fillMaxWidth().padding(bottom = Space.l))
            TimePicker(time)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                TextButton(onClick = onCancel) { Text("Cancel", color = c.text) }
                TextButton(onClick = {
                    val d = date ?: return@TextButton
                    onPick(d.atTime(time.hour, time.minute).atZone(zone).toInstant().toEpochMilli())
                }, modifier = Modifier.testTag("remind-time-set")) { Text(confirm, color = c.accentText, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

/** Under a reminded message: a small alarm and its time. Tap to change or remove it. */
@Composable
internal fun ReminderChip(at: Long, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier.clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 3.dp).testTag("reminder-chip"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ChatIcons.Alarm, null, Modifier.size(12.dp), tint = c.accentText)
        Spacer(Modifier.width(4.dp))
        Text(ReminderTimes.label(at, LocalNow.current), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary)
    }
}

/**
 * The chat info page's Reminders: this chat's upcoming ones, each removable, opening the message.
 * Nothing when there are none.
 */
@Composable
fun ChatReminders(chat: String, onShow: (messageId: String) -> Unit) {
    val c = HopTheme.colors
    val context = LocalContext.current
    val reminders = rememberReminders()
    val book by reminders.book.collectAsStateWithLifecycle()
    val now = LocalNow.current
    val list = book.forChat(chat).filter { it.at > now - 60_000L }
    if (list.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = Space.m).testTag("info-reminders")) {
        Text("Reminders", style = HopTheme.type.headline, color = c.text, modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.s, bottom = Space.xs))
        list.forEach { r ->
            Row(
                Modifier.fillMaxWidth().clickable { onShow(r.messageId) }.padding(start = Space.page, end = 4.dp, top = 6.dp, bottom = 6.dp).testTag("info-reminder"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(ChatIcons.Alarm, null, Modifier.size(18.dp), tint = c.accentText)
                }
                Spacer(Modifier.width(Space.m))
                Column(Modifier.weight(1f)) {
                    Text(r.line, style = HopTheme.type.callout, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(ReminderTimes.label(r.at, now), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.secondary)
                }
                HopIconButton(HopIcons.Close, "Remove reminder", { reminders.cancel(r.id) }, tint = c.secondary, size = 18.dp, modifier = Modifier.testTag("info-reminder-remove"))
            }
        }
        if (!reminders.exactAllowed() && Build.VERSION.SDK_INT >= 31) {
            Text(
                "Reminders may come a few minutes late. Allow exact timing",
                style = HopTheme.type.caption,
                color = c.accentText,
                modifier = Modifier
                    .padding(horizontal = Space.page, vertical = 6.dp)
                    .clickable {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:" + context.packageName)))
                        }
                    }
                    .testTag("info-reminders-exact"),
            )
        }
    }
}
