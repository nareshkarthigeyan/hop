package social.hop.data.fake

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.data.DeviceBackend
import social.hop.data.DeviceInfo
import social.hop.data.DeviceKind
import social.hop.data.LinkPreview
import social.hop.data.LinkRequest
import social.hop.data.SessionChoice
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.NodeConfig
import social.hop.data.model.Profile

/**
 * multi-device (#126) for the demo network: this device is the main device; a link code
 * brings in a pretend laptop that asks to be approved a moment later, and scanning a code
 * brings in the same laptop the other way round.
 */
open class FakeDevices(private val clock: () -> Long) : DeviceBackend {
    var emit: (HopEvent) -> Unit = {}
    private val scope = CoroutineScope(Dispatchers.Default)

    private val list = mutableListOf(
        DeviceInfo("main", social.hop.platform.DeviceWords.thisDeviceCap, DeviceKind.PHONE, isMain = true, thisDevice = true, addedMs = 0, lastActiveMs = null, session = null, endsMs = null),
    )
    private var waiting: Pair<String, String>? = null
    private var next = 1
    private var request: LinkRequest? = null

    /** The wait to be scanned that is in flight, for [linkCancel] to stop. */
    private var stopWaiting: CompletableDeferred<Unit>? = null

    /** The six digits a code leads to, as the core derives them from the secret. */
    private fun digits(code: String): String = (100000 + (code.hashCode() and 0x7fffffff) % 900000).toString()

    @Synchronized private fun snapshot() = list.toList()

    override suspend fun devices(): List<DeviceInfo> = snapshot()

    override suspend fun linkCode(): String {
        val id = synchronized(this) { newDeviceLocked() }
        val digits = digits(id)
        synchronized(this) { waiting = id to digits }
        scope.launch {
            delay(DEMO_ASK_AFTER_MS)
            emit(HopEvent.DeviceLinkRequest(id, "Laptop", DeviceKind.DESKTOP, digits))
        }
        return "hopd1.demo${id.hashCode().toUInt().toString(36)}"
    }

    /**
     * Links the pretend laptop the other way round: the demo dials the device whose code was
     * scanned and raises the same request the forward flow raises, so one sheet serves both.
     */
    override suspend fun linkScan(code: String) {
        val text = code.trim()
        if (!text.lowercase().startsWith(REQUEST_PREFIX)) {
            throw HopException.Invalid("that isn't the code a device shows to be linked")
        }
        val digits = digits(text)
        val id = synchronized(this) {
            // As the core does: it refuses before it dials anything, since one sheet at a time.
            if (waiting != null) throw HopException.Invalid("your other device is busy; try again")
            newDeviceLocked().also { waiting = it to digits }
        }
        delay(DEMO_DIAL_MS) // the real one dials and reads the device's name first
        emit(HopEvent.DeviceLinkRequest(id, "Laptop", DeviceKind.DESKTOP, digits))
    }

    /** The next pretend device to link, with the device cap the core applies. Hold the lock. */
    private fun newDeviceLocked(): String {
        if (list.count { !it.isMain } >= 4) throw HopException.Invalid("you can link up to 4 devices")
        return "demo-device-${next++}"
    }

    override suspend fun linkRequestCode(): LinkRequest = synchronized(this) {
        request?.takeIf { it.expiresMs > clock() } ?: run {
            // The shape and the length of a real one (94 characters), so the QR is as dense.
            val body = (FakeIds.base32(FakeIds.sha256("link-request-$next")) + FakeIds.base32(FakeIds.sha256("link-request-$next-b"))).take(88)
            val code = "$REQUEST_PREFIX$body"
            LinkRequest(code, code.uppercase(), clock() + CODE_LIFE_MS).also { request = it }
        }
    }

