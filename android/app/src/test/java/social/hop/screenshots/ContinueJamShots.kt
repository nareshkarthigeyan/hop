package social.hop.screenshots

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.data.model.LiveJam
import social.hop.data.model.LiveJamKind
import social.hop.jam.ContinueOffer
import social.hop.jam.FoundTrack
import social.hop.jam.NowPlaying
import social.hop.ui.TestData
import social.hop.ui.jam.ContinueActions
import social.hop.ui.jam.ContinueJamCard
import social.hop.ui.jam.ContinueJamSheetContent
import social.hop.ui.theme.HopTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip

/**
 * #116 Continue in Jam's nudge card and its sheet: no Jam on, a friend's Jam on, in my Jam; light
 * and dark, and on a small phone (320 dp) with large text (1.3) and a long title. Nothing may be cut off.
 */
class ContinueJamShots : ScreenshotTest() {
    private val maya = TestData.person("maya", "Maya Fern", hop = 1)
    private val song = NowPlaying("com.spotify.music", "Spotify", "Get Lucky", "Daft Punk, Pharrell Williams, Nile Rodgers", 248_413, 60_000, 0)
    private val long = song.copy(
        title = "Bohemian Rhapsody - Remastered 2011 (Live at Wembley Stadium, 12th July 1986)",
        artist = "Queen",
        durationMs = 354_320,
    )
    private val video = FoundTrack("Get Lucky", "Daft Punk - Topic", 248_000, "CCHdMIEGaaM")
    private val live = LiveJam("r", "Sunday", "Never · Rick", listOf(maya), maya, LiveJamKind.Personal, "", null, maya.feed)

    private val start = ContinueOffer(song, video, ContinueOffer.Target.Start)
    private val join = ContinueOffer(song, video, ContinueOffer.Target.Join(live))
    private val mine = ContinueOffer(song, video, ContinueOffer.Target.Mine(true))

    @Composable
    private fun Cards(vararg offers: ContinueOffer) = Column(Modifier.padding(vertical = 8.dp)) {
        offers.forEach { ContinueJamCard(it, ContinueActions(), onMore = {}) }
    }

    /** The sheet behind the chevron, drawn as it sits in the bottom sheet. */
    @Composable
    private fun Sheet(o: ContinueOffer) = Column(
        Modifier.padding(top = 24.dp).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
            .background(HopTheme.colors.surface).padding(horizontal = 20.dp, vertical = 16.dp),
    ) { ContinueJamSheetContent(o, ContinueActions()) }

    /** Text at 1.3. */
    @Composable
    private fun Large(content: @Composable () -> Unit) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 1.3f)) { content() }
    }

    @Test
    fun cards() = shots("continue-jam", Frame.Screen(412, 300)) { Cards(start, join, mine) }

    @Test
    fun smallPhoneLargeText() {
        val longs = arrayOf(start.copy(playing = long), join.copy(playing = long), mine.copy(playing = long))
        shot("continue-jam-small-large-text-light", frame = Frame.Screen(320, 720)) { Large { Cards(*longs) } }
        shot("continue-jam-small-large-text-dark", dark = true, frame = Frame.Screen(320, 720)) { Large { Cards(*longs) } }
    }

    @Test
    fun sheets() {
        shots("continue-jam-sheet-start", Frame.Screen(412, 400)) { Sheet(start) }
        shots("continue-jam-sheet-join", Frame.Screen(412, 440)) { Sheet(join) }
        shots("continue-jam-sheet-mine", Frame.Screen(412, 380)) { Sheet(mine) }
        shot("continue-jam-sheet-join-small-large-text", frame = Frame.Screen(320, 560)) { Large { Sheet(join.copy(playing = long)) } }
    }
}
