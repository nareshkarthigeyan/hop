package social.hop.jam

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.Jam
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamTrack
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.rememberJamPlayerMotion
import social.hop.ui.theme.HopTheme

/** #129: the shuffle button shows the room's shuffle to everyone in it. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-420dpi", application = Application::class)
class JamShuffleButtonTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = 1_765_400_000_000L
    private val me = TestData.person("me", "You", hop = 0)
    private val maya = TestData.person("maya", "Maya", hop = 1)
    private val shuffled = Jam(
        room = "room1", chat = "", title = "Friday", host = maya, amHost = false, members = listOf(maya, me),
        queue = (1..4).map { JamTrack(it, "video%06d".format(it), "Song $it", "Artist", 215_000, maya) },
        current = 1, playing = false, positionMs = 0, atMs = now, rev = 1, connected = true, shuffle = true,
    )

    @Test
    fun aShuffledRoomLooksShuffledToSomeoneWithoutControl() {
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        var j by mutableStateOf(shuffled.copy(canControl = true))
        compose.setContent {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                HopTheme(darkTheme = false, reducedMotion = true) {
                    JamFullPlayer(c.jam, j, null, JamMode.Music, now, active = false, motion = rememberJamPlayerMotion(), fraction = 1f)
                }
            }
        }
        val withControl = backdrop()

        j = shuffled.copy(canControl = false, control = JamControlMode.HostOnly)
        compose.waitForIdle()
        assertEquals("lit for everyone, not only for those who may turn it off", withControl, backdrop())
    }

    /** The colour behind the shuffle icon: above it, inside the button's round highlight. */
    private fun backdrop(): Int {
        compose.waitForIdle()
        val at = compose.onNodeWithTag("jam-shuffle").fetchSemanticsNode().boundsInWindow
        val window = compose.activity.window.decorView
        val drawn = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { window.draw(Canvas(drawn)) }
        return drawn.getPixel(at.center.x.toInt(), (at.top + at.height / 10).toInt())
    }
}
