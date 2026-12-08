package social.hop.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BrowserPolicyTest {
    @Test
    fun registrableDomains() {
        assertEquals("youtube.com", Sites.registrable("www.youtube.com"))
        assertEquals("youtube.com", Sites.registrable("m.youtube.com"))
        assertEquals("example.com", Sites.registrable("example.com"))
        assertEquals("bbc.co.uk", Sites.registrable("www.news.bbc.co.uk"))
        assertEquals("example.com.au", Sites.registrable("shop.example.com.au"))
        assertEquals("alice.github.io", Sites.registrable("alice.github.io"))
        assertEquals("bucket.s3.amazonaws.com", Sites.registrable("x.bucket.s3.amazonaws.com"))
        assertEquals("192.168.0.1", Sites.registrable("192.168.0.1"))
        assertEquals("example.com", Sites.registrable("EXAMPLE.com."))
    }

    @Test
    fun sameSiteComparison() {
        assertTrue(Sites.sameSite("www.youtube.com", "m.youtube.com"))
        assertTrue(Sites.sameSite("youtu.be", "www.youtube.com"))
        assertTrue(Sites.sameSite("twitter.com", "x.com"))
        assertFalse(Sites.sameSite("alice.github.io", "bob.github.io"))
        assertFalse(Sites.sameSite("bbc.co.uk", "evil.co.uk"))
        assertFalse(Sites.sameSite("example.com", "example.org"))
    }

    @Test
    fun blocklistMatchesHostAndParents() {
        val list = Blocklist.parse("# comment\ndoubleclick.net\n  taboola.com  # trailing\n\nads.example.org\n")
        assertEquals(3, list.size)
        assertTrue(list.blocks("doubleclick.net"))
        assertTrue(list.blocks("securepubads.g.doubleclick.net"))
        assertTrue(list.blocks("CDN.Taboola.com."))
        assertTrue(list.blocks("x.ads.example.org"))
        assertFalse(list.blocks("example.org"))
        assertFalse(list.blocks("notdoubleclick.net"))
        assertFalse(list.blocks("doubleclick.net.example.com"))
        assertFalse(list.blocks(null))
    }

    @Test
    fun bundledBlocklistLoads() {
        val file = listOf("src/main/assets/browser/blocklist.txt", "app/src/main/assets/browser/blocklist.txt").map(::File).first { it.exists() }
        val list = Blocklist.parse(file.readText())
        assertTrue(list.size > 300)
        listOf("doubleclick.net", "googlesyndication.com", "adservice.google.com", "connect.facebook.net", "outbrain.com", "criteo.com", "widgets.outbrain.com")
            .forEach { assertTrue(it, list.blocks(it)) }
        listOf("youtube.com", "wikipedia.org", "google.com", "facebook.com", "github.com").forEach { assertFalse(it, list.blocks(it)) }
    }

    @Test
    fun schemes() {
        assertEquals(SchemeVerdict.Load, Schemes.verdict("https://example.com"))
        assertEquals(SchemeVerdict.Load, Schemes.verdict("HTTP://example.com"))
        assertEquals(SchemeVerdict.Load, Schemes.verdict("about:blank"))
        listOf(
            "intent://scan/#Intent;scheme=zxing;package=com.x;end", "market://details?id=x", "tel:+123", "sms:123",
            "mailto:a@b.c", "javascript:alert(1)", "file:///sdcard/x", "content://x/y", "data:text/html,hi",
            "myapp://open", "about:config", "nohost",
        ).forEach { assertEquals(it, SchemeVerdict.Blocked, Schemes.verdict(it)) }
        assertEquals("phone", Schemes.describe("tel:1"))
        assertEquals("email", Schemes.describe("mailto:a@b"))
        assertEquals("app", Schemes.describe("intent://x"))
    }

    @Test
    fun redirectNotices() {
        assertNull(RedirectNotice.message("https://www.youtube.com/watch?v=x", "https://m.youtube.com/watch?v=x"))
        assertNull(RedirectNotice.message("https://youtu.be/abc", "https://www.youtube.com/watch?v=abc"))
        assertNull(RedirectNotice.message("https://example.com/a", "https://login.example.com/b"))
        assertEquals(
            "Heads up: this link took you to evil.example, not bank.com. Check the address before you sign in or share anything.",
            RedirectNotice.message("https://bank.com/", "https://www.evil.example/login"),
        )
        assertEquals("This short link opened nytimes.com.", RedirectNotice.message("https://t.co/abc", "https://www.nytimes.com/x"))
        assertEquals("This short link opened example.com.", RedirectNotice.message("https://bit.ly/x", "https://example.com/"))
        assertNull(RedirectNotice.message("not a url", "https://example.com"))
    }

    @Test
    fun redirectChainsAreCapped() {
        val chain = RedirectChain(max = 5, quietMs = 4_000)
        var t = 0L
        assertFalse(chain.record(userTapped = true, now = t))
        repeat(5) { assertFalse(chain.record(userTapped = false, now = ++t)) }
        assertTrue(chain.record(userTapped = false, now = ++t))
        // A tap starts over.
        assertFalse(chain.record(userTapped = true, now = ++t))
        assertFalse(chain.record(userTapped = false, now = ++t))
        // So does a quiet spell.
        val c2 = RedirectChain(max = 1, quietMs = 100)
        assertFalse(c2.record(false, 0))
        assertTrue(c2.record(false, 50))
        assertFalse(c2.record(false, 500))
    }
}
