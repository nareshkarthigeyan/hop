package social.hop.data

import social.hop.data.model.Post

/** What Home shows: everything, only posts, or only media. A choice kept on this phone (by name: never rename). */
enum class FeedFilter(val title: String) {
    /** Posts and photos. */
    Everything("Everything"),
    Posts("Posts"),
    /** Media: photos and posts with pictures attached. */
    Photos("Media");

    /** Photos shared quietly are never in a feed, whatever the filter: they live on the author's profile (#117). */
    fun keep(p: Post): Boolean = !(p.isPhoto && p.isQuiet) && when (this) {
        Everything -> true
        Posts -> !p.isPhoto
        Photos -> p.isPhoto || (p.images.isNotEmpty() && p.text != null)
    }
}
