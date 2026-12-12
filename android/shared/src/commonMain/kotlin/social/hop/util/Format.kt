package social.hop.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object Format {

    /** Compact relative time for rows: "now", "4m", "3h", "2d", "Mar 4", "Mar 4, 2024". */
    fun relative(ts: Long, now: Long, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String {
        val diff = (now - ts).coerceAtLeast(0)
        val minute = 60_000L
        return when {
            diff < minute -> "now"
            diff < 60 * minute -> "${diff / minute}m"
            diff < 24 * 60 * minute -> "${diff / (60 * minute)}h"
            diff < 7 * 24 * 60 * minute -> "${diff / (24 * 60 * minute)}d"
            sameYear(ts, now, zone) -> pattern("MMM d", zone, locale).format(Date(ts))
            else -> pattern("MMM d, yyyy", zone, locale).format(Date(ts))
        }
    }

    /** Full timestamp for the focal post of a thread: "9:41 AM · Dec 8, 2026". */
    fun full(ts: Long, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String =
        pattern("h:mm a", zone, locale).format(Date(ts)) + " · " + pattern("MMM d, yyyy", zone, locale).format(Date(ts))

    /** Time inside a chat: "9:41 AM", or "Mon 9:41 AM" when older than today. */
    fun chat(ts: Long, now: Long, zone: TimeZone = TimeZone.getDefault(), locale: Locale = Locale.getDefault()): String {
        val time = pattern("h:mm a", zone, locale).format(Date(ts))
        return when {
            sameDay(ts, now, zone) -> time
            now - ts < 6 * 24 * 3_600_000L -> pattern("EEE", zone, locale).format(Date(ts)) + " " + time
            else -> pattern("MMM d", zone, locale).format(Date(ts)) + ", " + time
        }
    }

    /** Counts: 999, 1.2K, 12K, 1.2M. Empty for zero, so rows stay quiet. */
    fun count(n: Int, showZero: Boolean = false): String = when {
        n <= 0 -> if (showZero) "0" else ""
        n < 1_000 -> n.toString()
        n < 10_000 -> trimZero(n / 1_000.0) + "K"
        n < 1_000_000 -> "${n / 1_000}K"
        else -> trimZero(n / 1_000_000.0) + "M"
    }

    fun bytes(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> trimZero(n / 1024.0) + " KB"
        n < 1024L * 1024 * 1024 -> trimZero(n / (1024.0 * 1024)) + " MB"
        else -> trimZero(n / (1024.0 * 1024 * 1024)) + " GB"
    }

    fun hops(hop: Int?): String? = when (hop) {
        0 -> "You"
        1 -> "1 hop away"
        2 -> "2 hops away"
        else -> null
    }

    private fun trimZero(v: Double): String {
        val s = String.format(Locale.US, "%.1f", v)
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }

    private fun pattern(p: String, zone: TimeZone, locale: Locale) =
        SimpleDateFormat(p, locale).apply { timeZone = zone }

    private fun sameYear(a: Long, b: Long, zone: TimeZone): Boolean {
        val ca = Calendar.getInstance(zone).apply { timeInMillis = a }
        val cb = Calendar.getInstance(zone).apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR)
    }

    private fun sameDay(a: Long, b: Long, zone: TimeZone): Boolean {
        val ca = Calendar.getInstance(zone).apply { timeInMillis = a }
        val cb = Calendar.getInstance(zone).apply { timeInMillis = b }
        return ca.get(Calendar.YEAR) == cb.get(Calendar.YEAR) && ca.get(Calendar.DAY_OF_YEAR) == cb.get(Calendar.DAY_OF_YEAR)
    }
}
