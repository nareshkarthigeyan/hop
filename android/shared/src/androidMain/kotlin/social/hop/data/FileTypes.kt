package social.hop.data

/**
 * money lane (#94): what a file really is, from its first bytes (its "magic"), not its name. The
 * receiver sees this before accepting, and a mismatch is flagged: a ".jpg" that is really an
 * Android app is the classic trick.
 */
object FileTypes {
    /** How risky a kind of file is to open. */
    enum class Risk { Normal, Risky }

    /** A detected kind: a short label ("PDF document"), its usual extensions, and its risk. */
    data class Kind(val label: String, val extensions: Set<String>, val risk: Risk = Risk.Normal, val mime: String = "application/octet-stream")

    val APK = Kind("Android app (APK)", setOf("apk", "apks", "xapk", "aab"), Risk.Risky, "application/vnd.android.package-archive")
    val ZIP = Kind("ZIP archive", setOf("zip"), Risk.Risky, "application/zip")
    val OFFICE = Kind("Office document", setOf("docx", "xlsx", "pptx", "docm", "xlsm", "pptm", "odt", "ods", "odp"), Risk.Normal, "application/zip")
    val OFFICE_MACROS = Kind("Office document with macros", setOf("docm", "xlsm", "pptm"), Risk.Risky, "application/zip")
    val OLE = Kind("Old Office document", setOf("doc", "xls", "ppt", "msi"), Risk.Risky, "application/x-ole-storage")
    val EXE = Kind("Windows program", setOf("exe", "dll", "scr", "com", "sys"), Risk.Risky, "application/vnd.microsoft.portable-executable")
    val ELF = Kind("Linux program", setOf("so", "bin", "elf", ""), Risk.Risky, "application/x-elf")
    val MACHO = Kind("Mac program", setOf("dylib", "app", ""), Risk.Risky, "application/x-mach-binary")
    val DEX = Kind("Android code (DEX)", setOf("dex"), Risk.Risky)
    val SCRIPT = Kind("Script", setOf("sh", "bash", "py", "pl", "rb", "js", "bat", "cmd", "ps1", "vbs", "command"), Risk.Risky, "text/x-script")
    val RAR = Kind("RAR archive", setOf("rar"), Risk.Risky, "application/vnd.rar")
    val SEVENZ = Kind("7-Zip archive", setOf("7z"), Risk.Risky, "application/x-7z-compressed")
    val GZIP = Kind("Compressed file (gzip)", setOf("gz", "tgz"), Risk.Risky, "application/gzip")
    val PDF = Kind("PDF document", setOf("pdf"), mime = "application/pdf")
    val JPEG = Kind("JPEG photo", setOf("jpg", "jpeg", "jfif"), mime = "image/jpeg")
    val PNG = Kind("PNG image", setOf("png"), mime = "image/png")
    val GIF = Kind("GIF image", setOf("gif"), mime = "image/gif")
    val WEBP = Kind("WebP image", setOf("webp"), mime = "image/webp")
    val HEIC = Kind("HEIC photo", setOf("heic", "heif", "avif"), mime = "image/heic")
    val MP4 = Kind("Video or audio (MP4)", setOf("mp4", "m4v", "mov", "m4a", "3gp"), mime = "video/mp4")
    val MP3 = Kind("MP3 audio", setOf("mp3"), mime = "audio/mpeg")
    val OGG = Kind("Ogg audio", setOf("ogg", "opus", "oga"), mime = "audio/ogg")
    val WAV = Kind("WAV audio", setOf("wav"), mime = "audio/wav")
    val MKV = Kind("Video (Matroska/WebM)", setOf("mkv", "webm"), mime = "video/x-matroska")
    val TEXT = Kind("Text", setOf("txt", "md", "csv", "json", "xml", "html", "htm", "log", "srt", "vcf", "ics"), mime = "text/plain")

    /** Extensions that are risky whatever is inside (they run or install something). */
    private val riskyExtensions = setOf(
        "apk", "apks", "xapk", "aab", "exe", "dll", "scr", "com", "msi", "bat", "cmd", "ps1", "vbs", "js", "jar",
        "sh", "bash", "py", "pl", "rb", "command", "app", "dmg", "pkg", "deb", "rpm", "zip", "rar", "7z", "gz", "tgz",
        "tar", "xz", "bz2", "zst", "docm", "xlsm", "pptm", "iso", "img", "dex", "so", "lnk", "reg", "hta",
    )

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase().takeIf { '.' in name && it.length <= 8 } ?: ""

    private fun startsWith(b: ByteArray, vararg sig: Int, at: Int = 0): Boolean =
        b.size >= at + sig.size && sig.indices.all { (b[at + it].toInt() and 0xFF) == sig[it] }

