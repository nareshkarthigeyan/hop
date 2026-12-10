package social.hop.ui

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopException
import social.hop.data.model.ImageInput
import social.hop.ui.profile.albumTitle
import social.hop.ui.profile.cleanAlbumName
import social.hop.ui.profile.isUnnamedAlbum
import social.hop.ui.profile.nextUnnamedAlbum
import social.hop.ui.profile.swipeTarget

class PhotoAlbumTest {
    private val dispatcher = StandardTestDispatcher()
    private fun backend() = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
    private var n = 0
    private fun image() = ImageInput(ByteArray(8) { (n++).toByte() }, ByteArray(8), 10, 10, "image/webp")

    @Test
    fun albumNamesAreTrimmedShortAndOneLine() {
        assertEquals("Art", cleanAlbumName("  Art "))
        assertNull(cleanAlbumName("   "))
        assertNull(cleanAlbumName(""))
        assertNull(cleanAlbumName("x".repeat(31)))
        assertEquals("x".repeat(30), cleanAlbumName("x".repeat(30)))
        assertNull(cleanAlbumName("two\nlines"))
    }

    @Test
    fun anAlbumWithoutANameIsNumberedInsideAndShowsNoName() = runTest(dispatcher) {
        val first = nextUnnamedAlbum(listOf("Art"))
        assertTrue(isUnnamedAlbum(first))
        assertNull(albumTitle(first)) // never shown as "Album 1"
        assertTrue(first.endsWith("Album 1")) // numbered inside (and what an older app shows)
        val second = nextUnnamedAlbum(listOf("Art", first))
        assertTrue(second.endsWith("Album 2"))
        assertTrue(nextUnnamedAlbum(listOf(second)).endsWith("Album 3"))
        // A named album, and one literally called "Album 1", keep their names.
        assertEquals("Art", albumTitle("Art"))
        assertEquals("Album 1", albumTitle("Album 1"))
        assertFalse(isUnnamedAlbum("Album 1"))
        // Typing the invisible mark doesn't make a name that hides itself.
        assertEquals("Album 1", cleanAlbumName(first))
        // It is a valid album label: trimmed, one line, short.
        assertEquals(first, first.trim())
        assertTrue(first.length <= social.hop.data.model.Limits.ALBUM_NAME_MAX)

        val b = backend()
        val me = b.me().feed
        val one = b.postPhoto("one", listOf(image()))
        b.setPhotoAlbum(one.id, first)
        assertEquals(listOf(one.id), b.albumPhotos(me, first, 20, null).map { it.id })
        assertTrue(b.photoAlbums(me).any { it.name == first })
    }

    @Test
    fun anAlbumIsMadeByLabellingPhotosAndCanBeRenamedAndDeleted() = runTest(dispatcher) {
        val b = backend()
        val me = b.me().feed
        val one = b.postPhoto("one", listOf(image()))
        val two = b.postPhoto("two", listOf(image()))
        val three = b.postPhoto("three", listOf(image()))
        b.setPhotoAlbum(one.id, "Art")
        b.setPhotoAlbum(two.id, " Art ")
        b.setPhotoAlbum(three.id, "Photography")

        val mine = b.photoAlbums(me).filter { it.name == "Art" || it.name == "Photography" }
        assertEquals(2, mine.first { it.name == "Art" }.count)
        assertEquals(setOf(one.id, two.id), b.albumPhotos(me, "Art", 20, null).map { it.id }.toSet())
        assertEquals("Art", b.albumPhotos(me, "Art", 20, null).first().album)

        // The album others see first: only one that exists; it follows a rename and goes with a delete.
        assertNull(b.defaultAlbum(me))
        assertTrue(runCatching { b.setDefaultAlbum("Nope") }.isFailure)
        b.setDefaultAlbum("Art")
        assertEquals("Art", b.defaultAlbum(me))

        b.renamePhotoAlbum("Art", "Paintings")
        assertEquals("Paintings", b.defaultAlbum(me))
        assertTrue(b.photoAlbums(me).none { it.name == "Art" })
        assertEquals(2, b.albumPhotos(me, "Paintings", 20, null).size)

        b.deletePhotoAlbum("Paintings")
        assertTrue(b.photoAlbums(me).none { it.name == "Paintings" })
        assertNull(b.defaultAlbum(me))
        // The photos themselves stay on the profile.
        val ids = b.postsBy(me, 50, null).map { it.id }
        assertTrue(one.id in ids && two.id in ids && three.id in ids)

        b.setPhotoAlbum(three.id, null)
        assertNull(b.postsBy(me, 50, null).first { it.id == three.id }.album)
    }

    @Test
    fun onlyOwnPhotosGoInAlbumsAndThereAreAtMostTwelve() = runTest(dispatcher) {
        val b = backend()
        val text = b.post("just words", null, null)
        try {
            b.setPhotoAlbum(text.id, "Art")
            throw AssertionError("a text post can't go in an album")
        } catch (_: HopException) {
        }
        val theirs = b.homeTimeline(20, null).first { !it.author.isMe }
        try {
            b.setPhotoAlbum(theirs.id, "Mine")
            throw AssertionError("someone else's post can't go in my album")
        } catch (_: HopException) {
        }
        val existing = b.photoAlbums(b.me().feed).size
        repeat(12 - existing) { i -> b.setPhotoAlbum(b.postPhoto("p$i", listOf(image())).id, "album $i") }
        val extra = b.postPhoto("extra", listOf(image()))
        try {
            b.setPhotoAlbum(extra.id, "one too many")
            throw AssertionError("a 13th album must be refused")
        } catch (_: HopException) {
        }
        b.setPhotoAlbum(extra.id, "album 0") // an existing album still takes more
        assertFalse(b.photoAlbums(b.me().feed).size > 12)
    }

    @Test
    fun swipingMovesBetweenAllAndTheAlbumsAndStopsAtTheEnds() {
        // 3 pages: All, Art, Travel. A swipe left goes forward.
        assertEquals(1, swipeTarget(0, -200f, 72f, 3))
        assertEquals(2, swipeTarget(1, -200f, 72f, 3))
        assertEquals(1, swipeTarget(2, 200f, 72f, 3))
        assertEquals(0, swipeTarget(1, 200f, 72f, 3))
        // Past either end, or a short drag, stays where it is.
        assertEquals(2, swipeTarget(2, -200f, 72f, 3))
        assertEquals(0, swipeTarget(0, 200f, 72f, 3))
        assertEquals(1, swipeTarget(1, -40f, 72f, 3))
        assertEquals(0, swipeTarget(0, -200f, 72f, 1)) // no albums: nothing to swipe to
    }
}
