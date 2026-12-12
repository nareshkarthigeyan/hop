package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatItem
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine
import social.hop.data.model.JamInvite
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.jam.JamArt
import social.hop.jam.JamMode
import social.hop.jam.JamPanel
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.JamInviteCard
import social.hop.ui.jam.JamMiniBar
import social.hop.ui.jam.JamsEndedRow
import social.hop.ui.jam.rememberJamPlayerMotion

/**
 * The Jam player (#91) without an emulator: the split, the full player in both modes and for
 * several crowds, the move between them, the mini-player, and a DM with Jams in it. Fake state
 * throughout ([social.hop.jam.JamManager.preview]); the YouTube picture is its thumbnail, as the
 * player shows before the video starts.
 */
class JamShowcaseTest : ScreenshotTest() {
    private companion object {
        /** Each person's mascot colour pair (the avatar seed's first byte; see StageColors). */
        val PAIRS = listOf(6, 0, 4, 9, 2, 14, 22, 10)

        /** A small phone, 360 x 640 dp. */
        const val SMALL_PHONE = "w360dp-h640dp-port-420dpi"
    }

    private val now = 1_765_400_000_000L
    private val names = listOf("You", "Maya Fern", "Kenji Oak", "Aria Stone", "Leo Brook", "Ivy Moss", "Noor Vale", "Sam Reed")

    private fun person(i: Int): Profile = TestData.person(names[i].substringBefore(' ').lowercase(), names[i], hop = if (i == 0) 0 else 1)
        .copy(avatarSeed = ByteArray(32) { if (it == 0) PAIRS[i].toByte() else ((it * 37 + i * 71 + 13) and 0xFF).toByte() })

    private val songs = listOf(
        Triple("kJQP7kiw5Fk", "Despacito", "Luis Fonsi"),
        Triple("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen"),
        Triple("09R8_2nJtjg", "Sugar", "Maroon 5"),
        Triple("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars"),
        Triple("hTWKbfoikeg", "Smells Like Teen Spirit", "Nirvana"),
    )

    private fun jam(listeners: Int, playing: Boolean = true) = Jam(
        room = "room1",
        chat = "@maya.ed25519",
        title = "Friday night",
        host = person(0),
        amHost = true,
        members = List(listeners) { person(it) },
        queue = songs.mapIndexed { i, (id, title, artist) -> JamTrack(i + 1, id, title, artist, 215_000L, person(i % listeners)) },
        current = 2,
        playing = playing,
        positionMs = 84_000,
        atMs = now,
        rev = 1,
        connected = true,
    )

    private val chat = listOf(
        "Maya Fern" to "this one never gets old",
        "You" to "queued Queen next",
        "Kenji Oak" to "turn it up!!",
        "Aria Stone" to "who added Nirvana 😂",
        "Maya Fern" to "me, obviously",
        "Kenji Oak" to "skip after this one?",
    ).mapIndexed { i, (who, text) ->
        val p = person(names.indexOf(who))
        JamChatLine(i.toLong(), p, who == "You", text, now - (6 - i) * 40_000)
    }

    private fun thumbnails() {
        for ((i, s) in songs.withIndex()) {
            val bmp = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
            val colors = listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A, 0xFF6B4E2E, 0xFF35355E)
            Canvas(bmp).drawPaint(
                Paint().apply {
                    shader = LinearGradient(0f, 0f, 480f, 360f, colors[i].toInt(), 0xFFE8A87C.toInt(), Shader.TileMode.CLAMP)
                },
            )
            JamArt.put(s.first, bmp)
        }
    }

    /** The app's container on the demo backend, holding [jam] and [lines]. */
    /** This phone's media volume at 60%, as it would be read on open. */
    private fun volume() {
        val audio = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.media.AudioManager::class.java)
        val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (max * 0.6f).toInt(), 0)
    }

    private fun container(jam: Jam?, lines: List<JamChatLine> = emptyList(), tab: JamPanel = JamPanel.Queue, mode: JamMode = JamMode.Music, seen: Int = lines.size): AppContainer {
        thumbnails()
        volume()
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        c.jam.preview(jam, lines)
        c.jam.peekTab.value = tab
        c.jam.mode.value = mode
        c.jam.chatSeen.value = seen
        return c
    }

    @Composable
    private fun Player(c: AppContainer, j: Jam, mode: JamMode, fraction: Float) {
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
            JamFullPlayer(c.jam, j, null, mode, now, active = false, motion = rememberJamPlayerMotion(), fraction = fraction)
        }
    }

    private fun player(name: String, c: AppContainer, fraction: Float, frame: Frame = Frame.Phone) {
        val j = c.jam.jam.value!!
        val mode = c.jam.mode.value
        shots(name, frame) { Player(c, j, mode, fraction) }
    }

    @Test fun splitUpNextVideo() = player("jam-split-up-next-video", container(jam(4), mode = JamMode.Video), 0f)
    @Test fun splitUpNextAudio() = player("jam-split-up-next-audio", container(jam(4)), 0f)
    @Test fun splitChat() = player("jam-split-chat", container(jam(4), chat, JamPanel.Chat), 0f)

    @Test fun fullAudio1() = player("jam-full-audio-1", container(jam(1)), 1f)
    @Test fun fullAudio2() = player("jam-full-audio-2", container(jam(2)), 1f)
    @Test fun fullAudio4() = player("jam-full-audio-4", container(jam(4), chat, seen = 2), 1f)
    @Test fun fullAudio8() = player("jam-full-audio-8", container(jam(8)), 1f)
    @Test fun fullVideo() = player("jam-full-video", container(jam(4), mode = JamMode.Video), 1f)

    // A small phone (360 x 640 dp): nothing clips, the stage gives way first.
    @Config(qualifiers = SMALL_PHONE)
    @Test fun smallFullVideo() = player("jam-small-full-video", container(jam(4), mode = JamMode.Video), 1f, Frame.Screen(360, 640))
    @Config(qualifiers = SMALL_PHONE)
    @Test fun smallFullAudio() = player("jam-small-full-audio-4", container(jam(4)), 1f, Frame.Screen(360, 640))
    @Config(qualifiers = SMALL_PHONE)
    @Test fun smallSplit() = player("jam-small-split", container(jam(4)), 0f, Frame.Screen(360, 640))

    @Test fun transition30() = player("jam-transition-30", container(jam(4)), 0.3f)
    @Test fun transition60() = player("jam-transition-60", container(jam(4)), 0.6f)

    @Test
    fun miniPlayer() {
        val c = container(jam(4))
        shots("jam-mini-player") {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.statusBarsPadding()) { HopTopBar("Messages") }
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 24.dp)) { JamMiniBar(showVideo = false) }
                }
            }
        }
    }

    @Test
    fun dmWithJams() {
        val live = jam(2)
        val c = container(live)
        val maya = person(1)
        val invite = JamInvite(live.chat, live.room, live.title, person(0), ended = false, joined = true)
        val item = ChatItem("inv", person(0), fromMe = true, ts = now - 300_000, text = null, jam = invite)
        shots("jam-dm") {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                Column(Modifier.fillMaxSize().statusBarsPadding()) {
                    HopTopBar(maya.name, onBack = {})
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        // Two earlier Jams, folded into one quiet line.
                        JamsEndedRow(2, now - 26 * 3_600_000L, listOf(4, 7).map { social.hop.jam.JamLog("l$it", live.chat, live.title, now, now, emptyList(), songs = it) })
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.CenterEnd) {
                            JamInviteCard(item, invite)
                        }
                    }
                }
            }
        }
    }
}
