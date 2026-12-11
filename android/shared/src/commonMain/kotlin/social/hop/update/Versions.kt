package social.hop.update

/** A semantic version, `v0.2.1` or `0.2.1-beta.2`. Pure, unit-tested. */
data class Version(val major: Int, val minor: Int, val patch: Int, val pre: List<String> = emptyList()) : Comparable<Version> {

    override fun compareTo(other: Version): Int {
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }).let { if (it != 0) return it }
        // A release outranks its pre-releases: 1.0.0 > 1.0.0-rc.1.
        if (pre.isEmpty() && other.pre.isEmpty()) return 0
        if (pre.isEmpty()) return 1
        if (other.pre.isEmpty()) return -1
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val a = pre[i]
            val b = other.pre[i]
            val an = a.toIntOrNull()
            val bn = b.toIntOrNull()
            val c = when {
                an != null && bn != null -> an.compareTo(bn)
                an != null -> -1
                bn != null -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return pre.size.compareTo(other.pre.size)
    }

    override fun toString(): String = "$major.$minor.$patch" + if (pre.isEmpty()) "" else "-" + pre.joinToString(".")

    companion object {
        private val pattern = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

        fun parse(text: String): Version? {
            val m = pattern.matchEntire(text.trim()) ?: return null
            return Version(
                m.groupValues[1].toInt(),
                m.groupValues[2].ifEmpty { "0" }.toInt(),
                m.groupValues[3].ifEmpty { "0" }.toInt(),
                m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList(),
            )
        }

        /** True when [tag] names a newer version than [current]. Unparseable tags are never newer. */
        fun isNewer(tag: String, current: String): Boolean {
            val t = parse(tag) ?: return false
            val c = parse(current) ?: return true
            return t > c
        }
    }
}

/** Reads a `SHA256SUMS` file: `<64 hex>  <name>` (or `*<name>` for binary mode) per line. */
object Checksums {
    private val line = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")

    fun parse(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .mapNotNull { line.matchEntire(it) }
        .associate { it.groupValues[2].substringAfterLast('/') to it.groupValues[1].lowercase() }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/** Release notes are Markdown; Hop shows them as plain blocks. */
sealed interface NoteBlock {
    data class Heading(val text: String) : NoteBlock
    data class Bullet(val text: String) : NoteBlock
    data class Paragraph(val text: String) : NoteBlock
}

object ReleaseNotes {
    fun parse(markdown: String, maxBlocks: Int = 12): List<NoteBlock> {
        val out = ArrayList<NoteBlock>()
        val para = StringBuilder()
        fun flush() {
            if (para.isNotBlank()) out += NoteBlock.Paragraph(inline(para.toString().trim()))
            para.clear()
        }
        for (raw in markdown.replace("\r\n", "\n").lines()) {
            val l = raw.trim()
            when {
                l.isEmpty() -> flush()
                l.startsWith("#") -> { flush(); out += NoteBlock.Heading(inline(l.trimStart('#').trim())) }
                l.startsWith("- ") || l.startsWith("* ") || l.startsWith("+ ") -> { flush(); out += NoteBlock.Bullet(inline(l.drop(2).trim())) }
                l.startsWith("---") || l.startsWith("```") -> flush()
                else -> { if (para.isNotEmpty()) para.append(' '); para.append(l) }
            }
        }
        flush()
        return out.take(maxBlocks)
    }

    /** Strips emphasis, code ticks and links down to their text. */
    fun inline(s: String): String = s
        .replace(Regex("""!\[[^\]]*]\([^)]*\)"""), "")
        .replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1")
        .replace(Regex("""(\*\*|__)(.+?)\1"""), "$2")
        .replace(Regex("""(?<![\w*])([*_])(?!\s)(.+?)(?<!\s)\1(?![\w*])"""), "$2")
        .replace("`", "")
        .trim()
}
