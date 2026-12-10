package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsers over trimmed copies of real pages (src/test/resources/jam). No network. */
class JamParsersTest {
    private fun page(name: String) = javaClass.classLoader!!.getResource("jam/$name")!!.readText()

    @Test
    fun youtubeSearchTakesTheFirstVideo() {
        val hits = JamParsers.youtubeSearch(page("yt_search.html"))
        assertTrue(hits.size >= 3)
        val first = JamParsers.youtubeSearchFirst(page("yt_search.html"))!!
        assertEquals("CCHdMIEGaaM", first.videoId)
        assertTrue(first.title.startsWith("Daft Punk - Get Lucky"))
        assertEquals(248_000L, first.durationMs)
        assertTrue(first.artist.isNotBlank())
        // A mix (a playlist lockup) between videos is skipped.
        assertEquals("5NV6Rdv1a3I", hits[1].videoId)
    }

    @Test
    fun youtubePlaylist() {
        val list = JamParsers.youtubePlaylist(page("yt_playlist.html"))!!
        assertTrue(list.title.contains("Lofi Girl"))
        assertEquals(listOf("1rL3Fj80pCY", "suoo5_h3KWU", "nx32Ue0AAA0", "vadHXNBy4jQ", "_jH2oTNRe7g"), list.tracks.map { it.videoId })
        assertTrue(list.tracks.all { it.title.isNotBlank() })
        assertTrue(list.tracks.any { it.durationMs > 0 })
    }

    @Test
    fun aLongYouTubePlaylistPagesOn() {
        val html = page("yt_playlist_long.html")
        val first = JamParsers.youtubePlaylistPage(html)!!
        assertEquals(listOf("fOT0BUpITw8", "NFvDHYMzj9U", "8c7KOGxeY3w"), first.tracks.map { it.videoId })
        assertEquals(235_000L, first.tracks[0].durationMs)
        // The list's own continuation, not the one for the page's other sections.
        assertEquals("TOKEN-PAGE-2", first.continuation)
        assertEquals("2.20261206.00.00", JamParsers.innertubeClientVersion(html))
        // The next page: only the appended videos (the answer repeats other parts of the page).
        val second = JamParsers.youtubePlaylistContinuation(page("yt_playlist_continuation_2.json"))!!
        assertEquals(listOf("1STyaZA7-BY", "Ke9A6XV2H38"), second.tracks.map { it.videoId })
        assertTrue(second.tracks.all { it.title.isNotBlank() })
        assertEquals("TOKEN-PAGE-3", second.continuation)
        val last = JamParsers.youtubePlaylistContinuation(page("yt_playlist_continuation_3.json"))!!
        assertEquals(listOf("_db-mfu8y1k", "23v1sAktHkc"), last.tracks.map { it.videoId })
        assertNull(last.continuation)
        // The short playlist page has no more.
        assertNull(JamParsers.youtubePlaylistPage(page("yt_playlist.html"))!!.continuation)
        for (junk in listOf("", "{}", "[]", "{\"onResponseReceivedActions\": 3}", "{\"onResponseReceivedActions\": [{}]}")) {
            assertNull(junk, JamParsers.youtubePlaylistContinuation(junk))
        }
        assertNull(JamParsers.innertubeClientVersion("<html></html>"))
    }

    @Test
    fun spotifySaysHowManySongsAListHas() {
        assertEquals(150, JamParsers.spotifySongCount(page("spotify_open_playlist.html")))
        assertNull(JamParsers.spotifySongCount("<html></html>"))
        assertEquals(100, JamParsers.spotifyEmbed(page("spotify_playlist_100.html"))!!.tracks.size)
    }

    @Test
    fun spotifyPlaylistAlbumAndTrack() {
        val pl = JamParsers.spotifyEmbed(page("spotify_playlist.html"))!!
        assertEquals("Today’s Top Hits", pl.title)
        assertEquals(5, pl.tracks.size)
        assertEquals(FoundTrack("DtMF", "Bad Bunny", 237_117), pl.tracks[0])
        assertEquals("Justice, Tame Impala, SZA, Grand Theft Auto VI, King Gizzard & The Lizard Wizard", pl.tracks[1].artist)
        val album = JamParsers.spotifyEmbed(page("spotify_album.html"))!!
        assertEquals("Global Warming", album.title)
        assertEquals("Pitbull, Sensato", album.tracks[0].artist)
        val track = JamParsers.spotifyEmbed(page("spotify_track.html"))!!
        assertEquals(listOf(FoundTrack("DtMF", "Bad Bunny", 237_117)), track.tracks)
    }

    @Test
    fun appleMusicPlaylistAndOneSongOfAnAlbum() {
        val pl = JamParsers.appleMusic(page("apple_playlist.html"))!!
        assertEquals("Today’s Hits", pl.title)
        assertEquals(8, pl.tracks.size)
        assertEquals(FoundTrack("BbY WOW", "KAROL G, Judeline & rusowsky", 225_835), pl.tracks[0])
        val album = JamParsers.appleMusic(page("apple_album_song.html"))!!
        assertEquals(14, album.tracks.size)
        val song = JamParsers.appleMusic(page("apple_album_song.html"), track = "6796864744")!!
        assertEquals(listOf(FoundTrack("Maybe", "KAROL G", 144_578)), song.tracks)
        assertEquals("Maybe", song.title)
    }

    @Test
    fun junkIsNullNotACrash() {
        for (s in listOf("", "<html></html>", "var ytInitialData = {\"a\":", "<script id=\"__NEXT_DATA__\">{}</script>", "<script id=\"serialized-server-data\">[1,2]</script>")) {
            assertTrue(JamParsers.youtubeSearch(s).isEmpty())
            assertNull(JamParsers.youtubePlaylist(s))
            assertNull(JamParsers.spotifyEmbed(s))
            assertNull(JamParsers.appleMusic(s))
        }
    }

    @Test
    fun clocks() {
        assertEquals(248_000L, JamParsers.clock("4:08"))
        assertEquals(3_723_000L, JamParsers.clock("1:02:03"))
        assertEquals(0L, JamParsers.clock("LIVE"))
        assertEquals(0L, JamParsers.clock(null))
    }
}