    private fun containsAscii(b: ByteArray, s: String): Boolean {
        val needle = s.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..b.size - needle.size) {
            for (j in needle.indices) if (b[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    /** What [head] (the first bytes of a file) is. Null when nothing matches (unknown binary). */
    fun detect(head: ByteArray, name: String = ""): Kind? {
        val ext = extension(name)
        return when {
            startsWith(head, 0x50, 0x4B, 0x03, 0x04) || startsWith(head, 0x50, 0x4B, 0x05, 0x06) -> when {
                containsAscii(head, "AndroidManifest.xml") || containsAscii(head, "classes.dex") || containsAscii(head, "META-INF/MANIFEST") && ext in APK.extensions -> APK
                containsAscii(head, "vbaProject.bin") -> OFFICE_MACROS
                containsAscii(head, "[Content_Types].xml") || containsAscii(head, "word/") || containsAscii(head, "xl/") || containsAscii(head, "ppt/") || containsAscii(head, "mimetypeapplication/vnd.oasis") -> if (ext in OFFICE_MACROS.extensions) OFFICE_MACROS else OFFICE
                ext in APK.extensions -> APK
                else -> ZIP
            }
            startsWith(head, 0x25, 0x50, 0x44, 0x46) -> PDF
            startsWith(head, 0xFF, 0xD8, 0xFF) -> JPEG
            startsWith(head, 0x89, 0x50, 0x4E, 0x47) -> PNG
            startsWith(head, 0x47, 0x49, 0x46, 0x38) -> GIF
            startsWith(head, 0x52, 0x49, 0x46, 0x46) && startsWith(head, 0x57, 0x45, 0x42, 0x50, at = 8) -> WEBP
            startsWith(head, 0x52, 0x49, 0x46, 0x46) && startsWith(head, 0x57, 0x41, 0x56, 0x45, at = 8) -> WAV
            startsWith(head, 0x66, 0x74, 0x79, 0x70, at = 4) -> {
                val brand = String(head.copyOfRange(8, minOf(12, head.size)), Charsets.US_ASCII)
                if (brand.startsWith("hei") || brand.startsWith("mif") || brand.startsWith("avi")) HEIC else MP4
            }
            startsWith(head, 0x49, 0x44, 0x33) || startsWith(head, 0xFF, 0xFB) || startsWith(head, 0xFF, 0xF3) -> MP3
            startsWith(head, 0x4F, 0x67, 0x67, 0x53) -> OGG
            startsWith(head, 0x1A, 0x45, 0xDF, 0xA3) -> MKV
            startsWith(head, 0x4D, 0x5A) -> EXE
            startsWith(head, 0x7F, 0x45, 0x4C, 0x46) -> ELF
            startsWith(head, 0xCF, 0xFA, 0xED, 0xFE) || startsWith(head, 0xFE, 0xED, 0xFA, 0xCF) || startsWith(head, 0xCA, 0xFE, 0xBA, 0xBE) -> MACHO
            startsWith(head, 0x64, 0x65, 0x78, 0x0A) -> DEX
            startsWith(head, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> OLE
            startsWith(head, 0x52, 0x61, 0x72, 0x21) -> RAR
            startsWith(head, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> SEVENZ
            startsWith(head, 0x1F, 0x8B) -> GZIP
            startsWith(head, 0x23, 0x21) -> SCRIPT // "#!"
            looksLikeText(head) -> if (ext in SCRIPT.extensions) SCRIPT else TEXT
            else -> null
        }
    }

    private fun looksLikeText(b: ByteArray): Boolean {
        if (b.isEmpty()) return false
        val sample = b.take(1024)
        val bad = sample.count { val v = it.toInt() and 0xFF; v < 0x09 || (v in 0x0E..0x1F) }
        return bad == 0
    }

    /** What the receiver is told before accepting. */
    data class Verdict(
        /** "PDF document", or the name's own type when the contents couldn't be checked. */
        val label: String,
        /** Runs code or installs something: the stronger warning. */
        val risky: Boolean,
        /** The name says one thing and the contents another (".jpg" that's an APK). */
        val mismatch: Boolean,
        /** The contents were read. */
        val checked: Boolean,
    )

    /** The verdict for a file called [name] whose first bytes are [head] (null: not read yet). */
    fun verdict(name: String, head: ByteArray?): Verdict {
        val ext = extension(name)
        val byName = riskyExtensions.contains(ext)
        if (head == null) return Verdict(labelFor(ext), byName, mismatch = false, checked = false)
        val kind = detect(head, name)
        if (kind == null) {
            return Verdict(if (ext.isEmpty()) "Unknown file" else labelFor(ext), byName, mismatch = false, checked = true)
        }
        // Office files are zips, HEIC/AVIF and MP4 share a box format, and text has many names.
        val compatible = ext in kind.extensions ||
            (kind == ZIP && ext in setOf("jar", "epub", "kmz", "cbz", "ipa", "xpi", "crx", "whl", "nupkg")) ||
            (kind == OFFICE && ext in OFFICE.extensions) ||
            (kind == MP4 && ext in setOf("mp4", "m4v", "mov", "m4a", "3gp", "aac")) ||
            (kind == TEXT && ext !in setOf("jpg", "jpeg", "png", "gif", "webp", "pdf", "mp4", "mp3", "apk", "exe", "zip")) ||
            (kind == SCRIPT && ext in SCRIPT.extensions)
        return Verdict(kind.label, kind.risk == Risk.Risky || byName, mismatch = !compatible && ext.isNotEmpty(), checked = true)
    }

    private fun labelFor(ext: String): String = when (ext) {
        "" -> "File"
        "jpg", "jpeg" -> "JPEG photo"
        "pdf" -> "PDF document"
        "apk" -> "Android app (APK)"
        else -> ext.uppercase() + " file"
    }
}
