@file:Suppress("StateFlowValueCalledInComposition") // screenshot fixtures: fixed state, read once

package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import org.junit.Test
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput
import social.hop.data.model.Profile
import social.hop.jam.JamArt
import social.hop.jam.JamMode
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.AddSheetContent
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.JamFullscreen
import social.hop.ui.jam.JamLeaveContent
import social.hop.ui.jam.JamSearch
import social.hop.ui.jam.rememberJamPlayerMotion
import social.hop.ui.jam.FullscreenButton
import social.hop.ui.jam.JamSlot
import social.hop.ui.jam.JamVideoArea
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier

/**
 * The 0.9.1 Jam player fixes (#124): the full-screen button on the video (and the thumbnail
 * with a loader before the first frame), full screen sideways with its controls, Leave in the
 * player's top bar and its sheet, the song search's choices, and a long host name; on a small
 * phone (360 dp) with large text (1.3) too.
 */
class JamPlayerFixShots : ScreenshotTest() {
    private companion object {
        const val SMALL_PHONE = "w360dp-h640dp-port-420dpi"
        const val SIDEWAYS = "w800dp-h360dp-land-420dpi"
    }

    private val now = 1_765_400_000_000L
    private val names = listOf("You", "Maya Fern", "Kenji Oak", "Aria Stone")

    private fun person(i: Int, name: String = names[i]): Profile =
        TestData.person(name.substringBefore(' ').lowercase(), name, hop = if (i == 0) 0 else 1)
            .copy(avatarSeed = ByteArray(32) { ((it * 37 + i * 71 + 13) and 0xFF).toByte() })

    private val songs = listOf(
        Triple("kJQP7kiw5Fk", "Despacito", "Luis Fonsi"),
        Triple("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen"),
        Triple("09R8_2nJtjg", "Sugar", "Maroon 5"),
        Triple("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars"),
        Triple("hTWKbfoikeg", "Smells Like Teen Spirit", "Nirvana"),
    )

    private val results = listOf(
        JamTrackInput("5NV6Rdv1a3I", "Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers", "Daft Punk", 369_000),
        JamTrackInput("h5EofwRzit0", "Get Lucky (Radio Edit)", "Daft Punk - Topic", 248_000),
        JamTrackInput("4D7u5KF7SP8", "Daft Punk - Get Lucky (Live at the Grammys 2014)", "Grammy Awards", 421_000),
        JamTrackInput("NV-3s2wwC8c", "Get Lucky but it's lofi", "Chill Covers", 192_000),
    )

