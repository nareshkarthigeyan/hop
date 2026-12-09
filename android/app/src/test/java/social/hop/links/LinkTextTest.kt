package social.hop.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkTextTest {
    private fun urls(text: String) = LinkText.urls(text).map { it.url }
    private fun raw(text: String) = LinkText.urls(text).map { text.substring(it.range) }

    @Test
    fun findsLinksInText() {
        assertEquals(listOf("https://example.com/a?b=1#c"), urls("see https://example.com/a?b=1#c now"))
        assertEquals(listOf("http://example.com"), urls("http://example.com"))
        assertEquals(listOf("https://a.com", "https://b.org/x"), urls("https://a.com and https://b.org/x"))
    }

    @Test
    fun wwwLinksGainHttps() {
        assertEquals(listOf("https://www.example.com/page"), urls("go to www.example.com/page"))
    }

    @Test
    fun leavesOutTrailingPunctuation() {
        assertEquals(listOf("https://example.com"), raw("Look: https://example.com."))
        assertEquals(listOf("https://example.com/x"), raw("https://example.com/x, then"))
        assertEquals(listOf("https://example.com/x"), raw("really? https://example.com/x!?"))
        assertEquals(listOf("https://example.com/x"), raw("\"https://example.com/x\""))
        assertEquals(listOf("https://example.com/a"), raw("https://example.com/a…"))
    }

    @Test
    fun balancesParentheses() {
        assertEquals(listOf("https://example.com"), raw("(see https://example.com)"))
        assertEquals(listOf("https://en.wikipedia.org/wiki/Mesh_(disambiguation)"), raw("https://en.wikipedia.org/wiki/Mesh_(disambiguation)"))
        assertEquals(listOf("https://en.wikipedia.org/wiki/Mesh_(x)"), raw("(https://en.wikipedia.org/wiki/Mesh_(x))."))
        assertEquals(listOf("https://example.com/a"), raw("[https://example.com/a]"))
    }

    @Test
    fun lowerCasesOnlyTheHost() {
        assertEquals(listOf("https://example.com/CaseKept"), urls("HTTPS://Example.COM/CaseKept"))
    }

    @Test
    fun bareDomainsWithKnownEndingsAreLinks() {
        // The usual way people type a link in a chat.
        assertEquals(listOf("https://example.com"), urls("go to example.com"))
        assertEquals(listOf("https://youtu.be/dQw4w9WgXcQ"), urls("youtu.be/dQw4w9WgXcQ"))
        assertEquals(listOf("https://news.ycombinator.com/item?id=1"), urls("see news.ycombinator.com/item?id=1."))
        assertEquals(listOf("example.com/a"), raw("(example.com/a)"))
        // Not links: emails, handles, file names, abbreviations, unknown endings.
        assertEquals(emptyList<String>(), urls("me@example.com @maya.blog notes.txt e.g. i.e. version 1.2.3 hello.world"))
        assertEquals(emptyList<String>(), urls("ftp://example.com"))
    }

    @Test
    fun ignoresNonWebAndBrokenLinks() {
        assertEquals(emptyList<String>(), urls("ftp://example.com mailto:me@example.com javascript:alert(1)"))
        assertEquals(emptyList<String>(), urls("https:// nothing"))
        assertNull(LinkText.firstUrl("no links here"))
        assertNull(LinkText.firstUrl(null))
    }

    @Test
    fun firstLinkGetsTheCard() {
        assertEquals("https://a.com", LinkText.firstUrl("https://a.com https://b.com"))
    }

    @Test
    fun stripsOnlyTheTrailingCardLink() {
        assertEquals("Read this", LinkText.withoutTrailingUrl("Read this https://a.com/x  ", "https://a.com/x"))
        assertEquals("", LinkText.withoutTrailingUrl("https://a.com/x", "https://a.com/x"))
        // Not last: kept.
        assertEquals("https://a.com/x is good", LinkText.withoutTrailingUrl("https://a.com/x is good", "https://a.com/x"))
        // Punctuation after it: it's not the very last thing.
        assertEquals("see https://a.com/x.", LinkText.withoutTrailingUrl("see https://a.com/x.", "https://a.com/x"))
        // The last link isn't the card's: kept.
        assertEquals("https://a.com and https://b.com", LinkText.withoutTrailingUrl("https://a.com and https://b.com", "https://a.com"))
        assertEquals("x https://a.com", LinkText.withoutTrailingUrl("x https://a.com", null))
    }

    @Test
    fun domainDropsWww() {
        assertEquals("example.com", LinkText.domain("https://www.example.com/a"))
        assertEquals("en.wikipedia.org", LinkText.domain("https://en.wikipedia.org/wiki/X"))
    }
}
