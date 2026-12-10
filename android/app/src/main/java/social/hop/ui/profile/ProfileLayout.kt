package social.hop.ui.profile

import social.hop.data.PhotoGridStyle

/**
 * How a profile's owner wants others to see it: the media grid layout, whether Media comes before Posts, and
 * whether the Likes and Replies tabs are hidden from visitors.
 *
 * All three travel in the one published grid code (the core's `ProfileGrid { style: u8 }`, kept per author, latest
 * wins), so no new message kind is needed: the low four bits are the [PhotoGridStyle] code, and two higher bits are
 * the flags. A layout with neither flag set publishes exactly the old codes (0 to 3). An older app reading a code
 * with a flag set doesn't know it and shows its default grid (Portrait), and ignores the flags; it never misreads
 * them as another layout.
 */
data class ProfileLayout(
    val grid: PhotoGridStyle = PhotoGridStyle.DEFAULT,
    val mediaFirst: Boolean = false,
    val hideActivity: Boolean = false,
) {
    /** The code to publish. */
    val code: Int get() = grid.code or (if (mediaFirst) MEDIA_FIRST else 0) or (if (hideActivity) HIDE_ACTIVITY else 0)

    /**
     * The profile's tabs in the order shown, as [ProfileTabs] indices. Media first if the owner chose it; Replies and
     * Likes left out for visitors if the owner hid them. The owner ([isOwner]) always has all four.
     */
    fun tabs(isOwner: Boolean): List<Int> {
        val first = if (mediaFirst) listOf(ProfileTabs.MEDIA, ProfileTabs.POSTS) else listOf(ProfileTabs.POSTS, ProfileTabs.MEDIA)
        return if (hideActivity && !isOwner) first else first + listOf(ProfileTabs.REPLIES, ProfileTabs.LIKES)
    }

    companion object {
        const val STYLE_MASK = 0x0F
        const val MEDIA_FIRST = 0x10
        const val HIDE_ACTIVITY = 0x20

        /** The layout for a published [code]; none gives the defaults, an unknown grid code the default grid. */
        fun fromCode(code: Int?): ProfileLayout {
            if (code == null) return ProfileLayout()
            return ProfileLayout(
                grid = PhotoGridStyle.fromCode(code and STYLE_MASK),
                mediaFirst = code and MEDIA_FIRST != 0,
                hideActivity = code and HIDE_ACTIVITY != 0,
            )
        }

        /** [published] with its grid replaced by [grid], every other bit (the flags, and any a newer app set) kept. */
        fun withGrid(published: Int?, grid: PhotoGridStyle): Int = ((published ?: 0) and STYLE_MASK.inv()) or grid.code

        /** [published] (or, if nothing was, [grid] alone) with [flag] turned [on] or off, every other bit kept. */
        fun withFlag(published: Int?, grid: PhotoGridStyle, flag: Int, on: Boolean): Int {
            val base = published ?: grid.code
            return if (on) base or flag else base and flag.inv()
        }
    }
}

/** The profile's tabs, by the index of their list in [ProfileViewModel.pagers]. */
object ProfileTabs {
    const val POSTS = 0
    const val MEDIA = 1
    const val REPLIES = 2
    const val LIKES = 3
    val TITLES = listOf("Posts", "Media", "Replies", "Likes")

    /** The tab shown: the one the viewer picked ([picked]) while it is still there, else the first of [visible]. */
    fun shown(picked: Int?, visible: List<Int>): Int = picked?.takeIf { it in visible } ?: visible.first()
}
