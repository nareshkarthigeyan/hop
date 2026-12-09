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
        assertEquals(237_117L, out.tracks[0].durationMs)
        assertEquals(JamProgress(5, 5, 4), seen.last())
        assertEquals(5, asked.size)
    }

    @Test
    fun youtubePlaylistNeedsNoSearch() = runBlocking {
        val r = JamResolver(fetch = { url -> if (url.contains("/playlist?list=")) page("yt_playlist.html") else error("no search: $url") })
        val out = r.resolve(JamSource.YouTubePlaylist("PL6NdkXsPL07KN01gH2vucrHCEyyNmVEx4"))
        assertEquals(5, out.tracks.size)
        assertTrue(out.unmatched.isEmpty())
    }

    @Test
    fun aSingleVideoUsesItsTitle() = runBlocking {
        val r = JamResolver(fetch = { null }, videoTitle = { "Get Lucky" to "Daft Punk" })
        val out = r.resolve(JamSource.YouTubeVideo("CCHdMIEGaaM"))
        assertEquals(listOf(social.hop.data.model.JamTrackInput("CCHdMIEGaaM", "Get Lucky", "Daft Punk", 0)), out.tracks)
    }

    @Test(expected = JamResolveException::class)
    fun aPageThatWontLoadSaysSo() {
        runBlocking { JamResolver(fetch = { null }).resolve(JamSource.AppleMusic("https://music.apple.com/us/album/x/1", null)) }
    }

    @Test
    fun searchQueryUsesTheFirstArtist() {
        assertEquals("Flower Justice", JamResolver.query(FoundTrack("Flower", "Justice, Tame Impala")))
    }
}
