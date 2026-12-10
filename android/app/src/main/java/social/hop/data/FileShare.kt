package social.hop.data

import org.json.JSONObject
import social.hop.data.model.ChatItem
import social.hop.data.model.FeedId

/** money lane (#94): where a transfer is. */
enum class FileState(val core: String) {
    Offered("offered"),
    Waiting("waiting"),
    Receiving("receiving"),
    Sending("sending"),
    Paused("paused"),
    Done("done"),
    Cancelled("cancelled"),
    Declined("declined"),
    Failed("failed"),
    /** The app restarted: hand the transfer its file again to go on. */
    NeedsFile("needs_file"),
    ;

    val moving: Boolean get() = this == Waiting || this == Receiving || this == Sending
    val finished: Boolean get() = this == Done || this == Cancelled || this == Declined || this == Failed

    companion object {
        fun of(s: String): FileState = entries.firstOrNull { it.core == s } ?: Failed
    }
}

/** A transfer on this phone, live from the core. */
data class FileTransfer(
    val id: String,
    /** The other person's feed (our private chat). */
    val chat: FeedId,
    /** The offer card's message id. */
    val card: String,
    val incoming: Boolean,
    val name: String,
    val size: Long,
    val mime: String,
    val done: Long,
    val bytesPerSec: Long,
    val state: FileState,
    /** Direct path (true), through a relay (false), or not connected (null). */
    val direct: Boolean?,
    val error: String? = null,
    /** Bytes that crossed the network for [done]: less when the file went compressed. */
    val wire: Long = 0,
) {
    val progress: Float get() = if (size <= 0) (if (state == FileState.Done) 1f else 0f) else (done.toFloat() / size).coerceIn(0f, 1f)

    /** Seconds left at the current speed, or null. */
    val secondsLeft: Long? get() = if (bytesPerSec > 0 && state.moving) (size - done).coerceAtLeast(0) / bytesPerSec else null
}

/** A file offer card as every phone reads it from the chat's own records. */
data class FileOfferCard(
    val id: String,
    val name: String,
    val size: Long,
    val mime: String,
    val sender: FeedId,
    /** The latest answer: "accept", "decline", "done" (by the receiver) or "cancel" (by either). */
    val answer: String?,
)

/**
 * money lane (#94): reading file offers off chat items, and a few words for the UI. The bytes
 * themselves never travel in the chat (and never through a pub): only the offer and answers do.
 */
object FileShare {
    /** Files above this on mobile data get a warning first. */
    const val MOBILE_DATA_WARN = 50L * 1024 * 1024

    fun offer(item: ChatItem): FileOfferCard? {
        if (item.appCard != MoneyKind.FILE_OFFER || item.removed) return null
        val sender = item.author.feed
        val rec = item.apps.filter { it.kind == MoneyKind.FILE_OFFER && it.author == sender }.minByOrNull { it.seq } ?: return null
        val o = runCatching { JSONObject(rec.data) }.getOrNull() ?: return null
        val id = o.optString("id").takeIf { it.length == 64 } ?: return null
        val name = o.optString("n").takeIf { it.isNotBlank() && '/' !in it } ?: return null
        val size = o.optLong("s", -1).takeIf { it >= 0 } ?: return null
        // The receiver answers; either side may cancel. Each person's newest answer, in their order.
        val answers = item.apps.filter { it.kind == MoneyKind.FILE_ANSWER }
            .mapNotNull { r -> runCatching { JSONObject(r.data).optString("a") }.getOrNull()?.let { a -> Triple(r, a, r.author == sender) } }
            .filter { (_, a, bySender) -> if (bySender) a == "cancel" else a in setOf("accept", "decline", "done", "cancel") }
            .sortedWith(compareBy({ it.first.ts }, { it.first.seq }))
        val final = answers.lastOrNull { it.second in setOf("decline", "done", "cancel") }?.second
        return FileOfferCard(id, name, size, o.optString("m"), sender, final ?: answers.lastOrNull()?.second)
    }

    /** "2.4 MB". */
    fun size(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "${(n + 512) / 1024} KB"
        n < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / 1_048_576.0)
        else -> String.format(java.util.Locale.US, "%.2f GB", n / 1_073_741_824.0)
    }

    /** "3.1 MB/s". */
    fun speed(bps: Long): String = size(bps) + "/s"

    /** "about 2 min left". */
    fun eta(secs: Long?): String? = when {
        secs == null -> null
        secs < 60 -> "${secs.coerceAtLeast(1)} s left"
        secs < 3600 -> "about ${(secs + 30) / 60} min left"
        else -> "about ${secs / 3600} h ${(secs % 3600) / 60} min left"
    }

    /** The status line under a transfer. */
    fun status(t: FileTransfer): String = when (t.state) {
        FileState.Offered -> if (t.incoming) "Waiting for you" else "Waiting for them to accept"
        FileState.Waiting -> if (t.incoming) "Connecting to them…" else "Accepted · connecting…"
        FileState.Receiving, FileState.Sending -> listOfNotNull(
            "${size(t.done)} of ${size(t.size)}",
            t.bytesPerSec.takeIf { it > 0 }?.let { speed(it) },
            eta(t.secondsLeft),
        ).joinToString(" · ")
        FileState.Paused -> "Paused · ${size(t.done)} of ${size(t.size)}"
        FileState.Done -> listOfNotNull(if (t.incoming) "Saved" else "Sent", compressed(t)).joinToString(" · ")
        FileState.Cancelled -> "Cancelled"
        FileState.Declined -> "Declined"
        FileState.Failed -> t.error ?: "Didn't go through"
        FileState.NeedsFile -> if (t.incoming) "Tap to continue" else "Open the file again to keep sending"
    }

    /**
     * "Compressed · sent 12 MB of 48 MB" once a file went compressed and it saved something worth
     * mentioning (a fifth, and at least a megabyte); otherwise nothing.
     */
    fun compressed(t: FileTransfer): String? {
        if (t.wire <= 0 || t.done <= 0) return null
        val saved = t.done - t.wire
        if (saved < 1_048_576 || t.wire * 5 > t.done * 4) return null
        return "Compressed · sent ${size(t.wire)} of ${size(t.done)}"
    }

    /** "Direct" / "Through a relay" while connected. */
    fun path(t: FileTransfer): String? = when (t.direct) {
        true -> "Direct"
        false -> "Through a relay"
        null -> null
    }
}

