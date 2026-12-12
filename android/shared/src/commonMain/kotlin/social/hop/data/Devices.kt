package social.hop.data

import social.hop.data.model.HopException
import social.hop.data.model.NodeConfig
import social.hop.data.model.Profile

/**
 * multi-device (#126; docs/MULTI_DEVICE.md): one account on several devices. The main device
 * (any platform) holds the account key; linked devices read on their own and ask the main
 * device to publish for them.
 */

/** `hop_proto::devices::kind`. */
object DeviceKind {
    const val PHONE = 0
    const val TABLET = 1
    const val DESKTOP = 2
    const val WEB = 3

    fun label(kind: Int): String = when (kind) {
        TABLET -> "Tablet"
        DESKTOP -> "Computer"
        WEB -> "Browser"
        else -> "Phone"
    }
}

/** How long a linked device stays signed in, in days (0 = no limit). */
data class SessionChoice(val maxAgeDays: Int, val idleDays: Int, val signOutOnClose: Boolean = false) {
    val label: String
        get() = when {
            signOutOnClose -> "Until Hop closes"
            maxAgeDays == 0 && idleDays == 0 -> "Until I sign out"
            maxAgeDays == 1 -> "1 day"
            else -> "$maxAgeDays days"
        }

    companion object {
        val FOREVER = SessionChoice(0, 0)
        fun days(n: Int) = SessionChoice(n, n)

        /** The choices offered when approving a device, default first. */
        val OPTIONS = listOf(FOREVER, days(30), days(7), days(1), SessionChoice(0, 0, signOutOnClose = true))
    }
}

/** History a new device gets: `hop_proto::device_link::history`. */
object LinkHistory {
    const val NONE = 0
    const val DAYS_90 = 1
    const val ALL = 2
}

/** One device of my account. */
data class DeviceInfo(
    val id: String,
    val name: String,
    val kind: Int,
    val isMain: Boolean,
    val thisDevice: Boolean,
    val addedMs: Long,
    val lastActiveMs: Long?,
    val session: SessionChoice?,
    /** When the session ends at the latest, if ever. */
    val endsMs: Long?,
)

/** What a new device shows while linking: compare [confirmCode] with the main device's. */
data class LinkPreview(val account: String, val confirmCode: String)

/**
 * The code a new device shows to be scanned (`hopr1.…`), the other direction of linking.
 * [code] is the text to show and copy; [qr] is the same code uppercase, which is what the QR
 * encoder wants (alphanumeric mode, not byte mode).
 */
data class LinkRequest(val code: String, val qr: String, val expiresMs: Long)

/** Something a linked device asked its main device to do that isn't done yet. */
data class PendingRequest(val id: String, val createdMs: Long, val failed: Boolean, val reason: String?, val summary: String)

private fun needsCore(): Nothing = throw HopException.Invalid("Linking devices needs a newer Hop core.")

/** The multi-device part of [HopBackend]. Defaults: a core without it. */
interface DeviceBackend {
    /** This app is a linked device (not the main device). */
    suspend fun isLinkedDevice(): Boolean = false

    // main device
    suspend fun linkCode(): String = needsCore()

    /** Links the device whose request code this one scanned: the approval sheet follows. */
    suspend fun linkScan(code: String): Unit = needsCore()
    suspend fun linkApprove(device: String, history: Int, session: SessionChoice): Unit = needsCore()
    suspend fun linkDeny(device: String): Unit = needsCore()
    suspend fun devices(): List<DeviceInfo> = emptyList()
    suspend fun deviceRevoke(device: String): Unit = needsCore()
    suspend fun deviceRename(device: String, name: String): Unit = needsCore()
    suspend fun deviceSession(device: String, session: SessionChoice): Unit = needsCore()
    /** Moves the main role to [device]; this device then erases itself. Blocks until done. */
    suspend fun handoverStart(device: String): Unit = needsCore()
    suspend fun handoverCancel(): Unit = needsCore()

    // new and linked devices
    /** Step 1 on the new device: the digits to compare. */
    suspend fun linkPrepare(code: String): LinkPreview = needsCore()
    /** Step 2: waits for the main device's approval, then opens the node. */
    suspend fun linkThisDevice(code: String, name: String, kind: Int, config: NodeConfig): Profile = needsCore()

    /** The code this device shows to be scanned. The same one back while it lives. */
    suspend fun linkRequestCode(): LinkRequest = needsCore()

    /**
     * Waits up to [waitMs] to be dialed by a main device that scanned [linkRequestCode], then
     * waits for its approval and opens the node. [onDialed] gets the account and the six digits
     * to compare, off the caller's thread.
     *
     * One call waits for the code's whole life: the endpoint it listens on lives as long as the
     * call, and waiting in shorter calls would rebind it under a device that is dialing. Use
     * [linkCancel] to get out of it; cancelling the coroutine alone does not, since the call
     * does not come back before the core stops waiting.
     */
    suspend fun linkAwaiting(
        name: String,
        kind: Int,
        waitMs: Long,
        config: NodeConfig,
        onDialed: (account: String, digits: String) -> Unit,
    ): Profile = needsCore()

    /** Stops a [linkAwaiting] that is in flight, in about a second. Does nothing if none is. */
    suspend fun linkCancel(): Unit = needsCore()
    suspend fun sessionLeftMs(): Long? = null
    suspend fun appUsed() {}
    /** True if the session said to sign out on close (the device is being erased). */
    suspend fun appClosing(): Boolean = false
    suspend fun signOutDevice(): Unit = needsCore()
    suspend fun pendingRequests(): List<PendingRequest> = emptyList()
    suspend fun retryRequest(id: String): Unit = needsCore()
    suspend fun discardRequest(id: String): Unit = needsCore()
}
