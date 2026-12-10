package social.hop.data

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * chat (#113): "Remind me about this" on a message. Local only: a reminder lives on this phone,
 * nobody else knows, and nothing goes over the network.
 */
data class Reminder(
    val id: String,
    /** Chat id (a feed for a private chat, a group id). */
    val chat: String,
    val messageId: String,
    /** Who wrote the message ("You" for me), for the notification. */
    val author: String,
    /** A one-line summary of the message. */
    val snippet: String,
    /** When to remind (ms). */
    val at: Long,
    val createdAt: Long,
    /** chat lane (#103): a countdown's "Today! 🎉" alert, not a reminder I set ([snippet] is its title). */
    val countdown: Boolean = false,
) {
    /** The notification's text: `Maya: “send the tickets”`. */
    val line: String get() = if (countdown) snippet else if (snippet.isBlank()) "$author's message" else "$author: “$snippet”"

    companion object {
        /** Longest snippet kept. */
        const val SNIPPET_MAX = 90

        fun snippetOf(text: String): String {
            val one = text.replace(Regex("\\s+"), " ").trim()
            return if (one.length <= SNIPPET_MAX) one else one.take(SNIPPET_MAX - 1).trimEnd() + "…"
        }
    }
}

/** The quick choices in the Remind me sheet. Pure (clock and zone passed in), unit tested. */
object ReminderTimes {
    data class Choice(val key: String, val title: String, val at: Long)

    /** Evening reminders ring at 9 pm, morning ones at 9 am. */
    val EVENING: LocalTime = LocalTime.of(21, 0)
    val MORNING: LocalTime = LocalTime.of(9, 0)

    /**
     * In 1 hour; Tonight (9 pm) while it's at least half an hour away; Tomorrow morning (9 am),
     * or This morning when it's still before 6 am.
     */
    fun choices(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Choice> {
        val t = Instant.ofEpochMilli(now).atZone(zone)
        val out = ArrayList<Choice>()
        out += Choice("hour", "In 1 hour", now + 3_600_000L)
        val tonight = t.with(EVENING).withSecond(0).withNano(0)
        if (tonight.toInstant().toEpochMilli() - now >= 30 * 60_000L) out += Choice("tonight", "Tonight", ms(tonight))
        val morning = if (t.toLocalTime() < LocalTime.of(6, 0)) {
            Choice("morning", "This morning", ms(t.with(MORNING).withSecond(0).withNano(0)))
        } else {
            Choice("morning", "Tomorrow morning", ms(t.plusDays(1).with(MORNING).withSecond(0).withNano(0)))
        }
        out += morning
        return out
    }

    /** Is [at] a time a reminder can be set for (at least a minute ahead, within a year)? */
    fun valid(at: Long, now: Long): Boolean = at >= now + 60_000L && at <= now + 366L * 86_400_000L

    /** "9:00 pm", "Tomorrow, 9:00 am", "Fri 12 Dec, 9:00 am". */
    fun label(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val n = Instant.ofEpochMilli(now).atZone(zone)
        val time = t.format(DateTimeFormatter.ofPattern("h:mm a", locale)).lowercase(locale)
        val days = java.time.temporal.ChronoUnit.DAYS.between(n.toLocalDate(), t.toLocalDate())
        return when (days) {
            0L -> "Today, $time"
            1L -> "Tomorrow, $time"
            else -> t.format(DateTimeFormatter.ofPattern("EEE d MMM", locale)) + ", " + time
        }
    }

    private fun ms(t: ZonedDateTime) = t.toInstant().toEpochMilli()
}

/** The reminders on this phone: pure operations and their JSON form (unit tested). */
data class ReminderBook(val all: List<Reminder> = emptyList()) {
    /** Most reminders kept at once. */
    companion object {
        const val MAX = 200

        fun fromJson(json: String?): ReminderBook {
            if (json.isNullOrBlank()) return ReminderBook()
            return runCatching {
                val arr = JSONArray(json)
                val list = ArrayList<Reminder>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val chat = o.optString("chat")
                    val msg = o.optString("msg")
                    val at = o.optLong("at", 0L)
                    if (id.isEmpty() || chat.isEmpty() || msg.isEmpty() || at <= 0L) continue
                    list += Reminder(id, chat, msg, o.optString("author"), o.optString("snippet"), at, o.optLong("created", 0L), o.optBoolean("cd", false))
                }
                ReminderBook(list.sortedBy { it.at })
            }.getOrDefault(ReminderBook())
        }
    }

    fun toJson(): String = JSONArray().apply {
        all.forEach { r ->
            put(JSONObject().put("id", r.id).put("chat", r.chat).put("msg", r.messageId).put("author", r.author).put("snippet", r.snippet).put("at", r.at).put("created", r.createdAt).apply { if (r.countdown) put("cd", true) })
        }
    }.toString()

    /** Adds [r], replacing any reminder for the same message (one per message; a countdown's alert is apart). */
    fun add(r: Reminder): ReminderBook {
        val rest = all.filterNot { it.id == r.id || (it.chat == r.chat && it.messageId == r.messageId && it.countdown == r.countdown) }
        return ReminderBook((rest + r).sortedBy { it.at }.takeLast(MAX))
    }

    fun cancel(id: String): ReminderBook = ReminderBook(all.filterNot { it.id == id })

    /** Reminders whose time has come. */
    fun due(now: Long): List<Reminder> = all.filter { it.at <= now }

    fun upcoming(now: Long): List<Reminder> = all.filter { it.at > now }

    /** The reminders I set in [chat] (not countdown alerts). */
    fun forChat(chat: String): List<Reminder> = all.filter { it.chat == chat && !it.countdown }

    fun forMessage(chat: String, messageId: String): Reminder? = all.firstOrNull { it.chat == chat && it.messageId == messageId && !it.countdown }

    /** chat lane (#103): the alert for countdown [cardId], if one is set. */
    fun countdownAlert(chat: String, cardId: String): Reminder? = all.firstOrNull { it.chat == chat && it.messageId == cardId && it.countdown }

    /** Drops reminders for chats that are gone (deleted from this phone). */
    fun keepChats(chats: Set<String>): ReminderBook = ReminderBook(all.filter { it.chat in chats })
}
