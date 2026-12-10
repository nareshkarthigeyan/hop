package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A countdown in a chat. [at]: the moment it counts down to. */
data class Countdown(val title: String, val emoji: String, val at: Long, val creator: FeedId, val removed: Boolean = false)

/**
 * chat lane (#103): countdowns ("Goa trip in 12 days ✈️"). A countdown is a card
 * ([ChatAppKind.COUNTDOWN]); its creator or a group admin changes or removes it with
 * [ChatAppKind.COUNTDOWN_EDIT] records (the last one wins; anyone else's are ignored on every
 * phone). Days count by the calendar in this phone's time zone.
 */
object Countdowns {
    const val TITLE_MAX = 40
    const val DEFAULT_EMOJI = "🎉"
    val EMOJIS = listOf("🎉", "✈️", "🎂", "🏖️", "🎄", "🎓", "💍", "🎬", "⚽", "🎵", "🏠", "⏳")

    /** The alert goes at 9 am on the day (or at the moment itself, if that's earlier). */
    val ALERT: LocalTime = LocalTime.of(9, 0)

    fun card(title: String, emoji: String, at: Long): String =
        JSONObject().put("t", title.trim().take(TITLE_MAX)).put("e", emoji).put("at", at).toString()

    fun edit(title: String, emoji: String, at: Long): String = card(title, emoji, at)
    fun remove(): String = JSONObject().put("del", true).toString()

    fun fallback(name: String, title: String, emoji: String, at: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "$name started a countdown: $title $emoji, ${date(at, zone, locale)}\nUpdate Hop to see it"

    /** Can the countdown be set to [at]? Not in the past, within five years. */
    fun valid(at: Long, now: Long): Boolean = at > now && at <= now + 5L * 366 * 86_400_000L

    private fun parse(data: String): Triple<String, String, Long>? {
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val t = o.optString("t").replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() && it.length <= TITLE_MAX } ?: return null
        val e = o.optString("e").trim().takeIf { it.isNotEmpty() && it.length <= 16 } ?: DEFAULT_EMOJI
        val at = o.optLong("at", 0L).takeIf { it > 0 } ?: return null
        return Triple(t, e, at)
    }

    /** The countdown on a card by [creator]; edits count from the creator or an admin in [admins]. */
    fun resolve(creator: FeedId, apps: List<ChatApp>, admins: Set<FeedId> = emptySet()): Countdown? {
        val card = apps.firstOrNull { it.kind == ChatAppKind.COUNTDOWN && it.author == creator } ?: return null
        val (t, e, at) = parse(card.data) ?: return null
        var c = Countdown(t, e, at, creator)
        for (r in apps) {
            if (r.kind != ChatAppKind.COUNTDOWN_EDIT || c.removed) continue
            if (r.author != creator && r.author !in admins) continue
            if (runCatching { JSONObject(r.data).optBoolean("del") }.getOrDefault(false)) {
                c = c.copy(removed = true)
                continue
            }
            parse(r.data)?.let { (t2, e2, at2) -> c = c.copy(title = t2, emoji = e2, at = at2) }
        }
        return c
    }

    /** Calendar days from [now] to [at] in [zone]: 0 today, 1 tomorrow, negative once past. */
    fun days(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), Instant.ofEpochMilli(at).atZone(zone).toLocalDate())

    /** Shown pinned from now until its day is over. */
    fun live(c: Countdown, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean = !c.removed && days(c.at, now, zone) >= 0

    /** "Goa trip in 12 days ✈️", "Goa trip is tomorrow ✈️", "Goa trip: Today! 🎉". */
    fun headline(c: Countdown, now: Long, zone: ZoneId = ZoneId.systemDefault()): String = when (val d = days(c.at, now, zone)) {
        0L -> "${c.title} is today 🎉"
        1L -> "${c.title} is tomorrow ${c.emoji}"
        else -> if (d < 0) "${c.title} ${c.emoji}" else "${c.title} in $d days ${c.emoji}"
    }

    /** The big number on the card and its unit: "12" / "days", "Today!" / "". */
    fun big(c: Countdown, now: Long, zone: ZoneId = ZoneId.systemDefault()): Pair<String, String> = when (val d = days(c.at, now, zone)) {
        0L -> "Today" to "🎉"
        1L -> "1" to "day"
        else -> if (d < 0) "Done" to "" else "$d" to "days"
    }

    /** "Wed 24 Dec 2026, 6:30 pm". */
    fun date(at: Long, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", locale)).replace("AM", "am").replace("PM", "pm")

    /** When the "Today!" alert goes: 9 am on the day, or the moment itself if that's earlier. */
    fun alertAt(at: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val nine = t.with(ALERT).withSecond(0).withNano(0).toInstant().toEpochMilli()
        return minOf(nine, at)
    }

    /** The live countdowns of a chat, soonest first. */
    fun pinned(all: List<Pair<String, Countdown>>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Pair<String, Countdown>> =
        all.filter { live(it.second, now, zone) }.sortedBy { it.second.at }
}
