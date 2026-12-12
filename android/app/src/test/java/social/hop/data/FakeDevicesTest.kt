package social.hop.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.fake.FakeDevices
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.NodeConfig
import social.hop.ui.settings.DevicesState
import social.hop.ui.settings.DevicesViewModel

/** multi-device (#126): the demo network's Devices flow. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeDevicesTest {
    /** For the tests that drive [DevicesViewModel]; `runTest` shares this one's scheduler. */
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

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

    /** The reversed direction: this device scans a code and the same request comes back. */
    @Test
    fun aScannedCodeAsksForTheSameApproval() = runBlocking {
        val (d, events) = devices()
        d.linkScan("  HOPR1.${"ab2cd3ef4g".repeat(8)}  ")
        val ask = waitFor(events)
        assertEquals(6, ask.confirmCode.length)
        d.linkApprove(ask.device, history = LinkHistory.ALL, session = SessionChoice.FOREVER)
        assertEquals("Laptop", d.devices().single { !it.isMain }.name)
    }

    @Test
    fun onlyACodeADeviceIsShowingCanBeScanned() = runBlocking {
        val (d, _) = devices()
        // A link code (the other direction) is not a request code, nor is anything else.
        for (bad in listOf("", "   ", "hopd1.q7x2m9c4k8v3n5b6", "https://hop.social/i/hop1.abc")) {
            try {
                d.linkScan(bad)
                fail("scanned $bad")
            } catch (_: HopException.Invalid) {
            }
        }
    }

    @Test
    fun oneApprovalAtATime() = runBlocking {
        val (d, events) = devices()
        d.linkScan("hopr1.${"q".repeat(88)}")
        val ask = waitFor(events)
        try {
            d.linkScan("hopr1.${"r".repeat(88)}")
            fail("two at once")
        } catch (_: HopException.Invalid) {
        }
        d.linkDeny(ask.device)
        d.linkScan("hopr1.${"r".repeat(88)}") // the first one is out of the way
    }

    /** The code this device shows: the same one back while it lives, and QR-ready. */
    @Test
    fun theCodeToBeScannedKeepsItsShapeAndItsIdentity() = runBlocking {
        val (d, _) = devices()
        val first = d.linkRequestCode()
        assertEquals(first, d.linkRequestCode())
        assertTrue(first.code.startsWith("hopr1."))
        assertEquals("a real one is 94 characters", 94, first.code.length)
        assertEquals(first.code.uppercase(), first.qr)
        assertTrue("the QR payload stays in alphanumeric mode", first.qr.all { it.isUpperCase() || it.isDigit() || it == '.' })
        assertEquals(now + FakeDevices.CODE_LIFE_MS, first.expiresMs)
        now += FakeDevices.CODE_LIFE_MS + 1
        assertTrue("an expired code is replaced", d.linkRequestCode().expiresMs > first.expiresMs)
    }

    /** Waiting to be dialed: the digits reach the screen, and running out of time says so. */
    @Test
    fun waitingToBeScannedReportsTheDigitsThenTheTime() = runBlocking {
        val (d, _) = devices()
        val dialed = CompletableDeferred<String>()
        val linked = withTimeoutOrNull(5_000) {
            d.linkAwaiting("Studio Mac", DeviceKind.DESKTOP, 60_000, NodeConfig()) { _, digits ->
                dialed.complete(digits)
            }
        }
        assertEquals(null, linked) // nothing here can approve it, so the wait outlives the test
        assertEquals(6, withTimeout(1_000) { dialed.await() }.length)
        try {
            d.linkAwaiting("Studio Mac", DeviceKind.DESKTOP, 0, NodeConfig()) { _, _ -> }
            fail("waited with no time to wait")
        } catch (e: HopException.Invalid) {
            assertTrue(e.message!!.contains("in time"))
        }
    }

    /**
     * Approving with the sheet untouched links a device that never expires: a linked device is
     * a device of the account, so it stays signed in until somebody signs it out. The 30-day
     * option after it pins the choices working, so this is not just zero being zero.
     */
    @Test
    fun theSheetsOwnChoiceLinksADeviceThatNeverExpires() = runBlocking {
        val (d, events) = devices()
        // What the approval sheet sends when nobody touches "stay signed in".
        val untouched = DevicesState().session
        assertEquals("the sheet opens on the top choice", SessionChoice.OPTIONS.first(), untouched)
        assertEquals("Until I sign out", untouched.label)

        d.linkCode()
        d.linkApprove(waitFor(events).device, LinkHistory.DAYS_90, untouched)
        val linked = d.devices().single { !it.isMain }
        assertEquals("no end time", null, linked.endsMs)
        assertEquals("no age limit", 0, linked.session!!.maxAgeDays)
        assertEquals("no idle limit", 0, linked.session!!.idleDays)
        assertFalse("stays signed in when Hop closes", linked.session!!.signOutOnClose)

        // The 30-day option still bites.
        d.deviceSession(linked.id, SessionChoice.days(30))
        assertEquals(linked.addedMs + 30 * FakeDevices.DAY_MS, d.devices().single { !it.isMain }.endsMs)
    }

    /** Raises the approval sheet the way the scan path does, and answers with the device on it. */
    private fun TestScope.scanALaptop(vm: DevicesViewModel, code: String): String {
        vm.startLink()
        vm.startScan()
        vm.onScanned(code)
        vm.linkScanned()
        advanceUntilIdle()
        val ask = vm.state.value.ask
        assertNotNull("the approval sheet is up", ask)
        return ask!!.device
    }

    private fun assertSheetIsOnItsDefaults(vm: DevicesViewModel) {
        val s = vm.state.value
        assertEquals("the sheet is on \"Until I sign out\"", SessionChoice.FOREVER, s.session)
        assertEquals("Until I sign out", s.session.label)
        assertEquals("and on the last 3 months", LinkHistory.DAYS_90, s.history)
    }

    /**
     * Every link starts the sheet on its defaults. A 30-day timer the user picked for a shared
     * computer must not reach the next device they link, which never asked for one. Both
     * directions pass through `startLink`, so asserting it there and on the scan path covers
     * showing a code as well.
     */
    @Test
    fun everyLinkStartsTheApprovalSheetOnItsDefaults() = runTest {
        val vm = DevicesViewModel(FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true))

        // A shared computer, signed out after 30 days.
        val shared = scanALaptop(vm, "hopr1.${"q".repeat(88)}")
        vm.setSession(SessionChoice.days(30))
        vm.setHistory(LinkHistory.NONE)
        vm.approve()
        advanceUntilIdle()
        assertEquals(
            "the 30-day choice took",
            now + 30 * FakeDevices.DAY_MS,
            vm.state.value.devices.single { it.id == shared }.endsMs,
        )

        // The next link opens blank.
        vm.startLink()
        assertSheetIsOnItsDefaults(vm)
        vm.startScan()
        assertSheetIsOnItsDefaults(vm)

        // And that is what the next device is linked with, untouched.
        scanALaptop(vm, "hopr1.${"r".repeat(88)}")
        vm.approve()
        advanceUntilIdle()
        val next = vm.state.value.devices.single { !it.isMain && it.id != shared }
        assertEquals("no end time", null, next.endsMs)
        assertEquals(SessionChoice.FOREVER, next.session)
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
