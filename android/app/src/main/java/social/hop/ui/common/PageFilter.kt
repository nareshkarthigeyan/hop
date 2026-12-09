package social.hop.ui.common

import social.hop.data.model.Post

private const val SCAN_SIZE = 40
private const val MAX_SCANS = 250

/**
 * One page of the posts [keep] accepts, newest first, taken from a timeline that
 * mixes kinds. Scans on until it has [limit] posts or the timeline ends, so a
 * result shorter than [limit] means the end, which is what [PostPager] assumes.
 * The scan is bounded (10,000 posts) only as a backstop: stopping earlier would look like the end
 * of the list to the pager, hiding older photos behind a run of text posts.
 */
suspend fun loadFiltered(
    limit: Int,
    beforeTs: Long?,
    fetch: suspend (limit: Int, beforeTs: Long?) -> List<Post>,
    keep: (Post) -> Boolean,
): List<Post> {
    val out = ArrayList<Post>()
    var cursor = beforeTs
    repeat(MAX_SCANS) {
        val page = fetch(SCAN_SIZE, cursor)
        out += page.filter(keep)
        if (page.size < SCAN_SIZE || out.size >= limit) return out.take(limit)
        cursor = page.minOf { it.cursorTs }
    }
    return out.take(limit)
}
