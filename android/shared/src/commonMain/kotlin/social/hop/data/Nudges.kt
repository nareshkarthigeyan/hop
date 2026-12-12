package social.hop.data

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * chat lane (#99): the kinds of nudge. A kind travels as an app record
 * ([social.hop.data.model.ChatAppKind.NUDGE_KIND], `{"k":"wave"}`) right after the plain nudge, so
 * older apps see a plain nudge and a nudge without a record is a poke.
 */
enum class NudgeKind(
    val id: String,
    val emoji: String,
    val label: String,
    /** "Aria [verb]" for the other person; "You [mine] Aria" for me. */
    private val theirs: String,
    private val mine: String,
    /** Vibration: off/on pairs in ms (the first is a delay). */
    val pattern: LongArray,
    /** 1-255: how hard it buzzes. A hug is soft. */
    val amplitude: Int,
) {
    POKE("poke", "👉", "Poke", "poked you", "poked", longArrayOf(0, 60, 70, 90), 200),
    WAVE("wave", "👋", "Wave", "waved at you", "waved at", longArrayOf(0, 40, 60, 40, 60, 40), 160),
    HUG("hug", "🤗", "Hug", "sent you a hug", "hugged", longArrayOf(0, 380, 220, 380), 70),
    HIGH_FIVE("high5", "🖐️", "High five", "wants a high five", "high-fived", longArrayOf(0, 30, 50, 140), 255),
    FISH("fish", "🐟", "Fish slap", "slapped you with a fish", "fish-slapped", longArrayOf(0, 90, 40, 90, 40, 220), 230),
    WAKE("wake", "⏰", "Wake up", "is trying to wake you up", "woke up", longArrayOf(0, 300, 120, 300, 120, 300, 120, 700), 255),
    ;

    fun theirLine(name: String) = "$name $theirs"
    fun myLine(name: String) = when (this) {
        POKE -> "You poked $name"
        WAVE -> "You waved at $name"
        HUG -> "You sent $name a hug"
        HIGH_FIVE -> "You high-fived $name"
        FISH -> "You slapped $name with a fish"
        WAKE -> "You tried to wake $name up"
    }

    /** The pop-up's headline. */
    fun popupLine(name: String) = when (this) {
        POKE -> "$name nudged you"
        WAVE -> "$name waved at you"
        HUG -> "$name sent you a hug"
        HIGH_FIVE -> "$name wants a high five"
        FISH -> "$name slapped you with a fish"
        WAKE -> "Wake up, $name is calling"
    }

    fun encode(): String = JSONObject().put("k", id).toString()

    companion object {
        val DEFAULT = POKE

        /** The kind in a record's JSON; anything unreadable is a poke. */
        fun decode(data: String?): NudgeKind {
            if (data.isNullOrBlank()) return DEFAULT
            val k = runCatching { JSONObject(data).optString("k") }.getOrNull() ?: return DEFAULT
            return entries.firstOrNull { it.id == k } ?: DEFAULT
        }

        fun of(id: String?): NudgeKind = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** One nudge in a private chat, oldest first. */
data class NudgeMark(val fromMe: Boolean, val ts: Long, val kind: NudgeKind = NudgeKind.POKE)

/** chat lane (#99): the kind a nudge row carries (its record from its own author), or a poke. */
fun social.hop.data.model.ChatItem.nudgeKind(): NudgeKind =
    NudgeKind.decode(apps.firstOrNull { it.kind == social.hop.data.model.ChatAppKind.NUDGE_KIND && it.author == author.feed }?.data)

/** The nudges of a private chat, oldest first: what war counts and the wait are worked out from. */
fun nudgeMarks(items: List<social.hop.data.model.ChatItem>): List<NudgeMark> =
    items.filter { it.nudge && !it.removed }.sortedBy { it.ts }.map { NudgeMark(it.fromMe, it.ts, it.nudgeKind()) }

/**
 * chat lane (#99): nudge wars. Nudging back within a minute starts one; every reply (the other
 * side's turn, within ten minutes of the last) adds to it; ten quiet minutes end it. Both phones
 * see the same nudges, so they count the same.
 */
object NudgeWar {
    const val START_MS = 60_000L
    const val QUIET_MS = NudgeRules.WAR_WINDOW_MS
    const val HIGH_FIVE_MS = 3_000L

    /** The war count at each nudge: 1 for a lone nudge, 2+ inside a war. */
    fun counts(nudges: List<NudgeMark>): IntArray {
        val out = IntArray(nudges.size)
        for (i in nudges.indices) {
            val n = nudges[i]
            val prev = nudges.getOrNull(i - 1)
            out[i] = if (prev == null) {
                1
            } else {
                val gap = n.ts - prev.ts
                val limit = if (out[i - 1] == 1) START_MS else QUIET_MS
                if (n.fromMe != prev.fromMe && gap in 0..limit) out[i - 1] + 1 else 1
            }
        }
        return out
    }

    /** The war going on now: its count (2+), or 0 when there is none or it went quiet. */
    fun current(nudges: List<NudgeMark>, now: Long): Int {
        val last = nudges.lastOrNull() ?: return 0
        if (now - last.ts > QUIET_MS) return 0
        val n = counts(nudges).last()
        return if (n >= 2) n else 0
    }

    /** Bigger effects as a war grows: 0 none, 1 at 5, 2 at 10, 3 at 25. */
    fun tier(count: Int): Int = when {
        count >= 25 -> 3
        count >= 10 -> 2
        count >= 5 -> 1
        else -> 0
    }

    fun label(count: Int): String = "Nudge war: $count " + when (tier(count)) {
        3 -> "🔥🔥🔥"
        2 -> "🔥🔥"
        else -> "🔥"
    }

    /** Nudge [i] is a high five answered (or answering) with one from the other side within 3 s. */
    fun highFiveCombo(nudges: List<NudgeMark>, i: Int): Boolean {
        val n = nudges[i]
        if (n.kind != NudgeKind.HIGH_FIVE) return false
        return listOfNotNull(nudges.getOrNull(i - 1), nudges.getOrNull(i + 1)).any {
            it.kind == NudgeKind.HIGH_FIVE && it.fromMe != n.fromMe && abs(it.ts - n.ts) <= HIGH_FIVE_MS
        }
    }

    /** "Wake up" goes once a day per friend: whether I already sent one on [now]'s day. */
    fun wakeUsed(lastWake: Long?, now: Long, zone: ZoneId): Boolean {
        if (lastWake == null) return false
        val day = { t: Long -> Instant.ofEpochMilli(t).atZone(zone).toLocalDate() }
        return day(lastWake) == day(now)
    }

    /** The kind to nudge back with: the same, except a second "Wake up" the same day (a poke). */
    fun backKind(theirs: NudgeKind, wakeUsed: Boolean): NudgeKind =
        if (theirs == NudgeKind.WAKE && wakeUsed) NudgeKind.POKE else theirs
}
