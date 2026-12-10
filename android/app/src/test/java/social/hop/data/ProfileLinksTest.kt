package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** #106: profile links. Parsing, recognising sites, and never opening anything unsafe. */
class ProfileLinksTest {
    private fun refused(raw: String) {
        try {
            ProfileLinks.normalise(raw)
            fail("should refuse $raw")
        } catch (_: LinkProblem) {
        }
    }

    @Test
    fun pastedAddressesBecomeLinks() {
        assertEquals("https://github.com/naresh", ProfileLinks.normalise("github.com/naresh"))
        assertEquals("https://github.com/naresh", ProfileLinks.normalise("  https://github.com/naresh \n"))
        assertEquals("https://Example.com/A", ProfileLinks.normalise("HTTPS://Example.com/A"))
        assertEquals("http://example.com", ProfileLinks.normalise("http://example.com"))
        assertEquals("mailto:maya@example.com", ProfileLinks.normalise("maya@example.com"))
        assertEquals("mailto:maya@example.com", ProfileLinks.normalise("MAILTO:maya@example.com"))
        assertEquals("upi://pay?pa=maya@okbank&pn=Maya", ProfileLinks.normalise("upi://pay?pa=maya@okbank&pn=Maya"))
        assertEquals("https://example.com:8080/x", ProfileLinks.normalise("example.com:8080/x"))
    }

    @Test
    fun unsafeAndStrangeLinksAreRefused() {
        listOf(
            "", "   ", "javascript:alert(1)", "JavaScript:alert(1)", " javascript:alert(1)", "java\tscript:alert(1)",
            "data:text/html,<b>x</b>", "file:///etc/passwd", "intent://scan#Intent;end", "content://media/1",
            "market://details?id=x", "tel:123", "vbscript:x", "https://", "https://exa mple.com", "localhost",
            "not a link", "https://a.com@evil.com/", "https://user:pw@example.com", "mailto:", "mailto:nobody",
            "upi:", "https://" + "a".repeat(600) + ".com", "ftp://example.com",
        ).forEach(::refused)
    }

    @Test
    fun storedLinksAreCheckedTheSameWay() {
        assertTrue(ProfileLinks.isValid("https://github.com/x"))
        assertTrue(ProfileLinks.isValid("HTTPS://github.com/x"))
        assertTrue(ProfileLinks.isValid("mailto:a@b.co"))
        assertFalse(ProfileLinks.isValid("github.com/x")) // no scheme: the core would refuse it
        assertFalse(ProfileLinks.isValid("javascript:alert(1)"))
        assertNull(ProfileLinks.problem(listOf(ProfileLink("https://a.com"), ProfileLink("mailto:a@b.co", "Mail me"))))
        assertEquals("The same link is there twice", ProfileLinks.problem(listOf(ProfileLink("https://a.com"), ProfileLink("https://a.com"))))
        assertEquals("Up to 10 links", ProfileLinks.problem((0..10).map { ProfileLink("https://a.com/$it") }))
        assertEquals("A title is too long", ProfileLinks.problem(listOf(ProfileLink("https://a.com", "x".repeat(41)))))
        assertEquals("x".repeat(40), ProfileLinks.cleanTitle(" " + "x".repeat(45)))
        assertEquals("two lines", ProfileLinks.cleanTitle("two\nlines"))
    }

    @Test
    fun openingUpgradesHttpAndRefusesTheRest() {
        assertEquals(LinkTarget.Browser("https://example.com/x"), ProfileLinks.target("http://example.com/x"))
        assertEquals(LinkTarget.Browser("https://example.com/x"), ProfileLinks.target("https://example.com/x"))
        assertEquals(LinkTarget.Email("mailto:a@b.co"), ProfileLinks.target("mailto:a@b.co"))
        assertEquals(LinkTarget.Upi("upi://pay?pa=a@ok"), ProfileLinks.target("upi://pay?pa=a@ok"))
        listOf("javascript:alert(1)", "data:x", "file:///x", "intent://x", "https://a.com@evil.com", "").forEach {
            assertEquals(it, LinkTarget.Refused, ProfileLinks.target(it))
        }
    }

