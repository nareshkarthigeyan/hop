@file:Suppress("StateFlowValueCalledInComposition") // screenshot fixtures: fixed state, read once

package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.jam.JamArt
import social.hop.jam.JamKeepGoing
import social.hop.jam.MusicLibraryState
import social.hop.jam.PlayedSong
import social.hop.jam.Playlist
import social.hop.jam.PlaylistCards
import social.hop.jam.Song
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.AddHomeActions
import social.hop.ui.jam.AddHomeData
import social.hop.ui.jam.AddPage
import social.hop.ui.jam.AddSheetContent
import social.hop.ui.jam.AddToPlaylistContent
import social.hop.ui.jam.ImportFromLinkContent
import social.hop.ui.jam.ImportState
import social.hop.ui.jam.JamAddHome
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.JamPersonalSheetContent
import social.hop.ui.jam.LibrarySongActions
import social.hop.ui.jam.MusicLibraryContent
import social.hop.ui.jam.MusicTab
import social.hop.ui.jam.PlaylistCardView
import social.hop.ui.jam.PlaylistContent
import social.hop.ui.jam.SuggestedBlockContent
import social.hop.ui.jam.rememberJamPlayerMotion
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * #125: suggestions and the music library: the add sheet's sections (suggestions loading and
 * hidden), a playlist in it, picking several, Up next's Suggested block and Keep it going, the
 * Music page's tabs, a playlist, Add to playlist, Import from link, Start with a playlist, and a
 * playlist card in a chat; light and dark, and on a small phone (360 dp) with large text (1.3).
 */
class MusicLibraryShots : ScreenshotTest() {
    private companion object {
        const val SMALL_PHONE = "w360dp-h640dp-port-420dpi"
    }

    private val now = 1_765_400_000_000L
    private val maya = TestData.person("maya", "Maya Fern", hop = 1)
    private val kenji = TestData.person("kenji", "Kenji Oak", hop = 1)

    private val catalog = listOf(
        Song("kJQP7kiw5Fk", "Despacito", "Luis Fonsi", 282_000),
        Song("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", 355_000),
        Song("09R8_2nJtjg", "Sugar", "Maroon 5", 235_000),
        Song("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars", 270_000),
        Song("hTWKbfoikeg", "Smells Like Teen Spirit", "Nirvana", 301_000),
        Song("5NV6Rdv1a3I", "Get Lucky", "Daft Punk, Pharrell Williams, Nile Rodgers", 369_000),
        Song("JGwWNGJdvx8", "Shape of You", "Ed Sheeran", 263_000),
        Song("RgKAFK5djSk", "See You Again (feat. Charlie Puth) from the Furious 7 soundtrack", "Wiz Khalifa", 237_000),
        Song("CevxZvSJLk8", "Roar", "Katy Perry", 269_000),
        Song("YQHsXMglC9A", "Hello", "Adele", 366_000),
        Song("lp-EO5I60KA", "Thinking Out Loud", "Ed Sheeran", 281_000),
        Song("60ItHLz5WEA", "Faded", "Alan Walker", 212_000),
        Song("pRpeEdMmmQ0", "Shake It Off", "Taylor Swift", 242_000),
        Song("hT_nvWreIhg", "Counting Stars", "OneRepublic", 283_000),
    )

