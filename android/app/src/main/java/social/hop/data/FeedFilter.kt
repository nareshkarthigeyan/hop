package social.hop.data

import social.hop.data.model.Post

/** What Home shows: everything, only posts, or only media. A choice kept on this phone (by name: never rename). */
enum class FeedFilter(val title: String) {
    /** Posts and photos, except photos shared quietly (those stay on the author's profile). */
    Everything("Everything"),
    Posts("Posts"),
    /** Media: every photo, the quiet ones too, and posts with pictures attached. */
    Photos("Media");

    fun keep(p: Post): Boolean = when (this) {
        Everything -> !(p.isPhoto && p.isQuiet)
        Posts -> !p.isPhoto
        Photos -> p.isPhoto || (p.images.isNotEmpty() && p.text != null)
    }
}
