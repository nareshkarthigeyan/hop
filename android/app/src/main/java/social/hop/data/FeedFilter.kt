package social.hop.data

import social.hop.data.model.Post

/** What Home shows: everything, only posts, or only photos. A choice kept on this phone. */
enum class FeedFilter(val title: String) {
    /** Posts and photos, except photos shared quietly (those stay on the author's profile). */
    Everything("Everything"),
    Posts("Posts"),
    /** Every photo, the quiet ones too. */
    Photos("Photos");

    fun keep(p: Post): Boolean = when (this) {
        Everything -> !(p.isPhoto && p.isQuiet)
        Posts -> !p.isPhoto
        Photos -> p.isPhoto
    }
}
