package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.Jam
import social.hop.data.model.JamCommand
import social.hop.data.model.JamControlMode
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.jam.JamSession.Control
import social.hop.jam.JamSession.Effect
import social.hop.jam.JamSession.State

/** The Jam's media session: what it shows, what its buttons do, and when the player is held back. */
class JamSessionTest {
    private fun person(feed: String, name: String, me: Boolean = false) = Profile(
        feed = feed, handle = name.lowercase(), generatedName = name, displayName = name, bio = null,
        avatarSeed = ByteArray(32), hop = if (me) 0 else 1, followingCount = 0, followersCount = 0, postsCount = 0,
        isMe = me, iFollow = true, followsMe = true, blocked = false,
    )

    private val alex = person("@alex", "Alex")
    private val me = person("@me", "Me", me = true)
    private val song = JamTrack(1, "dQw4w9WgXcQ", "Song", "Channel", 200_000, alex)

    private fun jam(
        playing: Boolean = true,
        queue: List<JamTrack> = listOf(song),
        canControl: Boolean = true,
        control: JamControlMode = JamControlMode.Everyone,
        connected: Boolean = true,
    ) = Jam(
        room = "r", chat = "c", title = "Friday", host = alex, amHost = false, members = listOf(alex, me),
        queue = queue, current = queue.firstOrNull()?.id, playing = playing, positionMs = 0, atMs = 0, rev = 1,
        connected = connected, control = control, canControl = canControl,
    )

    @Test
    fun backgroundPlayIsNeverSuspendedForBeingHidden() {
        assertFalse(JamSession.hold(background = true, visible = false))
        assertFalse(JamSession.hold(background = true, visible = true))
    }

    @Test
    fun withoutBackgroundPlayItIsSuspendedWhileHidden() {
        assertTrue(JamSession.hold(background = false, visible = false))
        assertFalse(JamSession.hold(background = false, visible = true))
    }

    private fun held(held: Boolean = false, before: Int = 1, after: Int = 2, roomPlaying: Boolean = true, asked: Boolean = false, sinceMoveMs: Long = 60_000) =
        JamSession.heldByPlayer(held, before, after, roomPlaying, asked, sinceMoveMs)

    @Test
    fun thePlayerPausingItselfWhileTheRoomPlaysHoldsItBack() {
        // A call or another app took the audio focus: the web view paused the video.
        assertTrue(held())
        assertTrue("from buffering too", held(before = 3))
    }

    @Test
    fun pausesThatArentTheWebViewsDontHold() {
        assertFalse("the web view moved between windows a moment ago", held(sinceMoveMs = 300))
        assertFalse("the room paused", held(roomPlaying = false))
        assertFalse("still cued, never played", held(before = 5))
        assertFalse("the track ended", held(after = 0))
        assertFalse("still playing", held(after = 1))
    }

    @Test
    fun aPauseHopAskedForNeverHoldsHoweverLateItIsReported() {
        // A loaded phone reports its own pause seconds later, when the room may be playing again.
        assertFalse("its own pause, reported late", held(asked = true))
        assertFalse("from buffering too", held(before = 3, asked = true))
        // YouTube pauses the old video (2, then -1) as it loads the next one.
        assertFalse("the old song stopping for the next one", held(before = 1, after = 2, asked = true))
    }

    @Test
    fun theHoldLastsUntilThePlayerPlaysAgainByItself() {
        assertTrue("still paused", held(held = true, before = 2, after = 2))
        assertTrue("even when the room pauses meanwhile", held(held = true, before = 2, after = 2, roomPlaying = false))
        assertFalse("the focus came back and Chromium resumed", held(held = true, before = 2, after = 1))
    }

    @Test
    fun playbackState() {
        assertEquals(State.Playing, JamSession.state(jam(), heldHere = false, buffering = false))
        assertEquals(State.Buffering, JamSession.state(jam(), heldHere = false, buffering = true))
        assertEquals("held back here: paused on this phone", State.Paused, JamSession.state(jam(), heldHere = true, buffering = false))
        assertEquals(State.Paused, JamSession.state(jam(playing = false), heldHere = false, buffering = false))
        assertEquals(State.Stopped, JamSession.state(jam(queue = emptyList()), heldHere = false, buffering = false))
    }

