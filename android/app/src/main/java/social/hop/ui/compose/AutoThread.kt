package social.hop.ui.compose

import social.hop.data.hopLength

/**
 * Auto-threading in the composer: text past a post's limit flows into the next post of the
 * thread, broken at a space (or a line) rather than mid-word where it can be.
 */
object AutoThread {
    /** [text] cut to fit [limit] (in characters, as Hop counts them), and the rest. */
    fun split(text: String, limit: Int): Pair<String, String> {
        if (text.hopLength() <= limit) return text to ""
        val hard = text.offsetByCodePoints(0, limit)
        val head = text.substring(0, hard)
        // Prefer the last line break, then the last space, in the second half of the post.
        val cut = listOf(head.lastIndexOf('\n'), head.lastIndexOf(' '))
            .firstOrNull { it > head.length / 2 }
            ?: hard
        return text.substring(0, cut).trimEnd() to text.substring(cut).trimStart()
    }

    /**
     * Makes every part fit, pushing overflow into the next part (or a new one at the end).
     * Returns the parts and the index of the first part that received overflow from part [edited]
     * (where the caret should go), or null when nothing moved out of it.
     */
    fun flow(parts: List<String>, limit: Int, edited: Int): Pair<List<String>, Int?> {
        val out = parts.toMutableList()
        var moved: Int? = null
        var i = 0
        while (i < out.size) {
            val (fit, rest) = split(out[i], limit)
            if (rest.isNotEmpty()) {
                out[i] = fit
                if (i + 1 < out.size) {
                    out[i + 1] = when { out[i + 1].isBlank() -> rest; rest.last().isWhitespace() -> rest + out[i + 1]; else -> "$rest ${out[i + 1]}" }
                } else {
                    out += rest
                }
                if (i == edited) moved = i + 1
            }
            i++
        }
        return out to moved
    }
}