    private fun art(id: String, i: Int) {
        val bmp = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
        val colors = listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A, 0xFF6B4E2E, 0xFF35355E)
        Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 480f, 360f, colors[i % colors.size].toInt(), 0xFFE8A87C.toInt(), Shader.TileMode.CLAMP) })
        JamArt.put(id, bmp)
    }

    private fun jam(amHost: Boolean = true, host: Profile = person(0), listeners: Int = 4) = Jam(
        room = "room1",
        chat = "@maya.ed25519",
        title = "Friday night",
        host = host,
        amHost = amHost,
        members = (if (amHost) emptyList() else listOf(host)) + List(listeners) { person(it) },
        queue = songs.mapIndexed { i, (id, title, artist) -> JamTrack(i + 1, id, title, artist, 215_000L, person(i % listeners)) },
        current = 2,
        playing = true,
        positionMs = 84_000,
        atMs = now,
        rev = 1,
        connected = true,
    )

    private fun container(j: Jam, mode: JamMode = JamMode.Video): AppContainer {
        songs.forEachIndexed { i, s -> art(s.first, i) }
        results.forEachIndexed { i, r -> art(r.videoId, i + 2) }
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        c.jam.preview(j)
        c.jam.mode.value = mode
        return c
    }

    @Composable
    private fun Large(scale: Float, content: @Composable () -> Unit) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, scale), content = content)
    }

    @Composable
    private fun Player(c: AppContainer, fraction: Float = 0f) {
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
            JamFullPlayer(c.jam, c.jam.jam.value!!, null, c.jam.mode.value, now, active = false, motion = rememberJamPlayerMotion(), fraction = fraction)
        }
    }

    // 1. The full-screen button on the video (playing: no loader over it).
    @Test fun videoWithFullscreenButton() = shots("jam-fix-video-fullscreen-button") { Player(container(jam())) }

    // 5. A joiner's player before its first frame: the thumbnail with a small loader.
    @Test fun videoLoading() {
        val c = container(jam())
        val id = c.jam.jam.value!!.currentTrack!!.videoId
        shots("jam-fix-video-loading") {
            JamVideoArea(
                null, JamSlot.Screen, active = false,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                videoId = id, playing = true, loading = true,
                overlay = { FullscreenButton {} },
            )
        }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun videoSmallLargeText() = shots("jam-fix-video-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { Player(container(jam())) } }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun fullSmallLargeText() = shots("jam-fix-full-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { Player(container(jam()), 1f) } }

    @Config(qualifiers = SMALL_PHONE)
    @Test fun audioSmallLargeText() = shots("jam-fix-audio-small-text13", Frame.Screen(360, 640)) { Large(1.3f) { Player(container(jam(), JamMode.Music), 1f) } }

    // 2. Full screen, sideways, with its controls up.
    @Config(qualifiers = SIDEWAYS)
    @Test fun fullscreen() {
        val c = container(jam())
        shot("jam-fix-fullscreen-landscape", dark = true, frame = Frame.Screen(800, 360)) {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                JamFullscreen(c.jam, c.jam.jam.value!!, null, now, autoHide = false)
            }
        }
    }

    @Config(qualifiers = SIDEWAYS)
    @Test fun fullscreenNoControl() {
        val c = container(jam(amHost = false, host = person(1, "Maya Fern")).copy(control = social.hop.data.model.JamControlMode.HostOnly, canControl = false))
        shot("jam-fix-fullscreen-landscape-listener", dark = true, frame = Frame.Screen(800, 360)) {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                Large(1.3f) { JamFullscreen(c.jam, c.jam.jam.value!!, null, now, autoHide = false) }
            }
        }
    }

    // 3. Leaving: the host with others listening is asked.
    @Test
    fun leaveSheet() {
        val c = container(jam())
        shots("jam-fix-leave-sheet") {
            SheetShot({ Player(c) }) { JamLeaveContent(c.jam.jam.value!!, {}, {}, {}) }
        }
    }

    // 4. Song search: the choices, while it looks, and nothing found.
    @Test
    fun searchResults() {
        val c = container(jam())
        shots("jam-fix-search-results") {
            SheetShot({ Player(c) }) { AddSheetContent("get lucky", {}, canControl = true, search = JamSearch("get lucky", results)) }
        }
    }

    @Config(qualifiers = SMALL_PHONE)
    @Test
    fun searchResultsSmallLargeText() {
        val c = container(jam())
        shots("jam-fix-search-results-small-text13", Frame.Screen(360, 640)) {
            Large(1.3f) { SheetShot({ Player(c) }) { AddSheetContent("get lucky", {}, canControl = true, search = JamSearch("get lucky", results)) } }
        }
    }

    @Test
    fun searchLoading() {
        val c = container(jam())
        shot("jam-fix-search-loading") {
            SheetShot({ Player(c) }) { AddSheetContent("get lucky", {}, canControl = true, search = JamSearch("get lucky")) }
        }
    }

    @Test
    fun searchEmpty() {
        val c = container(jam())
        shot("jam-fix-search-empty") {
            SheetShot({ Player(c) }) { AddSheetContent("qwzxv blorp", {}, canControl = true, search = JamSearch("qwzxv blorp", emptyList())) }
        }
    }

    // 5. A long host name: the whole name, cut only at the end.
    @Config(qualifiers = SMALL_PHONE)
    @Test
    fun longHostName() {
        val host = person(1, "Round Robin Wilhelmina Fitzgerald")
        shots("jam-fix-long-host-name", Frame.Screen(360, 640)) { Player(container(jam(amHost = false, host = host))) }
    }

    @Test
    fun longHostNameWide() {
        val host = person(1, "Round Robin")
        shot("jam-fix-host-name-two-words") { Player(container(jam(amHost = false, host = host))) }
    }
}