/** What a file is, for its tile (colour and icon). */
enum class FileKind { Image, Video, Audio, Pdf, Doc, Sheet, Slides, Archive, App, Code, Text, Other;

    companion object {
        fun of(name: String, mime: String): FileKind {
            val ext = FileTypes.extension(name)
            val m = mime.lowercase()
            return when {
                ext in setOf("apk", "apks", "aab", "xapk", "exe", "msi", "dmg", "pkg", "deb", "rpm", "appimage", "bat", "cmd", "ps1", "sh", "jar", "ipa") -> App
                ext in setOf("zip", "7z", "rar", "gz", "tgz", "xz", "zst", "bz2", "tar") || m.contains("zip") || m.contains("x-tar") -> Archive
                ext == "pdf" || m == "application/pdf" -> Pdf
                ext in setOf("xls", "xlsx", "ods", "csv", "tsv", "numbers") -> Sheet
                ext in setOf("ppt", "pptx", "odp", "key") -> Slides
                ext in setOf("doc", "docx", "odt", "rtf", "pages", "epub") -> Doc
                ext in setOf("kt", "java", "py", "js", "ts", "rs", "go", "c", "cpp", "h", "swift", "rb", "php", "html", "css", "json", "xml", "yaml", "yml", "toml", "sql") -> Code
                m.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "tiff", "svg", "avif") -> Image
                m.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "webm", "avi", "m4v", "3gp") -> Video
                m.startsWith("audio/") || ext in setOf("mp3", "aac", "m4a", "ogg", "opus", "flac", "wav") -> Audio
                m.startsWith("text/") || ext in setOf("txt", "md", "log") -> Text
                else -> Other
            }
        }
    }
}

/** money lane (#94): words and groupings for the Files screen and the chat's file cards. */
object FileWords {
    /**
     * The one status line on a row: "Sending · 3.3 MB/s · 4 min left", "Paused · 210 MB of 700 MB",
     * "Saved to Downloads/Hop". [where] is where a finished download went.
     */
    fun line(t: FileTransfer, where: String = "Downloads/Hop"): String = when (t.state) {
        FileState.Receiving, FileState.Sending -> listOfNotNull(
            if (t.incoming) "Receiving" else "Sending",
            t.bytesPerSec.takeIf { it > 0 }?.let { FileShare.speed(it) },
            FileShare.eta(t.secondsLeft)?.removePrefix("about ") ?: "${(t.progress * 100).toInt()}%",
        ).joinToString(" · ")
        FileState.Waiting -> if (t.incoming) "Connecting to them…" else "Starting…"
        FileState.Paused -> "Paused · ${FileShare.size(t.done)} of ${FileShare.size(t.size)}"
        FileState.Done -> if (t.incoming) "Saved to $where" else "Sent"
        else -> FileShare.status(t)
    }

    /** "Today", "Yesterday", "Mon 8 Dec", or "8 Dec 2025" in another year. */
    fun day(ts: Long, now: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        fun cal(t: Long) = java.util.Calendar.getInstance(zone).apply { timeInMillis = t }
        val a = cal(ts)
        val b = cal(now)
        val days = run {
            val x = cal(ts).apply { set(java.util.Calendar.HOUR_OF_DAY, 12); set(java.util.Calendar.MINUTE, 0) }
            val y = cal(now).apply { set(java.util.Calendar.HOUR_OF_DAY, 12); set(java.util.Calendar.MINUTE, 0) }
            Math.round((y.timeInMillis - x.timeInMillis) / 86_400_000.0)
        }
        val fmt = { p: String -> java.text.SimpleDateFormat(p, java.util.Locale.UK).apply { timeZone = zone }.format(java.util.Date(ts)) }
        return when {
            days == 0L -> "Today"
            days == 1L -> "Yesterday"
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) -> fmt("EEE d MMM")
            else -> fmt("d MMM yyyy")
        }
    }

    /** How far apart two offers can be and still be one "3 files" card. */
    const val BURST_GAP_MS = 2 * 60_000L

    /**
     * Offers sent together (one person, back to back in the chat, minutes apart) draw as one
     * grouped card. Returns each group of two or more, by its first card's id, oldest first.
     */
    fun bursts(items: List<ChatItem>): Map<String, List<ChatItem>> {
        val out = LinkedHashMap<String, List<ChatItem>>()
        var run = mutableListOf<ChatItem>()
        fun close() {
            if (run.size > 1) out[run.first().id] = run
            run = mutableListOf()
        }
        for (i in items.sortedBy { it.ts }) {
            val isOffer = FileShare.offer(i) != null
            val last = run.lastOrNull()
            if (isOffer && last != null && last.author.feed == i.author.feed && i.ts - last.ts <= BURST_GAP_MS) {
                run.add(i)
            } else {
                close()
                if (isOffer) run.add(i)
            }
        }
        close()
        return out
    }
}
