package social.hop.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPermissionsTest {
    @Test
    fun everythingGrantedKeepsWhatWasAskedFor() {
        assertEquals(CallMedia(canCall = true, video = true, note = null), decideCallMedia(true, Access.Granted, Access.Granted))
        assertEquals(CallMedia(canCall = true, video = false, note = null), decideCallMedia(false, Access.Granted, Access.Granted))
    }

    @Test
    fun voiceCallIgnoresTheCamera() {
        val m = decideCallMedia(wantVideo = false, mic = Access.Granted, camera = Access.Blocked)
        assertTrue(m.canCall)
        assertFalse(m.video)
        assertNull(m.note)
    }

    @Test
    fun refusedCameraFallsBackToAudioOnly() {
        val m = decideCallMedia(wantVideo = true, mic = Access.Granted, camera = Access.Denied)
        assertTrue(m.canCall)
        assertFalse(m.video)
        assertEquals(CallNote(CallNote.Device.Camera, blocked = false), m.note)
    }

    @Test
    fun blockedCameraOffersSettings() {
        val m = decideCallMedia(wantVideo = true, mic = Access.Granted, camera = Access.Blocked)
        assertTrue(m.canCall)
        assertFalse(m.video)
        assertTrue(m.note!!.blocked)
        assertTrue(m.note!!.text.contains("audio only"))
    }

    @Test
    fun noMicrophoneMeansNoCall() {
        for (cam in Access.entries) {
            val denied = decideCallMedia(wantVideo = true, mic = Access.Denied, camera = cam)
            assertFalse(denied.canCall)
            assertFalse(denied.video)
            assertEquals(CallNote(CallNote.Device.Microphone, blocked = false), denied.note)
        }
        assertTrue(decideCallMedia(wantVideo = false, mic = Access.Blocked, camera = Access.Granted).note!!.blocked)
    }
}
