package social.hop.jam

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The resolver over a fake fetcher serving the saved pages. */
class JamResolverTest {
    private fun page(name: String) = javaClass.classLoader!!.getResource("jam/$name")!!.readText()

    @Test
    fun spotifyTracksAreMatchedToYouTubeWithProgress() = runBlocking {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val r = JamResolver(fetch = { url ->
            when {
                url.startsWith("https://open.spotify.com/embed/playlist/") -> page("spotify_playlist.html")
                url.startsWith("https://www.youtube.com/results?") -> {
                    asked += url
                    // "Housewife" is nowhere on YouTube, the rest is Get Lucky.
                    if (url.contains("Housewife")) "<html></html>" else page("yt_search.html")
                }
                else -> null
            }
        })
        val seen = java.util.Collections.synchronizedList(ArrayList<JamProgress>())
        val out = r.resolve(JamSource.Spotify("playlist", "37i9dQZF1DXcBWIGoYBM5M")) { seen += it }
        assertEquals("Today’s Top Hits", out.title)
        assertEquals(4, out.tracks.size)
        assertEquals(listOf("Housewife"), out.unmatched.map { it.title })
        // The song keeps its own name and artist; the video is how it plays.
        assertEquals("DtMF", out.tracks[0].title)
        assertEquals("Bad Bunny", out.tracks[0].artist)
        assertEquals("CCHdMIEGaaM", out.tracks[0].videoId)
        // As long as the video (4:08), not the song on Spotify (3:57).
        assertEquals(248_000L, out.tracks[0].durationMs)
        assertEquals(JamProgress(5, 5, 4), seen.last())
        assertEquals(5, asked.size)
    }

    @Test
    fun youtubePlaylistNeedsNoSearch() = runBlocking {
        val r = JamResolver(fetch = { url -> if (url.contains("/playlist?list=")) page("yt_playlist.html") else error("no search: $url") }, post = { _, _ -> null })
        val out = r.resolve(JamSource.YouTubePlaylist("PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4"))
        assertEquals(5, out.tracks.size)
        assertTrue(out.unmatched.isEmpty())
    }

    /** A fake YouTube: the long playlist page, then two continuation pages. */
    private fun longPlaylist(posted: MutableList<String>, failAt: String? = null) = JamResolver(
        fetch = { url -> if (url.contains("/playlist?list=")) page("yt_playlist_long.html") else error("no fetch: $url") },
        post = { url, body ->
            assertEquals(JamResolver.CONTINUATION_URL, url)
            // The browse request for the whole list goes unanswered here: the page is read instead.
            if (!org.json.JSONObject(body).has("continuation")) return@JamResolver null
            posted += body
            val token = org.json.JSONObject(body).getString("continuation")
            when {
                token == failAt -> null
                token == "TOKEN-PAGE-2" -> page("yt_playlist_continuation_2.json")
                token == "TOKEN-PAGE-3" -> page("yt_playlist_continuation_3.json")
                else -> error("unknown token $token")
            }
        },
    )

    @Test
    fun aLongYouTubePlaylistIsReadToTheEndPageByPage() = runBlocking {
        val posted = ArrayList<String>()
        val batches = ArrayList<List<String>>()
        val titles = ArrayList<String>()
        val out = longPlaylist(posted).stream(
            JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"),
            onTitle = { titles += it },
            onTracks = { batch -> batches += batch.map { it.videoId } },
        )
        assertEquals(
            listOf(listOf("fOT0BUpITw8", "NFvDHYMzj9U", "8c7KOGxeY3w"), listOf("1STyaZA7-BY", "Ke9A6XV2H38"), listOf("_db-mfu8y1k", "23v1sAktHkc")),
            batches,
        )
        assertEquals(batches.flatten(), out.tracks.map { it.videoId })
        assertEquals(1, titles.size)
        assertEquals(null, out.note)
        // What the page itself would send: its client version and the token.
        assertEquals(2, posted.size)
        val body = org.json.JSONObject(posted[0])
        assertEquals("TOKEN-PAGE-2", body.getString("continuation"))
        assertEquals("2.20261206.00.00", body.getJSONObject("context").getJSONObject("client").getString("clientVersion"))
        assertEquals("WEB", body.getJSONObject("context").getJSONObject("client").getString("clientName"))
    }

