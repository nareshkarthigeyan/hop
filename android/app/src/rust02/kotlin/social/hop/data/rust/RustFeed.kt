package social.hop.data.rust

import social.hop.data.model.Poll
import social.hop.data.model.Post
import uniffi.hop.HopNode
import uniffi.hop.PostView

/** 0.4 feed features over the bindings: polls. */
internal object RustFeed {
    fun poll(v: PostView): Poll? = v.poll?.let { p ->
        Poll(
            question = p.question,
            options = p.options,
            counts = p.counts.map { it.toInt() },
            totalVotes = p.totalVotes.toInt(),
            closesAt = p.closesAt,
            ended = p.ended,
            myVote = p.myVote?.toInt(),
        )
    }

    fun postPoll(n: HopNode, question: String, options: List<String>, durationSecs: Int): Post =
        n.postPoll(question, options, durationSecs.coerceAtLeast(0).toUInt()).toApp()

    fun votePoll(n: HopNode, postId: String, choice: Int): Post =
        n.votePoll(postId, choice.coerceIn(0, 255).toUByte()).toApp()

    fun setPhotoAlbum(n: HopNode, id: String, album: String?) = n.setPhotoAlbum(id, album)

    fun renamePhotoAlbum(n: HopNode, from: String, to: String) = n.renamePhotoAlbum(from, to)

    fun deletePhotoAlbum(n: HopNode, name: String) = n.deletePhotoAlbum(name)

    fun setDefaultAlbum(n: HopNode, album: String?) = n.setDefaultAlbum(album)

    fun defaultAlbum(n: HopNode, feed: String): String? = n.defaultAlbum(feed)

    fun setProfileGrid(n: HopNode, style: Int) = n.setProfileGrid(style.coerceIn(0, 255).toUByte())

    fun profileGrid(n: HopNode, feed: String): Int? = n.profileGrid(feed)?.toInt()

    fun photoAlbums(n: HopNode, feed: String): List<social.hop.data.model.PhotoAlbum> =
        n.photoAlbums(feed).map { social.hop.data.model.PhotoAlbum(it.name, it.count.toInt()) }

    fun albumPhotos(n: HopNode, feed: String, album: String, limit: Int, beforeTs: Long?): List<Post> =
        n.albumPhotos(feed, album, limit.coerceAtLeast(0).toUInt(), beforeTs).map { it.toApp() }

    fun archivePost(n: HopNode, id: String) = n.archivePost(id)

    fun unarchivePost(n: HopNode, id: String) = n.unarchivePost(id)

    fun archivedPosts(n: HopNode, limit: Int, beforeTs: Long?): List<Post> =
        n.archivedPosts(limit.coerceAtLeast(0).toUInt(), beforeTs).map { it.toApp() }
}
