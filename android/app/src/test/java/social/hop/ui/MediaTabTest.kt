package social.hop.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.PhotoGridStyle
import social.hop.data.model.PostImage
import social.hop.media.ImageStore
import social.hop.ui.profile.AlbumChoice
import social.hop.ui.profile.GridSync
import social.hop.ui.profile.isProfilePost
import social.hop.ui.profile.loadArchivePage
import social.hop.ui.profile.loadMediaPage
import social.hop.ui.profile.mediaFeedStart

class MediaTabTest {
    private val maya = TestData.person("maya")
    private val kenji = TestData.person("kenji")
    private fun img(n: Int) = PostImage("h$n", 100, 100, ByteArray(0), true)

    @Test
    fun mediaListsAllMediaNewestFirst() = runTest {
        // #40, #117: a text post with two pictures, a media-flow post and a quiet photo are all media.
        val all = listOf(
            TestData.post("photo", maya, 60).copy(images = listOf(img(1)), isPhoto = true),
            TestData.post("quiet", maya, 55).copy(images = listOf(img(5)), isPhoto = true, isQuiet = true),
            TestData.post("text", maya, 40),
            TestData.post("pictured", maya, 30).copy(images = listOf(img(2), img(6))),
            TestData.post("repost", kenji, 20).copy(images = listOf(img(3)), isPhoto = true, repostedBy = maya),
            TestData.post("gone", maya, 10).copy(images = listOf(img(4)), text = null, isPhoto = true),
        )
        val page = loadMediaPage(maya.feed, 20, null) { limit, before -> all.filter { before == null || it.cursorTs < before }.take(limit) }
        // In time order, newest first; not a repost, not a deleted post, not a post without pictures.
        assertEquals(listOf("photo", "quiet", "pictured"), page.map { it.id })
        // Posts is unchanged: everything but what was shared with the media flow (pictured posts show in both).
        assertEquals(listOf("quiet", "text", "pictured"), all.filter { it.repostedBy == null && !it.deleted && it.isProfilePost() }.map { it.id })
    }

    @Test
    fun theArchiveStillListsAnythingWithPictures() = runTest {
        val all = listOf(
            TestData.post("photo", maya, 50).copy(images = listOf(img(1)), isPhoto = true, isQuiet = true),
            TestData.post("pictured", maya, 30).copy(images = listOf(img(2))),
            TestData.post("text", maya, 20),
        )
        val page = loadArchivePage(maya.feed, 20, null) { limit, before -> all.filter { before == null || it.cursorTs < before }.take(limit) }
        assertEquals(listOf("photo", "pictured"), page.map { it.id })
    }

    @Test
    fun aTappedTileOpensTheFeedAtThatTile() {
        val items = listOf("a", "b", "c").mapIndexed { i, id -> TestData.post(id, maya, 10L - i).copy(images = listOf(img(i)), isPhoto = true) }
        assertEquals(1, mediaFeedStart(items, "b"))
        assertEquals(2, mediaFeedStart(items, items[2].rowKey))
        // Gone in the meantime (deleted, archived): the top of the feed.
        assertEquals(0, mediaFeedStart(items, "zz"))
    }

    @Test
    fun aVisitorFollowsTheOwnersDefaultAlbumUntilTheyPickOne() {
        // Not known yet, then known: applied as soon as it is.
        assertNull(AlbumChoice.next(null, listOf("Art"), default = null, applied = null, followDefault = true))
        assertEquals("Art", AlbumChoice.next(null, listOf("Art"), default = "Art", applied = null, followDefault = true))
        // The owner changes it: the page follows.
        assertEquals("Travel", AlbumChoice.next("Art", listOf("Art", "Travel"), default = "Travel", applied = "Art", followDefault = true))
        assertNull(AlbumChoice.next("Art", listOf("Art"), default = null, applied = "Art", followDefault = true))
        // The viewer picked a page: it stays.
        assertEquals("Art", AlbumChoice.next("Art", listOf("Art", "Travel"), default = "Travel", applied = "Art", followDefault = false))
        // A failed read (null list) drops nothing.
        assertEquals("Art", AlbumChoice.next("Art", null, default = null, applied = null, followDefault = false))
        // An album that is gone falls back to All.
        assertNull(AlbumChoice.next("Gone", listOf("Art"), default = null, applied = null, followDefault = false))
        // The owner never follows a default: their own choice of page stands.
        assertEquals("Art", AlbumChoice.next("Art", listOf("Art"), default = null, applied = null, followDefault = false))
    }

    @Test
    fun gridLayoutsHaveFixedWireCodes() {
        assertEquals(listOf(0, 1, 2, 3), PhotoGridStyle.entries.map { it.code })
        for (s in PhotoGridStyle.entries) assertEquals(s, PhotoGridStyle.fromCode(s.code))
        assertEquals(PhotoGridStyle.Portrait, PhotoGridStyle.fromCode(null))
        assertEquals(PhotoGridStyle.Portrait, PhotoGridStyle.fromCode(42)) // from a newer app
    }

    @Test
    fun myLayoutIsPublishedOnlyWhenOthersWouldSeeSomethingElse() {
        assertFalse(GridSync.needsPublish(null, PhotoGridStyle.Portrait)) // the default needs no message
        assertTrue(GridSync.needsPublish(null, PhotoGridStyle.Large))
        assertTrue(GridSync.needsPublish(PhotoGridStyle.Square.code, PhotoGridStyle.Large))
        assertFalse(GridSync.needsPublish(PhotoGridStyle.Large.code, PhotoGridStyle.Large))
        assertFalse(GridSync.needsPublish(42, PhotoGridStyle.Large)) // a newer app's choice is left alone
    }

    @Test
    fun imageReadsRetryWithBackOff() {
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0 until ImageStore.MAX_ATTEMPTS).map(ImageStore::retryDelayMs))
    }
}