    @Test
    fun aPlaylistStopsAtTheLimitAndWhenYouTubeStopsAnswering() = runBlocking {
        val posted = ArrayList<String>()
        val capped = longPlaylist(posted).resolve(JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"), limit = 4)
        assertEquals(4, capped.tracks.size)
        assertEquals(JamResolver.FULL, capped.note)
        assertEquals("no page past the limit", 1, posted.size)
        val cut = longPlaylist(ArrayList(), failAt = "TOKEN-PAGE-3").resolve(JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"))
        assertEquals(5, cut.tracks.size)
        assertEquals("YouTube stopped answering after 5 videos", cut.note)
    }

    @Test
    fun spotifyMatchesComeInOrderedBatchesAndSayWhatSpotifyLeftOut() = runBlocking {
        var opened = 0
        val r = JamResolver(fetch = { url ->
            when {
                url.startsWith("https://open.spotify.com/embed/playlist/") -> page("spotify_playlist_100.html")
                url == "https://open.spotify.com/playlist/37i9dQZF1DX4UtSsGT1Sbe" -> { opened++; page("spotify_open_playlist.html") }
                // Every song is "found": the search page's first hit.
                url.startsWith("https://www.youtube.com/results?") -> page("yt_search.html")
                else -> null
            }
        })
        val batches = ArrayList<Int>()
        val seen = java.util.Collections.synchronizedList(ArrayList<JamProgress>())
        val out = r.stream(JamSource.Spotify("playlist", "37i9dQZF1DX4UtSsGT1Sbe"), onTracks = { batches += it.size }) { seen += it }
        assertEquals(100, out.tracks.size)
        assertEquals("Hungry Like the Wolf - 2009 Remaster", out.tracks[0].title)
        assertTrue(batches.all { it <= JamResolver.BATCH })
        assertEquals(100, batches.sum())
        assertEquals(JamProgress(100, 100, 100), seen.last())
        assertEquals(1, opened)
        assertEquals("Added the first 100 songs. Spotify only shares 100 without signing in.", out.note)
    }

    @Test
    fun aFullSpotifyListWhoseSizeIsUnknownStillSaysSo() = runBlocking {
        val r = JamResolver(fetch = { url ->
            when {
                url.startsWith("https://open.spotify.com/embed/playlist/") -> page("spotify_playlist_100.html")
                url.startsWith("https://www.youtube.com/results?") -> page("yt_search.html")
                else -> null
            }
        })
        val out = r.resolve(JamSource.Spotify("playlist", "37i9dQZF1DX4UtSsGT1Sbe"))
        assertEquals(JamResolver.SPOTIFY_EMBED_MAX, out.tracks.size)
        assertEquals(JamResolver.SPOTIFY_NOTE, out.note)
    }

    @Test
    fun aSingleVideoUsesItsTitle() = runBlocking {
        val r = JamResolver(fetch = { null }, post = { _, _ -> null }, videoTitle = { "Get Lucky" to "Daft Punk" })
        val out = r.resolve(JamSource.YouTubeVideo("CCHdMIEGaaM"))
        // YouTube couldn't be asked for its length: unknown (0).
        assertEquals(listOf(social.hop.data.model.JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk", 0)), out.tracks)
    }

    @Test
    fun aPastedVideoGetsItsLengthFromYouTube() = runBlocking {
        val asked = ArrayList<String>()
        val r = JamResolver(
            fetch = { null },
            post = { url, body ->
                asked += body
                if (url.startsWith("https://www.youtube.com/youtubei/v1/player")) page("yt_player.json") else null
            },
            videoTitle = { "Me at the zoo" to "jawed" },
        )
        val out = r.resolve(JamSource.YouTubeVideo("jNQXAC9IVRw"))
        assertEquals(listOf(social.hop.data.model.JamTrackInput("jNQXAC9IVRw", "Me at the zoo", "jawed", 19_000)), out.tracks)
        assertTrue(asked.single().contains("\"videoId\":\"jNQXAC9IVRw\""))
    }

    @Test
    fun aMatchedSongLastsAsLongAsTheVideoThatPlaysIt() = runBlocking {
        // DtMF is 3:57 on Spotify; the video found for it runs 4:30 (a music video with an intro).
        val video = """{"videoRenderer":{"videoId":"CCHdMIEGaaM","title":{"runs":[{"text":"DtMF (Official Video)"}]},"ownerText":{"runs":[{"text":"Bad Bunny"}]},"lengthText":{"simpleText":"4:30"}}}"""
        val r = JamResolver(fetch = { url ->
            when {
                url.startsWith("https://open.spotify.com/embed/track/") -> page("spotify_track.html")
                url.startsWith("https://www.youtube.com/results?") -> "<script>var ytInitialData = {\"contents\":[$video]};</script>"
                else -> null
            }
        })
        val out = r.resolve(JamSource.Spotify("track", "0d0YoHqUwQ5ZEuEAzt0AWm")).tracks.single()
        assertEquals("DtMF", out.title)
        assertEquals(270_000L, out.durationMs)
    }

    @Test
    fun aRemovedVideoStaysOfUnknownLength() = runBlocking {
        val r = JamResolver(fetch = { null }, post = { _, _ -> page("yt_player_removed.json") }, videoTitle = { null })
        assertEquals(0L, r.resolve(JamSource.YouTubeVideo("a1Y73sPHKxw")).tracks.single().durationMs)
    }

    @Test(expected = JamResolveException::class)
    fun aPageThatWontLoadSaysSo() {
        runBlocking { JamResolver(fetch = { null }).resolve(JamSource.AppleMusic("https://music.apple.com/us/album/x/1", null)) }
    }

    @Test
    fun searchOffersTheTopFewResultsInOrder() = runBlocking {
        val video = { id: String, title: String, by: String, len: String ->
            """{"videoRenderer":{"videoId":"$id","title":{"runs":[{"text":"$title"}]},"ownerText":{"runs":[{"text":"$by"}]},"lengthText":{"simpleText":"$len"}}}"""
        }
        val items = (1..6).joinToString(",") { video("vid000000${it}A", "Song $it", "Channel $it", "3:0$it") }
        val html = "<script>var ytInitialData = {\"contents\":[$items]};</script>"
        val r = JamResolver(fetch = { url -> if (url.startsWith("https://www.youtube.com/results?")) html else null })
        val out = r.choices("some song")!!
        assertEquals(listOf("Song 1", "Song 2", "Song 3", "Song 4"), out.map { it.title })
        assertEquals("Channel 2", out[1].artist)
        assertEquals(182_000L, out[1].durationMs)
        assertEquals(emptyList<Any>(), JamResolver(fetch = { "<html></html>" }).choices("nothing"))
        assertEquals(null, JamResolver(fetch = { null }).choices("offline"))
    }

    @Test
    fun searchQueryUsesTheFirstArtist() {
        assertEquals("Flower Justice", JamResolver.query(FoundTrack("Flower", "Justice, Tame Impala")))
    }
}
