package social.hop.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeTest {
    private val id = "jNQXAC9IVRw"

    @Test
    fun readsEveryUrlForm() {
        listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://youtube.com/watch?v=$id&list=PL123",
            "https://youtube.com/watch?feature=share&v=$id",
            "http://m.youtube.com/watch?v=$id",
            "https://music.youtube.com/watch?v=$id",
            "https://youtu.be/$id",
            "https://youtu.be/$id?si=abc",
            "https://www.youtube.com/shorts/$id",
            "https://youtube.com/shorts/$id?feature=share",
            "https://www.youtube.com/embed/$id",
            "https://www.youtube-nocookie.com/embed/$id",
            "https://www.youtube.com/live/$id",
            "https://www.youtube.com/v/$id",
        ).forEach { assertEquals(it, id, YouTube.id(it)) }
    }

    @Test
    fun readsStartTimes() {
        assertEquals(id to 90, YouTube.parse("https://youtu.be/$id?t=90"))
        assertEquals(id to 90, YouTube.parse("https://www.youtube.com/watch?v=$id&t=1m30s"))
        assertEquals(id to 3723, YouTube.parse("https://www.youtube.com/watch?v=$id&t=1h2m3s"))
        assertEquals(id to 0, YouTube.parse("https://www.youtube.com/watch?v=$id&t=nonsense"))
    }

    @Test
    fun rejectsOtherLinks() {
        assertNull(YouTube.id("https://www.youtube.com/"))
        assertNull(YouTube.id("https://www.youtube.com/@channel"))
        assertNull(YouTube.id("https://www.youtube.com/watch?v=short"))
        assertNull(YouTube.id("https://www.youtube.com/watch?v=$id\"><script>"))
        assertNull(YouTube.id("https://notyoutube.com/watch?v=$id"))
        assertNull(YouTube.id("https://youtube.com.evil.example/watch?v=$id"))
        assertNull(YouTube.id("javascript:alert(1)"))
    }

    @Test
    fun buildsPrivacyEnhancedUrls() {
        assertTrue(YouTube.embed(id).startsWith("https://www.youtube-nocookie.com/embed/$id?"))
        assertTrue(YouTube.embed(id, 30).endsWith("&start=30"))
        assertEquals("https://img.youtube.com/vi/$id/hqdefault.jpg", YouTube.thumbnail(id))
    }

    @Test
    fun linkKinds() {
        assertTrue(LinkKind.of("https://youtu.be/$id") is LinkKind.YouTubeVideo)
        assertTrue(LinkKind.of("https://example.com/cat.JPG") is LinkKind.Image)
        assertTrue(LinkKind.of("https://example.com/cat.webp?w=200") is LinkKind.Image)
        assertTrue(LinkKind.of("https://example.com/a.gif") is LinkKind.Image)
        assertTrue(LinkKind.of("https://example.com/jpg") is LinkKind.Page)
        assertTrue(LinkKind.of("https://example.com/") is LinkKind.Page)
    }
}
