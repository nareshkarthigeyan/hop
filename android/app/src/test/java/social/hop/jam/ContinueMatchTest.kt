package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #116 Continue in Jam: match first (never a wrong song), position maths, session limits. */
class ContinueMatchTest {
    private fun song(title: String, artist: String, ms: Long, pkg: String = "com.spotify.music", pos: Long = 60_000, at: Long = 0, playing: Boolean = true, speed: Float = 1f) =
        NowPlaying(pkg, "Spotify", title, artist, ms, pos, at, speed, playing)

    private fun yt(title: String, channel: String, ms: Long, id: String = "abcdefghijk") = FoundTrack(title, channel, ms, id)

    private val bohemian = song("Bohemian Rhapsody - Remastered 2011", "Queen", 354_320)

    @Test
    fun picksTheOfficialAudioWithinTwoSeconds() {
        val results = listOf(
            yt("Queen – Bohemian Rhapsody (Official Video Remastered)", "Queen Official", 359_000, "video000001"),
            yt("Bohemian Rhapsody (Remastered 2011)", "Queen - Topic", 355_000, "topic000001"),
            yt("Bohemian Rhapsody", "Some Cover Band", 354_000, "other000001"),
        )
        assertEquals("topic000001", ContinueMatch.best(bohemian, results)?.videoId)
    }

    @Test
    fun noMatchWhenTheLengthIsOff() {
        val results = listOf(yt("Queen - Bohemian Rhapsody (Official Video)", "Queen Official", 359_000))
        assertNull(ContinueMatch.best(bohemian, results))
    }

    @Test
    fun noLengthNoMatch() {
        val r = listOf(yt("Bohemian Rhapsody", "Queen - Topic", 354_000))
        assertNull(ContinueMatch.best(bohemian.copy(durationMs = 0), r))
    }

    @Test
    fun coversKaraokeAndSpedUpAreNotTheSong() {
        val r = listOf(
            yt("Bohemian Rhapsody (Karaoke Version)", "Queen - Topic", 354_000),
            yt("Queen - Bohemian Rhapsody (sped up)", "Queen", 354_000),
            yt("Bohemian Rhapsody cover", "Queen", 354_000),
            yt("Bohemian Rhapsody (Live Aid 1985)", "Queen", 354_000),
        )
        assertNull(ContinueMatch.best(bohemian, r))
        // …unless the source is that version.
        val live = song("Bohemian Rhapsody (Live Aid 1985)", "Queen", 354_000)
        assertEquals(1, r.count { ContinueMatch.matches(live, it) })
    }

    @Test
    fun aDifferentSongWithTheSameWordsIsNot() {
        val r = listOf(
            yt("Song 2 (2012 Remaster)", "Blur - Topic", 122_000),
            yt("Blur - Song 2 Lyrics", "lyricsfan", 122_000),
        )
        val src = song("Song", "Blur", 122_000)
        assertNull(ContinueMatch.best(src, r))
        assertEquals(2, r.count { ContinueMatch.matches(song("Song 2 - 2012 Remaster", "Blur", 122_400), it) })
    }

    @Test
    fun theArtistMustBeThere() {
        val src = song("Hello", "Adele", 295_500)
        assertNull(ContinueMatch.best(src, listOf(yt("Hello", "Lionel Richie - Topic", 295_000))))
        assertEquals("abcdefghijk", ContinueMatch.best(src, listOf(yt("Adele - Hello (Official Music Video)", "AdeleVEVO", 296_000)))?.videoId)
    }

    @Test
    fun featuredArtistsAndAccents() {
        val src = song("Despacito (feat. Daddy Yankee)", "Luis Fonsi, Daddy Yankee", 229_360)
        assertTrue(ContinueMatch.matches(src, yt("Luis Fonsi - Despacito ft. Daddy Yankee", "LuisFonsiVEVO", 229_000)))
        assertTrue(ContinueMatch.matches(song("Café", "Beyoncé", 200_000), yt("Cafe", "Beyonce - Topic", 200_000)))
        // A featured artist the source doesn't name: some other version.
        assertFalse(ContinueMatch.matches(song("Despacito", "Luis Fonsi", 229_360), yt("Luis Fonsi - Despacito ft. Justin Bieber", "LuisFonsiVEVO", 229_000)))
    }

