package social.hop.data.fake

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import social.hop.data.DeviceBackend
import social.hop.data.DeviceInfo
import social.hop.data.DeviceKind
import social.hop.data.LinkPreview
import social.hop.data.SessionChoice
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException

/**
 * multi-device (#126) for the demo network: this device is the main device; a link code
 * brings in a pretend laptop that asks to be approved a moment later.
 */
open class FakeDevices(private val clock: () -> Long) : DeviceBackend {
    var emit: (HopEvent) -> Unit = {}
    private val scope = CoroutineScope(Dispatchers.Default)

    private val list = mutableListOf(
        DeviceInfo("main", social.hop.platform.DeviceWords.thisDeviceCap, DeviceKind.PHONE, isMain = true, thisDevice = true, addedMs = 0, lastActiveMs = null, session = null, endsMs = null),
    )
    private var waiting: Pair<String, String>? = null
    private var next = 1

    @Synchronized private fun snapshot() = list.toList()

    override suspend fun devices(): List<DeviceInfo> = snapshot()

    override suspend fun linkCode(): String {
        if (list.count { !it.isMain } >= 4) throw HopException.Invalid("you can link up to 4 devices")
        val id = "demo-device-${next++}"
        val digits = (100000 + (id.hashCode() and 0x7fffffff) % 900000).toString()
        synchronized(this) { waiting = id to digits }
        scope.launch {
            delay(DEMO_ASK_AFTER_MS)
            emit(HopEvent.DeviceLinkRequest(id, "Laptop", DeviceKind.DESKTOP, digits))
        }
        return "hopd1.demo${id.hashCode().toUInt().toString(36)}"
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
    }
}
