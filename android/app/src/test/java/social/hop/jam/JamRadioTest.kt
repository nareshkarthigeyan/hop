package social.hop.jam

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #125: YouTube's radio for a video, read from saved answers (trimmed copies of real
 * `youtubei/v1/next`, `browse` and `get_search_suggestions` responses).
 */
class JamRadioTest {
    private fun page(name: String) = javaClass.classLoader!!.getResource("jam/$name")!!.readText()

    @Test
    fun youTubeMusicRadioRowsReadWithTheirKind() {
        val rows = JamParsers.watchQueue(page("yt_next_music.json"))!!
        assertEquals(11, rows.size)
        // The seed comes first, then what plays on.
        assertEquals("kJQP7kiw5Fk", rows[0].track.videoId)
        assertEquals("Despacito", rows[0].track.title)
        // Only the credit, not "• 9.2B views • 56M likes".
        assertEquals("Luis Fonsi & Daddy Yankee", rows[0].track.artist)
        assertEquals(282_000L, rows[0].track.durationMs)
        assertEquals("MUSIC_VIDEO_TYPE_OMV", rows[0].type)
        assertEquals("Con Calma (feat. Snow)", rows[1].track.title)
        assertEquals("Daddy Yankee", rows[1].track.artist)
    }

    @Test
    fun youTubeMixRowsHaveNoKind() {
        val rows = JamParsers.watchQueue(page("yt_next_web_mix.json"))!!
        assertEquals(7, rows.size)
        assertEquals("Luis Fonsi", rows[0].track.artist)
        assertTrue(rows.all { it.type == null })
        assertEquals("WcIcVapfqXw", rows[1].track.videoId)
    }

    @Test
    fun relatedVideosAreOnlyVideos() {
        val related = JamParsers.relatedVideos(page("yt_next_web_related.json"))
        assertEquals(listOf("8DBhTXM_Br4", "094y1Z2wpJg", "j5v8D-alAKE", "JstGCPsj9wg", "0aGNAxN5Z-o", "cUzklzVXJwo"), related.map { it.videoId })
        assertEquals("The Insane Math Of Knot Theory", related[0].title)
        assertEquals("Veritasium", related[0].artist)
        assertEquals(35 * 60_000L + 21_000L, related[0].durationMs)
        // A mix's side column also lists playlists: left out.
        assertEquals(listOf("__6sIqZk-DA", "NUsoVlDFqZg"), JamParsers.relatedVideos(page("yt_next_web_mix.json")).map { it.videoId })
    }

    @Test
    fun answersThatDontReadAreNullOrEmpty() {
        assertNull(JamParsers.watchQueue("<html>not json</html>"))
        assertEquals(emptyList<RadioRow>(), JamParsers.watchQueue("{}"))
        assertEquals(emptyList<FoundTrack>(), JamParsers.relatedVideos("{\"contents\":{}}"))
        assertEquals(emptyList<String>(), JamParsers.searchSuggestions("nope"))
        assertNull(JamParsers.youtubePlaylistBrowse("[]"))
    }

    @Test
    fun searchSuggestionsAreQueries() {
        val s = JamParsers.searchSuggestions(page("ytm_suggestions.json"))
        assertTrue(s.isNotEmpty())
        assertTrue(s.all { it.startsWith("get luc") })
    }

    @Test
    fun aPlaylistReadsFromBrowse() {
        val p = JamParsers.youtubePlaylistBrowse(page("yt_browse_playlist.json"))!!
        assertEquals("Popular Music Videos", p.title)
        assertEquals(listOf("fOT0BUpITw8", "NFvDHYMzj9U", "8c7KOGxeY3w", "jWdxXdp8sZI", "s6cdjJvGM2o", "w1-jss2mZlY", "885j2xO9VB8", "muzQ0r14L2Y"), p.tracks.map { it.videoId })
        assertTrue(p.tracks.all { it.title.isNotBlank() && it.durationMs > 0 })
        assertTrue(p.continuation!!.startsWith("4qmFsgKBARIk"))
    }