    @Test
    fun aYouTubeVideoMatchesByTitleChannelAndLengthToTheSecond() {
        val v = NowPlaying("com.google.android.youtube", "YouTube", "How I built a cabin", "Wood Shop", 754_900, 1_000, 0)
        assertEquals(NowPlaying.Kind.Video, v.kind)
        assertTrue(ContinueMatch.matches(v, yt("How I built a cabin", "Wood Shop", 754_000)))
        assertFalse(ContinueMatch.matches(v, yt("How I built a cabin", "Wood Shop", 756_000)))
        assertFalse(ContinueMatch.matches(v, yt("How I built a cabin", "Other Shop", 754_000)))
        assertFalse(ContinueMatch.matches(v, yt("How I built a cabin part 2", "Wood Shop", 754_000)))
    }

    @Test
    fun positionMovesOnWhilePlayingAtItsSpeed() {
        val np = song("A", "B", 200_000, pos = 10_000, at = 1_000)
        assertEquals(15_000, ContinueMatch.position(np, 6_000))
        assertEquals(10_000, ContinueMatch.position(np.copy(playing = false), 6_000))
        assertEquals(20_000, ContinueMatch.position(np.copy(speed = 2f), 6_000))
        // A clock that went backwards doesn't rewind it.
        assertEquals(10_000, ContinueMatch.position(np, 0))
    }

    @Test
    fun startAtLinesUpFromTheEndWhenLengthsDiffer() {
        val np = song("A", "B", 200_000, pos = 50_000, at = 0)
        assertEquals(50_000, ContinueMatch.startAt(np, yt("A", "B", 200_000), 0))
        // The video has a 1.8 s intro: the same distance from the end.
        assertEquals(51_800, ContinueMatch.startAt(np, yt("A", "B", 201_800), 0))
        // Never right at the end.
        assertEquals(195_000, ContinueMatch.startAt(np.copy(positionMs = 199_900), yt("A", "B", 200_000), 0))
    }

    @Test
    fun queryIsArtistAndSong() {
        assertEquals("Queen Bohemian Rhapsody", ContinueMatch.query(bohemian))
        assertEquals("Luis Fonsi Despacito", ContinueMatch.query(song("Despacito (feat. Daddy Yankee)", "Luis Fonsi, Daddy Yankee", 1)))
    }

    @Test
    fun sessionLimits() {
        var now = 0L
        val s = ContinueSession { now }
        assertTrue(s.mayOffer("a"))
        s.shown("a")
        // Once per session, even for another song.
        assertFalse(s.mayOffer("b"))
        s.background(); now += 10 * 60_000; s.foreground()
        assertFalse(s.mayOffer("b"))
        // 30 minutes away: a new session.
        s.background(); now += 31 * 60_000; s.foreground()
        assertTrue(s.mayOffer("b"))
        // The same play isn't offered twice in a session.
        val t = ContinueSession { now }
        t.shown("a")
        t.background(); now += 31 * 60_000; t.foreground()
        assertTrue(t.mayOffer("a"))
    }

    @Test
    fun twoDismissalsEndTheSession() {
        val s = ContinueSession { 0L }
        s.dismissed()
        assertTrue(s.mayOffer("x"))
        s.dismissed()
        assertFalse(s.mayOffer("x"))
    }

    @Test
    fun theArtistsOwnUploadBeatsAReupload() {
        // As Spotify reports it: every artist. (With "Daft Punk" alone the ft. credit means no match.)
        val np = NowPlaying("com.spotify.music", "Spotify", "Get Lucky", "Daft Punk, Pharrell Williams, Nile Rodgers", 248_413, 60_000, 0)
        val r = listOf(
            FoundTrack("Daft Punk - Get Lucky (Official Video) feat. Pharrell Williams and Nile Rodgers", "convar HUN", 248_000, "CCHdMIEGaaM"),
            FoundTrack("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers", "Daft Punk", 249_000, "5NV6Rdv1a3I"),
            FoundTrack("Daft Punk - Get Lucky (Lyrics) ft. Pharrell Williams, Nile Rodgers", "7clouds", 246_000, "5glDAaCaazc"),
        )
        assertEquals("5NV6Rdv1a3I", ContinueMatch.best(np, r)?.videoId)
        assertNull(ContinueMatch.best(np.copy(artist = "Daft Punk"), r))
    }
}