    private fun art() {
        val colors = listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A, 0xFF6B4E2E, 0xFF35355E, 0xFF5E3552, 0xFF2E5E6B)
        catalog.forEachIndexed { i, s ->
            val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 320f, 180f, colors[i % colors.size].toInt(), 0xFFE8A87C.toInt(), Shader.TileMode.CLAMP) })
            JamArt.put(s.videoId, bmp)
        }
    }

    private fun playlist(id: String, name: String, from: Int, n: Int, source: String? = null) =
        Playlist(id, name, catalog.drop(from).take(n), now, now, source)

    private val roadTrip = playlist("p1", "Road trip", 0, 9, source = "PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG")
    private val library = MusicLibraryState(
        saved = catalog.drop(6).take(6),
        playlists = listOf(
            roadTrip,
            playlist("p2", "Sunday morning, slow and quiet", 4, 3),
            playlist("p3", "Gym", 8, 6),
            playlist("p4", "New", 0, 0),
        ),
        recent = listOf(
            PlayedSong(catalog[2], now - 60_000),
            PlayedSong(catalog[3], now - 120_000, "Maya Fern", byMe = false),
            PlayedSong(catalog[1], now - 300_000),
            PlayedSong(catalog[11], now - 900_000, "Kenji Oak", byMe = false),
            PlayedSong(catalog[12], now - 1_900_000),
        ),
    )
    private val suggestions = catalog.drop(5).take(6).map { it.toInput() }

    private fun jam(keepGoing: Boolean = false): Jam {
        val q = catalog.take(4).mapIndexed { i, s -> JamTrack(i + 1, s.videoId, s.title, s.artist, s.durationMs, if (i % 2 == 0) maya else kenji) } +
            catalog.drop(9).take(3).mapIndexed { i, s ->
                JamTrack(10 + i, s.videoId, s.title, JamKeepGoing.mark(s.toInput()).artist, s.durationMs, TestData.person("me", "You", hop = 0))
            }
        return Jam(
            room = "room1", chat = "@maya.ed25519", title = "Friday night", host = maya, amHost = keepGoing,
            members = listOf(maya, kenji), queue = q, current = 3, playing = true, positionMs = 84_000, atMs = now, rev = 1, connected = true,
        )
    }

    private fun container(lib: MusicLibraryState = library, j: Jam? = jam()): AppContainer {
        art()
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        c.music.save(lib.saved)
        lib.playlists.forEach { p -> c.music.createPlaylist(p.name, p.songs, p.source) }
        lib.recent.reversed().forEach { c.music.played(it.song, it.by, it.byMe) }
        if (j != null) c.jam.preview(j.copy(keepGoing = true))
        return c
    }

    @Composable
    private fun Large(scale: Float, content: @Composable () -> Unit) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale), content = content)
    }

    @Composable
    private fun With(c: AppContainer, content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now, content = content)

    /** A bottom sheet like HopSheet (a column that doesn't scroll; its lists do) over [behind]. */
    @Composable
    private fun Sheet(behind: @Composable () -> Unit = {}, sheet: @Composable ColumnScope.() -> Unit) {
        val c = HopTheme.colors
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(c.background)) { behind() }
            Box(Modifier.fillMaxSize().background(c.scrim))
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * 0.92f)
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(c.surface),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = Space.s).size(width = 36.dp, height = 4.dp).background(c.hairline, CircleShape))
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.s, bottom = Space.xl), content = sheet)
            }
        }
    }

    @Composable
    private fun Player(c: AppContainer) = With(c) {
        JamFullPlayer(c.jam, c.jam.jam.value!!, null, c.jam.mode.value, now, active = false, motion = rememberJamPlayerMotion(), fraction = 0f)
    }

    @Composable
    private fun AddHome(
        c: AppContainer,
        page: AddPage = AddPage.Home,
        found: List<social.hop.data.model.JamTrackInput>? = suggestions,
        lib: MusicLibraryState = library,
        selection: Set<String>? = null,
        canControl: Boolean = true,
    ) = Sheet({ Player(c) }) {
        With(c) {
            AddSheetContent("", {}, canControl = canControl, home = {
                JamAddHome(
                    AddHomeData("Uptown Funk", found, lib, setOf(catalog[5].videoId), canControl),
                    AddHomeActions(),
                    page, {}, selection, {},
                    importRow = { ImportFromLinkContent("", {}, ImportState()) },
                )
            })
        }
    }

    // The add sheet with an empty field: Because <song>, playlists, saved, recent, friends.
    @Test fun addHome() { val c = container(); shots("music-add-home") { AddHome(c) } }

    @Test fun addHomeLoading() { val c = container(); shots("music-add-home-loading") { AddHome(c, found = null) } }

    // YouTube had nothing or couldn't be reached: the section is gone; a new phone has no library yet.
    @Test fun addHomeNoSuggestionsEmptyLibrary() { val c = container(MusicLibraryState()); shots("music-add-home-empty") { AddHome(c, found = emptyList(), lib = MusicLibraryState()) } }

    @Test fun addHomePlaylist() { val c = container(); shots("music-add-playlist") { AddHome(c, page = AddPage.OpenPlaylist(c.music.current.playlists.first().id), lib = c.music.current) } }

    @Test fun addHomeSelecting() {
        val c = container()
        shots("music-add-selecting") { AddHome(c, selection = setOf(suggestions[1].videoId, suggestions[3].videoId), canControl = false) }
    }

    @Test fun addHomeLibrary() { val c = container(); shots("music-add-library") { AddHome(c, page = AddPage.Library, lib = c.music.current) } }

    @Test fun addTypeahead() {
        val c = container()
        shots("music-add-typeahead") {
            Sheet({ Player(c) }) { With(c) { AddSheetContent("daft p", {}, canControl = true, typeahead = listOf("daft punk", "daft punk get lucky", "daft punk one more time")) } }
        }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun addHomeSmallLargeText() { val c = container(); shots("music-add-home-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { AddHome(c) } } }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun addPlaylistSmallLargeText() {
        val c = container()
        shots("music-add-playlist-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { AddHome(c, page = AddPage.OpenPlaylist(c.music.current.playlists[1].id), lib = c.music.current) } }
    }

    // Up next: Suggested and Keep it going (with control, without, loading); the queue's spark rows.
    @Test fun suggestedBlock() = shots("music-up-next-suggested", Frame.Component) {
        art()
        Column(Modifier.size(412.dp, 320.dp)) { SuggestedBlockContent(suggestions.take(3), loading = false, on = true, canControl = true) }
    }

    @Test fun suggestedBlockListener() = shots("music-up-next-suggested-listener", Frame.Component) {
        art()
        Column(Modifier.size(412.dp, 320.dp)) { SuggestedBlockContent(null, loading = true, on = false, canControl = false) }
    }

    @Test fun upNextWithSuggested() {
        val c = container()
        shots("music-up-next-queue") { Player(c) }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun suggestedSmallLargeText() = shots("music-up-next-suggested-small-text13", Frame.Screen(360, 640)) {
        art()
        Large(1.3f) { Column { SuggestedBlockContent(suggestions.take(3), loading = false, on = false, canControl = false) } }
    }

    // The Music page: its three tabs, empty and full.
    private val actions = LibrarySongActions(inJam = false)

    @Test fun librarySaved() { art(); shots("music-library-saved") { MusicLibraryContent(library, MusicTab.Saved, {}, actions) } }

    @Test fun libraryPlaylists() {
        art()
        shots("music-library-playlists") { MusicLibraryContent(library, MusicTab.Playlists, {}, actions, importRow = { ImportFromLinkContent("", {}, ImportState()) }) }
    }

    @Test fun libraryRecent() { art(); shots("music-library-recent") { MusicLibraryContent(library, MusicTab.Recent, {}, actions) } }

    @Test fun libraryEmpty() { shots("music-library-empty") { MusicLibraryContent(MusicLibraryState(), MusicTab.Saved, {}, actions) } }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun libraryPlaylistsSmallLargeText() {
        art()
        shots("music-library-playlists-small-text13", Frame.Screen(360, 640)) {
            Large(1.3f) { MusicLibraryContent(library, MusicTab.Playlists, {}, actions, importRow = { ImportFromLinkContent("https://music.youtube.com/playlist?list=PLx0", {}, ImportState(working = true, count = 200)) }) }
        }
    }

    @Test fun playlistPage() { art(); shots("music-playlist") { PlaylistContent(roadTrip, library, actions) } }

    @Test fun playlistPageInJam() { art(); shots("music-playlist-in-jam") { PlaylistContent(library.playlists[1], library, LibrarySongActions(inJam = true)) } }

    @Test fun playlistEmpty() { shots("music-playlist-empty") { PlaylistContent(library.playlists[3], library, actions) } }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun playlistSmallLargeText() { art(); shots("music-playlist-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { PlaylistContent(library.playlists[1], library, actions) } } }

    // Add to playlist, and Import from link (working, failed).
    @Test fun addToPlaylist() {
        art()
        shots("music-add-to-playlist") { Sheet { AddToPlaylistContent(listOf(catalog[3]), library.playlists, {}, {}) } }
    }

    @Test fun importStates() = shots("music-import-states", Frame.Component) {
        Column(Modifier.size(412.dp, 360.dp)) {
            ImportFromLinkContent("", {}, ImportState())
            ImportFromLinkContent("https://www.youtube.com/playlist?list=PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG", {}, ImportState(working = true, count = 312), modifier = Modifier.padding(top = 16.dp))
            ImportFromLinkContent("https://example.com/list", {}, ImportState(error = "Paste a link to a YouTube or YouTube Music playlist"), modifier = Modifier.padding(top = 16.dp))
        }
    }

    // Start a Jam with a playlist picked.
    @Test fun startWithPlaylist() {
        val c = container(j = null)
        shots("music-start-with-playlist") { With(c) { Box(Modifier.padding(20.dp)) { JamPersonalSheetContent(onDismiss = {}) } } }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun startWithPlaylistSmallLargeText() {
        val c = container(j = null)
        shots("music-start-with-playlist-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { With(c) { Box(Modifier.padding(20.dp)) { JamPersonalSheetContent(onDismiss = {}) } } } }
    }

    // A playlist card in a chat: from a friend (not saved, saved) and mine.
    private fun cardItem(fromMe: Boolean, p: Playlist = roadTrip): ChatItem {
        val author = if (fromMe) TestData.person("me", "You", hop = 0) else maya
        return ChatItem(
            id = "m1", author = author, fromMe = fromMe, ts = now, text = PlaylistCards.fallback(author.name, p), appCard = PlaylistCards.KIND,
            apps = listOf(ChatApp(author = author.feed, fromMe = fromMe, ts = now, seq = 1, kind = PlaylistCards.KIND, data = PlaylistCards.card(p))),
        )
    }

    @Test fun playlistCards() = shots("music-playlist-card", Frame.Component) {
        art()
        Column(Modifier.size(412.dp, 760.dp)) {
            val friend = cardItem(false)
            PlaylistCardView(friend, PlaylistCards.of(friend)!!, saved = false)
            val mine = cardItem(true, library.playlists[1])
            Box(Modifier.padding(top = 16.dp).fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { PlaylistCardView(mine, PlaylistCards.of(mine)!!, saved = true, inJam = true) }
            Box(Modifier.padding(top = 16.dp)) { PlaylistCardView(friend, PlaylistCards.of(friend)!!, saved = false, saving = true) }
        }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun playlistCardSmallLargeText() = shots("music-playlist-card-small-text13", Frame.Screen(360, 640)) {
        art()
        Large(1.3f) { Box(Modifier.padding(16.dp)) { val i = cardItem(false); PlaylistCardView(i, PlaylistCards.of(i)!!, saved = false) } }
    }

}
