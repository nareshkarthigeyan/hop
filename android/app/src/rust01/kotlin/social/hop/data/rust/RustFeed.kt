package social.hop.data.rust

import social.hop.data.model.HopException
import social.hop.data.model.Post
import uniffi.hop.HopNode

/** Bindings older than 0.4: polls report that the core is too old. The real mapping is in src/rust02. */
internal object RustFeed {
    fun postPoll(n: HopNode, question: String, options: List<String>, durationSecs: Int): Post =
        throw HopException.Unavailable("Polls need Hop core 0.4.")

    fun votePoll(n: HopNode, postId: String, choice: Int): Post =
        throw HopException.Unavailable("Polls need Hop core 0.4.")

    fun setPhotoAlbum(n: HopNode, id: String, album: String?): Unit = throw HopException.Unavailable("Albums need a newer Hop core.")

    fun renamePhotoAlbum(n: HopNode, from: String, to: String): Unit = throw HopException.Unavailable("Albums need a newer Hop core.")

    fun deletePhotoAlbum(n: HopNode, name: String): Unit = throw HopException.Unavailable("Albums need a newer Hop core.")

    fun setDefaultAlbum(n: HopNode, album: String?): Unit = throw HopException.Unavailable("Albums need a newer Hop core.")

    fun defaultAlbum(n: HopNode, feed: String): String? = null

    fun setProfileGrid(n: HopNode, style: Int) = Unit

    fun profileGrid(n: HopNode, feed: String): Int? = null

    fun photoAlbums(n: HopNode, feed: String): List<social.hop.data.model.PhotoAlbum> = emptyList()

    fun albumPhotos(n: HopNode, feed: String, album: String, limit: Int, beforeTs: Long?): List<Post> = emptyList()

    fun archivePost(n: HopNode, id: String): Unit = throw HopException.Unavailable("Archiving needs a newer Hop core.")

    fun unarchivePost(n: HopNode, id: String): Unit = throw HopException.Unavailable("Archiving needs a newer Hop core.")

    fun archivedPosts(n: HopNode, limit: Int, beforeTs: Long?): List<Post> = emptyList()
}
