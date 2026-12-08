package social.hop.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageMetaParserTest {
    private val page = "https://news.example.com/2026/story"

    @Test
    fun readsOpenGraph() {
        val html = """
            <!doctype html><html><head>
            <meta charset="utf-8">
            <title>Fallback title</title>
            <meta property="og:title" content="Trams return to the old line">
            <meta property="og:description" content="Fewer engines, more footsteps &amp; conversation.">
            <meta property="og:image" content="/img/tram.jpg">
            <meta property="og:site_name" content="City News">
            </head><body><meta property="og:title" content="ignored"></body></html>
        """.trimIndent()
        val m = PageMetaParser.parse(html, page)
        assertEquals("Trams return to the old line", m.title)
        assertEquals("Fewer engines, more footsteps & conversation.", m.description)
        assertEquals("https://news.example.com/img/tram.jpg", m.image)
        assertEquals("City News", m.siteName)
    }

    @Test
    fun fallsBackToTwitterCardsThenTitle() {
        val html = """
            <HEAD>
            <META NAME='twitter:title' CONTENT='Card title'>
            <meta content="Card description" name="twitter:description" />
            <meta name=twitter:image content=https://cdn.example.net/p.png>
            <title>Plain</title>
            </HEAD>
        """.trimIndent()
        val m = PageMetaParser.parse(html, page)
        assertEquals("Card title", m.title)
        assertEquals("Card description", m.description)
        assertEquals("https://cdn.example.net/p.png", m.image)
        assertNull(m.siteName)
    }

    @Test
    fun plainTitleAndDescription() {
        val html = "<html><head><title>\n  A   page &#8211; with &#x201C;quotes&#x201D;\n</title>" +
            "<meta name=\"description\" content=\"Just a page.\"></head><body>Hello</body></html>"
        val m = PageMetaParser.parse(html, page)
        assertEquals("A page – with “quotes”", m.title)
        assertEquals("Just a page.", m.description)
        assertNull(m.image)
    }

    @Test
    fun ignoresCommentsScriptsAndUnsafeImages() {
        val html = """
            <head>
            <!-- <meta property="og:title" content="commented out"> -->
            <script>var s = '<meta property="og:title" content="from script">';</script>
            <meta property="og:title" content="Real &lt;b&gt;title&lt;/b&gt;">
            <meta property="og:image" content="javascript:alert(1)">
            <meta name="twitter:image" content="data:image/png;base64,AAAA">
            </head>
        """.trimIndent()
        val m = PageMetaParser.parse(html, page)
        assertEquals("Real title", m.title)
        assertNull(m.image)
    }

    @Test
    fun capsLongTextAndToleratesJunk() {
        val long = "word ".repeat(200)
        val m = PageMetaParser.parse("<meta property=og:title content=\"$long\"><meta property=\"og:description\"", page)
        assertTrue(m.title!!.length <= PageMetaParser.TITLE_MAX)
        assertTrue(m.title!!.endsWith("…"))
        assertTrue(PageMetaParser.parse("", page).isEmpty)
        assertTrue(PageMetaParser.parse("<<<>>> not html at all &&&", page).isEmpty)
    }

    @Test
    fun picksTheCharset() {
        assertEquals(Charsets.ISO_8859_1, PageMetaParser.charset("text/html; charset=ISO-8859-1", ByteArray(0)))
        assertEquals("windows-1252", PageMetaParser.charset(null, "<meta charset=\"windows-1252\">".toByteArray()).name().lowercase())
        assertEquals(Charsets.UTF_8, PageMetaParser.charset("text/html", "<html>".toByteArray()))
        assertEquals(Charsets.UTF_8, PageMetaParser.charset("text/html; charset=nonsense-x", ByteArray(0)))
    }

    @Test
    fun cacheEntriesRoundTrip() {
        val e = MetaCache.Entry(PageMeta("T", "D", "https://x.com/i.png", "S"), 42)
        val back = MetaCache.decode(MetaCache.encode(e))
        assertEquals(e.meta, back.meta)
        assertEquals(42L, back.at)
        assertNull(MetaCache.decode(MetaCache.encode(MetaCache.Entry(null, 7))).meta)
    }
}