    @Test
    fun sitesAreRecognisedWithCleanLabels() {
        fun check(url: String, site: LinkSite, label: String) {
            val info = ProfileLinks.recognise(url)
            assertEquals(url, site, info.site)
            assertEquals(url, label, info.label)
        }
        check("https://github.com/naresh", LinkSite.GitHub, "GitHub · naresh")
        check("https://www.github.com/naresh/hop", LinkSite.GitHub, "GitHub · naresh")
        check("https://www.linkedin.com/in/naresh-k/", LinkSite.LinkedIn, "LinkedIn · naresh-k")
        check("https://www.youtube.com/@maya", LinkSite.YouTube, "YouTube · maya")
        check("https://youtu.be/dQw4w9WgXcQ", LinkSite.YouTube, "YouTube") // a video, not a channel
        check("https://www.youtube.com/watch?v=x", LinkSite.YouTube, "YouTube")
        check("https://instagram.com/maya.o", LinkSite.Instagram, "Instagram · maya.o")
        check("https://twitter.com/maya", LinkSite.X, "X · maya")
        check("https://x.com/maya", LinkSite.X, "X · maya")
        check("https://letterboxd.com/maya/", LinkSite.Letterboxd, "Letterboxd · maya")
        check("https://open.spotify.com/user/abc", LinkSite.Spotify, "Spotify")
        check("https://music.apple.com/profile/maya", LinkSite.AppleMusic, "Apple Music")
        check("https://soundcloud.com/fern", LinkSite.SoundCloud, "SoundCloud · fern")
        check("https://www.behance.net/priya", LinkSite.Behance, "Behance · priya")
        check("https://dribbble.com/priya", LinkSite.Dribbble, "Dribbble · priya")
        check("https://medium.com/@theo", LinkSite.Medium, "Medium · theo")
        check("https://theo.medium.com", LinkSite.Medium, "Medium · theo")
        check("https://ama.substack.com/", LinkSite.Substack, "Substack · ama")
        check("https://www.twitch.tv/lucas", LinkSite.Twitch, "Twitch · lucas")
        check("https://discord.gg/abcd", LinkSite.Discord, "Discord")
        check("https://www.reddit.com/u/otter", LinkSite.Reddit, "Reddit · u/otter")
        check("https://www.reddit.com/r/meshnet", LinkSite.Reddit, "Reddit · r/meshnet")
        check("https://steamcommunity.com/id/elliot", LinkSite.Steam, "Steam · elliot")
        check("https://www.strava.com/athletes/123", LinkSite.Strava, "Strava")
        check("https://www.goodreads.com/user/show/1-mira", LinkSite.Goodreads, "Goodreads")
        check("https://naresh.dev", LinkSite.Website, "naresh.dev")
        check("https://naresh.dev/", LinkSite.Website, "naresh.dev")
        check("https://naresh.dev/blog", LinkSite.Website, "naresh.dev/blog")
        check("https://notgithub.com/x", LinkSite.Website, "notgithub.com/x")
        check("mailto:maya@example.com", LinkSite.Email, "maya@example.com")
        check("upi://pay?pa=maya%40okbank&pn=Maya", LinkSite.Upi, "UPI · maya@okbank")
        assertEquals("github.com", ProfileLinks.recognise("https://github.com/naresh").destination)
    }

    @Test
    fun aCustomTitleWinsOverTheSiteLabel() {
        assertEquals("My films", ProfileLinks.label(ProfileLink("https://letterboxd.com/maya", "My films")))
        assertEquals("Letterboxd · maya", ProfileLinks.label(ProfileLink("https://letterboxd.com/maya", "")))
    }
}
