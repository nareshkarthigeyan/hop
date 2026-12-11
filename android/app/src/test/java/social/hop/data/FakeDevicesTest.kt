package social.hop.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import social.hop.data.fake.FakeDevices
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException

/** multi-device (#126): the demo network's Devices flow. */
class FakeDevicesTest {
    private var now = 1_000_000L
    private fun devices(): Pair<FakeDevices, MutableList<HopEvent>> {
        val events = mutableListOf<HopEvent>()
        val d = FakeDevices { now }
        d.emit = { synchronized(events) { events += it } }
        return d to events
    }

    private fun waitFor(events: List<HopEvent>): HopEvent.DeviceLinkRequest {
        repeat(100) {
            synchronized(events) { events.filterIsInstance<HopEvent.DeviceLinkRequest>().firstOrNull() }?.let { return it }
            Thread.sleep(50)
        }
        fail("no link request")
        error("unreachable")
    }

    @Test
    fun startsWithOnlyThisPhoneAsMain() = runBlocking {
        val (d, _) = devices()
        val list = d.devices()
        assertEquals(1, list.size)
        assertTrue(list[0].isMain && list[0].thisDevice)
    }

    @Test
    fun linkApproveRenameAndRevoke() = runBlocking {
        val (d, events) = devices()
        assertTrue(d.linkCode().startsWith("hopd1."))
        val ask = waitFor(events)
        assertEquals(6, ask.confirmCode.length)
        val week = SessionChoice(7, 7)
        d.linkApprove(ask.device, history = 90, session = week)
        val linked = d.devices().single { !it.isMain }
        assertEquals(now + 7 * FakeDevices.DAY_MS, linked.endsMs)
        d.deviceRename(linked.id, "Work laptop")
        assertEquals("Work laptop", d.devices().single { !it.isMain }.name)
        d.deviceSession(linked.id, SessionChoice(0, 0))
        assertEquals(null, d.devices().single { !it.isMain }.endsMs)
        d.deviceRevoke(linked.id)
        assertFalse(d.devices().any { !it.isMain })
        assertTrue(events.any { it is HopEvent.DevicesChanged })
    }

    @Test
    fun theMainDeviceCantBeRevokedAndOnlyTheAskingDeviceIsApproved() = runBlocking {
        val (d, events) = devices()
        try { d.deviceRevoke("main"); fail() } catch (_: HopException.NotFound) {}
        d.linkCode()
        val ask = waitFor(events)
        try { d.linkApprove("someone-else", 90, SessionChoice(30, 7)); fail() } catch (_: HopException.NotFound) {}
        d.linkDeny(ask.device)
        try { d.linkApprove(ask.device, 90, SessionChoice(30, 7)); fail() } catch (_: HopException.NotFound) {}
        assertNotNull(d.devices().single())
    }
}