    override suspend fun linkAwaiting(
        name: String,
        kind: Int,
        waitMs: Long,
        config: NodeConfig,
        onDialed: (account: String, digits: String) -> Unit,
    ): Profile {
        val stop = CompletableDeferred<Unit>()
        synchronized(this) { stopWaiting = stop }
        try {
            val code = linkRequestCode().code
            // As the core: the wait ends when a device dials, when the code runs out, or when
            // [linkCancel] stops it. The demo dials after a moment.
            if (withTimeoutOrNull(DEMO_ASK_AFTER_MS.coerceAtMost(waitMs)) { stop.await() } != null) {
                throw HopException.Invalid("this device stopped waiting to be scanned")
            }
            if (waitMs <= DEMO_ASK_AFTER_MS) throw HopException.Invalid("nobody scanned this code in time")
            onDialed(FakeIds.feedId(FakeIds.sha256("demo-main-device")), digits(code))
            // The demo network is the main device, so nobody here can approve this one: the
            // screen's job from now on is to wait, and it waits until the person leaves.
            stop.await()
            throw HopException.Invalid("this device stopped waiting to be scanned")
        } finally {
            synchronized(this) { if (stopWaiting === stop) stopWaiting = null }
        }
    }

    override suspend fun linkCancel() {
        synchronized(this) { stopWaiting }?.complete(Unit)
    }

    override suspend fun linkApprove(device: String, history: Int, session: SessionChoice) {
        synchronized(this) {
            val w = waiting ?: throw HopException.NotFound()
            if (w.first != device) throw HopException.NotFound()
            waiting = null
            val now = clock()
            val days = session.maxAgeDays.coerceAtLeast(session.idleDays)
            list += DeviceInfo(
                device, "Laptop", DeviceKind.DESKTOP, isMain = false, thisDevice = false,
                addedMs = now, lastActiveMs = now, session = session,
                endsMs = if (days == 0) null else now + days * DAY_MS,
            )
        }
        emit(HopEvent.DevicesChanged)
    }

    override suspend fun linkDeny(device: String) {
        synchronized(this) { if (waiting?.first == device) waiting = null }
    }

    override suspend fun deviceRevoke(device: String) {
        synchronized(this) { if (!list.removeAll { it.id == device && !it.isMain }) throw HopException.NotFound() }
        emit(HopEvent.DevicesChanged)
    }

    override suspend fun deviceRename(device: String, name: String) {
        val n = name.trim()
        if (n.isEmpty() || n.length > 40) throw HopException.Invalid("a device name has 1 to 40 characters")
        synchronized(this) {
            val i = list.indexOfFirst { it.id == device }
            if (i < 0) throw HopException.NotFound()
            list[i] = list[i].copy(name = n)
        }
        emit(HopEvent.DevicesChanged)
    }

    override suspend fun deviceSession(device: String, session: SessionChoice) {
        synchronized(this) {
            val i = list.indexOfFirst { it.id == device && !it.isMain }
            if (i < 0) throw HopException.NotFound()
            val d = list[i]
            val days = session.maxAgeDays.coerceAtLeast(session.idleDays)
            list[i] = d.copy(session = session, endsMs = if (days == 0) null else d.addedMs + days * DAY_MS)
        }
        emit(HopEvent.DevicesChanged)
    }

    override suspend fun handoverStart(device: String) {
        throw HopException.Invalid("The demo network can't move the main device.")
    }

    override suspend fun linkPrepare(code: String): LinkPreview =
        throw HopException.Invalid("Leave the demo network to link ${social.hop.platform.DeviceWords.thisDevice} to your account.")

    companion object {
        const val DAY_MS = 24L * 3600 * 1000
        const val DEMO_ASK_AFTER_MS = 2_500L

        /** How long the demo's dial takes before the approval sheet appears. */
        const val DEMO_DIAL_MS = 400L

        /** `hop_proto::device_link::REQUEST_PREFIX`. */
        const val REQUEST_PREFIX = "hopr1."

        /** `hop_proto::device_link::CODE_TTL_MS`. */
        const val CODE_LIFE_MS = 10 * 60 * 1000L
    }
}
