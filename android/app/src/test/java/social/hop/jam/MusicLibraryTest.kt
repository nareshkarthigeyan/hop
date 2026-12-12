package social.hop.jam

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #125: the music library on this phone: saved songs, playlists, Recently played, import, the file. */
class MusicLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000L
    private var ids = 0
    private fun library(store: MusicLibrary.Store = MusicLibrary.Store.Memory()) =
        MusicLibrary(store, clock = { now }, newId = { "p${++ids}" })

    private fun song(i: Int, artist: String = "Artist $i") = Song("video%06d".format(i).take(11), "Song $i", artist, i * 1000L)

    @Test
    fun savingIsAToggleNewestFirst() {
        val lib = library()
        assertTrue(lib.toggleSave(song(1)))
        lib.save(listOf(song(2), song(3), song(1)))
        assertEquals(listOf(3, 2, 1).map { song(it).videoId }, lib.current.saved.map { it.videoId })
        assertTrue(lib.isSaved(song(2).videoId))
        assertFalse(lib.toggleSave(song(2)))
        assertFalse(lib.isSaved(song(2).videoId))
    }

    @Test
    fun aSuggestionsMarkIsNeverKept() {
        val lib = library()
        lib.save(listOf(song(1, "Daft Punk" + JamKeepGoing.MARK)))
        assertEquals("Daft Punk", lib.current.saved[0].artist)
    }

    @Test
    fun playlistsAreMadeRenamedReorderedAndRemoved() {
        val lib = library()
        val p = lib.createPlaylist("  Road   trip ", listOf(song(1), song(2)))!!
        assertEquals("Road trip", p.name)
        // Names stay apart.
        assertEquals("road trip 2", lib.createPlaylist("road trip")!!.name)
        assertEquals(2, lib.addToPlaylist(p.id, listOf(song(2), song(3), song(4), song(3))))
        assertEquals((1..4).map { song(it).videoId }, lib.current.playlist(p.id)!!.songs.map { it.videoId })
        lib.move(p.id, 3, 0)
        assertEquals(listOf(4, 1, 2, 3).map { song(it).videoId }, lib.current.playlist(p.id)!!.songs.map { it.videoId })
        lib.removeFromPlaylist(p.id, 1)
        assertEquals(listOf(4, 2, 3).map { song(it).videoId }, lib.current.playlist(p.id)!!.songs.map { it.videoId })
        now = 5_000
        lib.rename(p.id, "Drive")
        assertEquals("Drive", lib.current.playlist(p.id)!!.name)
        assertEquals(5_000L, lib.current.playlist(p.id)!!.updatedAt)
        lib.rename(p.id, "   ")
        assertEquals("Drive", lib.current.playlist(p.id)!!.name)
        assertEquals("Drive · 3 videos", lib.current.playlist(p.id)!!.summary)
        lib.deletePlaylist(p.id)
        assertNull(lib.current.playlist(p.id))
        assertEquals(1, lib.current.playlists.size)
    }

    @Test
    fun recentlyPlayedKeepsTheLast200OnceEach() {
        val lib = library()
        for (i in 1..250) {
            now += 1_000
            lib.played(song(i % 210 + 1), by = if (i % 2 == 0) "Maya" else "", byMe = i % 2 != 0)
        }
        val r = lib.current.recent
        assertEquals(MusicLibrary.MAX_RECENT, r.size)
        assertEquals(r.size, r.map { it.song.videoId }.toSet().size)
        // Most recent first.
        assertEquals(song(250 % 210 + 1).videoId, r[0].song.videoId)
        assertTrue(lib.current.fromFriends.all { !it.byMe && it.by == "Maya" })
        // The same song twice in a row is one entry.
        lib.played(song(41))
        lib.played(song(41))
        assertEquals(song(41).videoId, lib.current.recent[0].song.videoId)
        assertEquals(MusicLibrary.MAX_RECENT, lib.current.recent.size)
    }

    @Test
    fun itAllSurvivesARestart() {
        val file = java.io.File(tmp.root, "music_library.json")
        val lib = library(MusicLibrary.Store.FileStore(file))
        lib.save(listOf(song(1), song(2)))
        val p = lib.createPlaylist("Focus", listOf(song(3)), source = "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")!!
        lib.played(song(4), by = "Kenji", byMe = false)
        val again = library(MusicLibrary.Store.FileStore(file))
        assertEquals(lib.current, again.current)
        assertEquals("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI", again.current.playlist(p.id)!!.source)
        assertEquals("Kenji", again.current.recent[0].by)
    }

    @Test
    fun aBrokenFileIsAnEmptyLibraryAndBadEntriesAreSkipped() {
        val file = java.io.File(tmp.root, "music_library.json")
        file.writeText("not json")
        assertEquals(MusicLibraryState(), library(MusicLibrary.Store.FileStore(file)).current)
        file.writeText("""{"saved":[{"id":"short"},{"id":"kJQP7kiw5Fk","t":"Despacito","a":"Luis Fonsi","d":282000}],"playlists":[{"name":"no id"}],"recent":[7]}""")
        val s = library(MusicLibrary.Store.FileStore(file)).current
        assertEquals(listOf("kJQP7kiw5Fk"), s.saved.map { it.videoId })
        assertTrue(s.playlists.isEmpty())
        assertTrue(s.recent.isEmpty())
    }

    @Test
    fun importMakesAPlaylistOfTheWholeList() = runBlocking {
        val page = javaClass.classLoader!!.getResource("jam/yt_browse_playlist.json")!!.readText()
        val cont = javaClass.classLoader!!.getResource("jam/yt_playlist_continuation_3.json")!!.readText()
        val r = JamResolver(
            fetch = { null },
            post = { _, body -> if (org.json.JSONObject(body).has("continuation")) cont else page },
            io = kotlinx.coroutines.Dispatchers.Unconfined,
        )
        val lib = library()
        var seen = 0
        val p = lib.import(JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"), r) { seen = it }
        assertEquals("Popular Music Videos", p.name)
        assertTrue(p.songs.size > 8)
        assertEquals(p.songs.size, seen)
        assertEquals("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI", p.source)
        assertNotNull(lib.current.playlist(p.id))
    }

    @Test
    fun aPrivatePlaylistSaysSo() = runBlocking {
        val r = JamResolver(fetch = { "<html></html>" }, post = { _, _ -> null }, io = kotlinx.coroutines.Dispatchers.Unconfined)
        val e = runCatching { library().import(JamSource.YouTubePlaylist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"), r) }.exceptionOrNull()
        assertTrue(e is JamResolveException)
        assertEquals("That playlist is empty or private", e!!.message)
    }

    @Test
    fun aPlaylistCardFitsACardAndReadsBack() {
        val many = (1..200).map { Song("v%010d".format(it), "A fairly long song title number $it", "Some Artist", 200_000) }
        val p = Playlist("p1", "Road trip", many, 0, 0)
        val data = PlaylistCards.card(p)
        assertTrue(data.toByteArray().size <= social.hop.data.model.ChatAppKind.MAX_DATA)
        val back = PlaylistCards.read(data)!!
        assertEquals("Road trip", back.name)
        assertEquals(200, back.count)
        assertFalse(back.complete)
        assertEquals(many.take(back.songs.size), back.songs)
        assertEquals("Road trip · 200 videos", back.summary)
        // Older apps: the name and count, and a link that plays the first songs.
        val text = PlaylistCards.fallback("Maya", p)
        assertEquals("Maya shared a playlist: Road trip · 200 videos", text.lines()[0])
        assertTrue(text.lines()[1].startsWith("https://www.youtube.com/watch_videos?video_ids=v0000000001,"))
        assertEquals(PlaylistCards.LINK_SONGS, text.lines()[1].substringAfter("=").split(',').size)
        // An imported one links to its YouTube playlist instead.
        assertEquals(
            "https://music.youtube.com/playlist?list=PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI",
            PlaylistCards.fallback("Maya", p.copy(source = "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")).lines()[1],
        )
        val small = PlaylistCards.read(PlaylistCards.card(p.copy(songs = many.take(3))))!!
        assertTrue(small.complete)
        assertEquals("Road trip · 3 videos", small.summary)
    }

    @Test
    fun aSavedCardShowsAsSaved() {
        val many = (1..200).map { Song("v%010d".format(it), "A fairly long song title number $it", "Some Artist", 200_000) }
        val card = PlaylistCards.read(PlaylistCards.card(Playlist("p1", "Road trip", many, 0, 0, "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")))!!
        val lib = library()
        assertFalse(social.hop.ui.jam.isSaved(lib.current, card))
        // YouTube gave this phone the playlist in another order: still the same one.
        lib.createPlaylist(card.name, card.songs.reversed().drop(3), card.source)
        assertTrue(social.hop.ui.jam.isSaved(lib.current, card))
        // Made on a phone (no source): the name and first songs say it.
        val mine = PlaylistCards.read(PlaylistCards.card(Playlist("p2", "Gym", many.take(5), 0, 0)))!!
        assertFalse(social.hop.ui.jam.isSaved(lib.current, mine))
        lib.createPlaylist(mine.name, mine.songs)
        assertTrue(social.hop.ui.jam.isSaved(lib.current, mine))
    }

    @Test
    fun aCardThatDoesntReadIsNull() {
        assertNull(PlaylistCards.read("nope"))
        assertNull(PlaylistCards.read("""{"t":"","s":[["kJQP7kiw5Fk","x","y",1]]}"""))
        assertNull(PlaylistCards.read("""{"t":"Empty","s":[]}"""))
        assertNull(PlaylistCards.read("""{"t":"Bad ids","s":[["x","y","z",1]]}"""))
        val odd = PlaylistCards.read("""{"t":"Odd","n":-4,"s":[["kJQP7kiw5Fk","Despacito","Luis Fonsi",99999999]]}""")!!
        assertEquals(1, odd.count)
        assertEquals(24 * 3600 * 1000L, odd.songs[0].durationMs)
    }
}