    @Test
    fun importReadsBrowseThenContinuations() = runBlocking {
        val asked = ArrayList<JSONObject>()
        val r = JamResolver(
            fetch = { error("the page isn't needed: $it") },
            post = { url, body ->
                assertEquals(JamResolver.CONTINUATION_URL, url)
                val o = JSONObject(body)
                asked += o
                when {
                    o.optString("browseId") == "VLPLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI" -> page("yt_browse_playlist.json")
                    o.has("continuation") -> page("yt_playlist_continuation_3.json")
                    else -> null
                }
            },
            io = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val out = r.resolve(JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"))
        assertEquals("Popular Music Videos", out.title)
        assertEquals(2, asked.size)
        assertTrue(out.tracks.size > 8)
        assertEquals("fOT0BUpITw8", out.tracks[0].videoId)
    }

    /** A YouTube that answers from the saved files, counting what it's asked. */
    private class FakeYouTube(val music: String?, val web: String?) {
        val asked = ArrayList<String>()
        fun post(url: String, body: String): String? {
            asked += url.substringBefore('?') + " " + JSONObject(body).optString("playlistId")
            return when {
                url == JamRadio.MUSIC_NEXT_URL -> music
                url == JamRadio.WEB_NEXT_URL -> web
                else -> null
            }
        }
    }

    @Test
    fun aSongSuggestsSongsFromYouTubeMusic() = runBlocking {
        val yt = FakeYouTube(page("yt_next_music.json"), null)
        val radio = JamRadio(yt::post, clock = { 0L }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val out = radio.suggest("kJQP7kiw5Fk", 282_000, exclude = setOf("TyHvyGVs42U"))!!
        assertEquals(listOf("https://music.youtube.com/youtubei/v1/next RDAMVMkJQP7kiw5Fk"), yt.asked)
        // Not the seed, not what's queued.
        assertEquals(listOf("DiItGE3eAyQ", "jADTdg-o8i0", "CTmKrwFu7wg", "qNw8ejrI0nM", "wdHW_lPpZMA", "Ntn1-SocNiY"), out.map { it.videoId })
        assertEquals("Daddy Yankee", out[0].artist)
    }

    @Test
    fun aPlainVideoSuggestsVideosFromYouTube() = runBlocking {
        val yt = FakeYouTube(page("yt_next_music_ugc.json"), page("yt_next_web_related.json"))
        val radio = JamRadio(yt::post, clock = { 0L }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        // A 34-minute explainer: long-form plays on with long-form.
        val out = radio.suggest("HeQX2HjkcNo", 34 * 60_000L, exclude = emptySet())!!
        assertEquals(2, yt.asked.size)
        assertEquals("https://www.youtube.com/youtubei/v1/next RDHeQX2HjkcNo", yt.asked[1])
        assertEquals("8DBhTXM_Br4", out[0].videoId)
        assertTrue("no songs from YouTube Music's guess", out.none { it.videoId == "g6WY-8x4nrA" })
    }

    @Test
    fun longVideosOnlyFollowLongOnes() = runBlocking {
        val yt = FakeYouTube(page("yt_next_music_ugc.json"), page("yt_next_web_related.json"))
        val radio = JamRadio(yt::post, clock = { 0L }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        // A short seed: the 35- and 22-minute videos are left out.
        val out = radio.suggest("HeQX2HjkcNo", 4 * 60_000L, exclude = emptySet())!!
        assertTrue(out.all { it.durationMs in 1..JamRadio.LONG_MS })
        assertFalse(out.any { it.videoId == "8DBhTXM_Br4" })
        assertFalse(JamRadio.fits(0, 0))
        assertTrue(JamRadio.fits(25 * 60_000L, 30 * 60_000L))
    }

    @Test
    fun suggestionsAreKeptHalfAnHourPerSeed() = runBlocking {
        var now = 0L
        val yt = FakeYouTube(page("yt_next_music.json"), null)
        val radio = JamRadio(yt::post, clock = { now }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        radio.suggest("kJQP7kiw5Fk", 0, emptySet())
        now += 29 * 60_000L
        // From the cache, filtered again for what's queued now.
        val again = radio.suggest("kJQP7kiw5Fk", 0, setOf("DiItGE3eAyQ"))!!
        assertEquals(1, yt.asked.size)
        assertFalse(again.any { it.videoId == "DiItGE3eAyQ" })
        now += 2 * 60_000L
        radio.suggest("kJQP7kiw5Fk", 0, emptySet())
        assertEquals(2, yt.asked.size)
    }

    @Test
    fun whenYouTubeFailsTheSuggestionsHide() = runBlocking {
        var now = 0L
        val yt = FakeYouTube(null, null)
        val radio = JamRadio(yt::post, clock = { now }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        assertNull(radio.suggest("kJQP7kiw5Fk", 0, emptySet()))
        // A changed answer (not the layout this reads) hides them too.
        val changed = FakeYouTube("{\"something\":\"new\"}", "{\"also\":\"new\"}")
        assertEquals(emptyList<Any>(), JamRadio(changed::post, io = kotlinx.coroutines.Dispatchers.Unconfined).suggest("kJQP7kiw5Fk", 0, emptySet()))
        // Not asked again at once.
        val before = yt.asked.size
        radio.suggest("kJQP7kiw5Fk", 0, emptySet())
        assertEquals(before, yt.asked.size)
        now += JamRadio.FAILED_MS
        radio.suggest("kJQP7kiw5Fk", 0, emptySet())
        assertTrue(yt.asked.size > before)
        assertNull(radio.suggest("not-a-video", 0, emptySet()))
    }

    @Test
    fun typeaheadAsksYouTubeMusic() = runBlocking {
        val bodies = ArrayList<String>()
        val radio = JamRadio({ url, body -> bodies += body; if (url == JamRadio.SUGGEST_URL) page("ytm_suggestions.json") else null }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        assertTrue(radio.typeahead("get luc").isNotEmpty())
        assertEquals("get luc", JSONObject(bodies[0]).getString("input"))
        assertEquals(emptyList<String>(), radio.typeahead("g"))
    }
}
