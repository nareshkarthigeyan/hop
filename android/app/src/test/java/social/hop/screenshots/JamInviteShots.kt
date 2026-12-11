@file:Suppress("StateFlowValueCalledInComposition") // screenshot fixtures: fixed state, read once

package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatItem
import social.hop.data.model.Group
import social.hop.data.model.Jam
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamInvite
import social.hop.data.model.JamLinkPreview
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.jam.JamArt
import social.hop.jam.JamInviteModel
import social.hop.jam.JamMode
import social.hop.jam.JamPanel
import social.hop.jam.JamSent
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.JamInviteActions
import social.hop.ui.jam.JamInviteCard
import social.hop.ui.jam.JamInviteContent
import social.hop.ui.jam.JamInviteUi
import social.hop.ui.jam.JamLinkContent
import social.hop.ui.jam.JamLinkState
import social.hop.ui.jam.rememberJamPlayerMotion

/**
 * #130: the Jam's Invite sheet (people in it, invited, picked; the link), a private Jam's People
 * panel and sheet, a private Jam's card in a chat, and opening a link from someone who isn't a
 * friend yet. Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.JamInviteShots'`.
 */
class JamInviteShots : ScreenshotTest() {
    private val now = 1_765_400_000_000L

    private fun person(i: Int, name: String): Profile =
        TestData.person(name.substringBefore(' ').lowercase(), name, hop = if (i == 0) 0 else 1)
            .copy(avatarSeed = ByteArray(32) { ((it * 37 + i * 71 + 13) and 0xFF).toByte() })

    private val me = person(0, "Sam Rivers").copy(isMe = true)
    private val maya = person(1, "Maya Fern")
    private val ama = person(2, "Ama Lee")
    private val theo = person(3, "Theo Park")
    private val kenji = person(4, "Kenji Oak")
    private val priya = person(5, "Priya Shah")
    private val rowan = person(6, "Rowan Hale")

    private fun group(id: String, name: String, members: List<Profile>) =
        Group(id, name, members, admin = maya.feed, lastText = null, lastTs = now, unread = 0, iAmMember = true)

    private val band = group("band", "Band practice", listOf(me, maya, theo, ama))
    private val climbing = group("climb", "Thursday climbing", listOf(me, kenji, priya, theo, rowan, ama))

    private val code = "hopj1." + "k7xq2mzr4tv5wn6ybs3dhc7fpl2ga6je".repeat(3)

    private val songs = listOf(
        Triple("kJQP7kiw5Fk", "Despacito", "Luis Fonsi"),
        Triple("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen"),
        Triple("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars"),
    )

    private fun art() = songs.forEachIndexed { i, (id) ->
        val bmp = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
        val colors = listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A)
        Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 480f, 360f, colors[i].toInt(), 0xFFE8A87C.toInt(), Shader.TileMode.CLAMP) })
        JamArt.put(id, bmp)
    }

    /** I host "Friday night", started in my chat with Maya; Ama is in it. */
    private fun jam(private: Boolean = false, canControl: Boolean = true) = Jam(
        room = "room1",
        chat = maya.feed,
        title = "Friday night",
        host = if (canControl) me else maya,
        amHost = canControl,
        members = if (canControl) listOf(me, ama) else listOf(maya, me, ama),
        queue = songs.mapIndexed { i, (id, title, artist) -> JamTrack(i + 1, id, title, artist, 215_000L, if (i % 2 == 0) me else ama) },
        current = 2,
        playing = true,
        positionMs = 84_000,
        atMs = now,
        rev = 1,
        connected = true,
        control = if (canControl) JamControlMode.Everyone else JamControlMode.HostOnly,
        canControl = canControl,
        isPrivate = private,
        canShare = !private && canControl,
    )

    private val targets = JamInviteModel.targets(
        friends = listOf(maya, ama, theo, kenji, priya),
        chats = listOf(social.hop.data.model.Conversation(rowan, "see you there", now, 0), social.hop.data.model.Conversation(maya, "jam?", now - 60_000, 0)),
        groups = listOf(band, climbing),
    )

    private fun ui(j: Jam, picked: List<String> = listOf(theo.feed, rowan.feed), query: String = "") = JamInviteUi(
        jam = j,
        model = JamInviteModel(targets, query, picked),
        invited = JamSent(j.room, setOf(band.id)).of(j),
        link = code.takeIf { j.canShare },
    )

    private fun container(j: Jam): AppContainer {
        art()
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        c.jam.preview(j)
        c.jam.mode.value = JamMode.Music
        c.jam.peekTab.value = JamPanel.People
        return c
    }

    @Composable
    private fun Player(c: AppContainer) {
        CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
            JamFullPlayer(c.jam, c.jam.jam.value!!, null, c.jam.mode.value, now, active = false, motion = rememberJamPlayerMotion(), fraction = 0f)
        }
    }

    /** The sheet: Rowan and Theo picked, Ama in the Jam, Maya (the Jam's chat) and the band invited; the link below. */
    @Test
    fun inviteSheet() {
        val c = container(jam())
        shots("jam-invite-sheet") { SheetShot({ Player(c) }) { JamInviteContent(ui(jam()), JamInviteActions()) } }
    }

    @Test
    fun inviteSheetSearching() {
        val c = container(jam())
        shot("jam-invite-sheet-search") { SheetShot({ Player(c) }) { JamInviteContent(ui(jam(), query = "th"), JamInviteActions()) } }
    }

    /** Private: no link, and the host can make it public from here. */
    @Test
    fun inviteSheetPrivate() {
        val c = container(jam(private = true))
        shots("jam-invite-sheet-private") { SheetShot({ Player(c) }) { JamInviteContent(ui(jam(private = true), picked = emptyList()), JamInviteActions()) } }
    }

    /** The People panel of a private Jam, for its host: Invite, the switch on Private, the lock by the name. */
    @Test
    fun peoplePrivateHost() = shots("jam-people-private-host") { Player(container(jam(private = true))) }

    @Test
    fun peoplePublicHost() = shot("jam-people-public-host") { Player(container(jam())) }

    /** Someone without control: the rule only, with its lock. */
    @Test
    fun peoplePrivateListener() = shot("jam-people-private-listener", dark = true) { Player(container(jam(private = true, canControl = false))) }

    /** A Jam made private, as its card shows in a chat to someone not in it. */
    @Test
    fun privateCard() {
        val c = AppContainer(null, FakeBackend(), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val invite = JamInvite(maya.feed, "room9", "Sunday reset", maya, ended = false, joined = false, isPrivate = true)
        val item = ChatItem("m1", maya, false, now, null, jam = invite)
        shots("jam-card-private", Frame.Component) {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) { JamInviteCard(item, invite) }
        }
    }

    private val preview = JamLinkPreview("room7", "Late set", rowan, friends = false, joined = false)

    /** A link from Rowan, who isn't a friend yet. */
    @Test
    fun linkAsk() = shots("jam-link-add-and-join") { JamLinkContent(JamLinkState.Ask(preview), {}, {}) }

    @Test
    fun linkJoining() = shot("jam-link-joining") { JamLinkContent(JamLinkState.Joining(preview), {}, {}) }

    @Test
    fun linkFailed() = shots("jam-link-failed") { JamLinkContent(JamLinkState.Failed(preview, "This Jam is private now."), {}, {}) }

    @Test
    fun linkInvalid() = shot("jam-link-invalid", dark = true) { JamLinkContent(JamLinkState.Invalid("That isn't a Hop Jam link. Ask for a new one."), {}, {}) }
}