    @Test
    fun withControlEveryControlIsOffered() {
        assertEquals(Control.entries.toSet(), JamSession.controls(jam(), heldHere = false))
        assertEquals("nothing to play", emptySet<Control>(), JamSession.controls(jam(queue = emptyList()), heldHere = false))
    }

    @Test
    fun withoutControlNothingIsOfferedButPlayingAgainHere() {
        val j = jam(canControl = false, control = JamControlMode.HostOnly)
        assertEquals(emptySet<Control>(), JamSession.controls(j, heldHere = false))
        assertEquals(setOf(Control.Play), JamSession.controls(j, heldHere = true))
        assertEquals("Only Alex controls playback", JamSession.line(j))
        assertEquals("Alex hasn't given you control", JamSession.line(jam(canControl = false, control = JamControlMode.Chosen)))
    }

    @Test
    fun buttonsSendTheJamScreensCommands() {
        val j = jam()
        assertEquals(Effect.Send(JamCommand.Pause), JamSession.effect(Control.Pause, j, heldHere = false))
        assertEquals(Effect.Send(JamCommand.Next), JamSession.effect(Control.Next, j, heldHere = false))
        assertEquals(Effect.Send(JamCommand.Prev), JamSession.effect(Control.Prev, j, heldHere = false))
        assertEquals(Effect.Send(JamCommand.Seek(42_000)), JamSession.effect(Control.Seek, j, heldHere = false, seekMs = 42_000))
        assertEquals(Effect.Send(JamCommand.Seek(0)), JamSession.effect(Control.Seek, j, heldHere = false, seekMs = -5))
        assertEquals(Effect.PlayHereAndSend(JamCommand.Play), JamSession.effect(Control.Play, jam(playing = false), heldHere = false))
        assertEquals("already playing", Effect.Ignore, JamSession.effect(Control.Play, j, heldHere = false))
        assertEquals(Effect.Ignore, JamSession.effect(Control.Pause, jam(playing = false), heldHere = false))
    }

    @Test
    fun playAfterACallPlaysHereOnly() {
        assertEquals(Effect.PlayHere, JamSession.effect(Control.Play, jam(), heldHere = true))
        assertEquals("even without control", Effect.PlayHere, JamSession.effect(Control.Play, jam(canControl = false), heldHere = true))
    }

    @Test
    fun withoutControlButtonsDoNothing() {
        val j = jam(canControl = false, control = JamControlMode.HostOnly)
        for (c in Control.entries) assertEquals(c.name, Effect.Ignore, JamSession.effect(c, j, heldHere = false))
        assertEquals(Effect.Ignore, JamSession.effect(Control.Play, jam(playing = false, canControl = false), heldHere = false))
        assertEquals("no Jam", Effect.Ignore, JamSession.effect(Control.Play, null, heldHere = false))
    }

    @Test
    fun notificationLine() {
        assertEquals("Channel", JamSession.line(jam()))
        assertEquals("Reconnecting…", JamSession.line(jam(connected = false)))
        assertEquals("Nothing playing · 2 in", JamSession.line(jam(queue = emptyList())))
        assertEquals("Jam · Friday", JamSession.artist(jam(queue = listOf(song.copy(artist = "")))))
    }

    @Test
    fun aVideoThatCantPlayAnywhereIsEndedByAnyoneWhenNothingElseWould() {
        // The host ends any track its player can't play.
        assertTrue(JamSession.endsUnplayable(5, amHost = true, lengthKnown = true))
        // A gone video of unknown length: anyone, or it plays on silently for ever with the host's app hidden.
        assertTrue(JamSession.endsUnplayable(100, amHost = false, lengthKnown = false))
        assertTrue(JamSession.endsUnplayable(150, amHost = false, lengthKnown = false))
        // Of known length it ends on the room's timeline; an error that may be this phone's alone stays with the host.
        assertFalse(JamSession.endsUnplayable(150, amHost = false, lengthKnown = true))
        assertFalse(JamSession.endsUnplayable(5, amHost = false, lengthKnown = false))
    }
}
