package social.hop.data.rust

import social.hop.data.DeviceInfo
import social.hop.data.LinkPreview
import social.hop.data.LinkRequest
import social.hop.data.PendingRequest
import social.hop.data.SessionChoice
import social.hop.data.model.HopEvent
import uniffi.hop.HopNode
import uniffi.hop.LinkWatcher
import uniffi.hop.SessionView
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.NodeConfig as CoreConfig

/** multi-device (#126) over the uniffi `HopNode` (docs/MULTI_DEVICE.md). */
internal object RustDevices {
    const val AVAILABLE = true

    fun event(e: CoreEvent): HopEvent? = when (e) {
        is CoreEvent.DeviceLinkRequest -> HopEvent.DeviceLinkRequest(e.device, e.name, e.kind.toInt(), e.confirmCode)
        is CoreEvent.DevicesChanged -> HopEvent.DevicesChanged
        is CoreEvent.DeviceRequestsChanged -> HopEvent.DeviceRequestsChanged
        is CoreEvent.HandoverState -> HopEvent.HandoverState(e.state)
        is CoreEvent.Wiped -> HopEvent.Wiped(e.reason)
        else -> null
    }

    private fun SessionChoice.core() = SessionView(maxAgeDays.toUInt(), idleDays.toUInt(), signOutOnClose)
    private fun SessionView.app() = SessionChoice(maxAgeDays.toInt(), idleDays.toInt(), signOutOnClose)

    fun isLinked(n: HopNode): Boolean = n.isLinkedDevice()
    fun linkCode(n: HopNode): String = n.linkCode()
    fun approve(n: HopNode, device: String, history: Int, s: SessionChoice) = n.linkApprove(device, history.toUByte(), s.core())
    fun deny(n: HopNode, device: String) = n.linkDeny(device)
    fun devices(n: HopNode): List<DeviceInfo> = n.devices().map {
        DeviceInfo(
            id = it.device,
            name = it.name,
            kind = it.kind.toInt(),
            isMain = it.isMain,
            thisDevice = it.thisDevice,
            addedMs = it.addedMs,
            lastActiveMs = it.lastActiveMs,
            session = it.session?.app(),
            endsMs = it.endsMs,
        )
    }
    fun revoke(n: HopNode, device: String) = n.deviceRevoke(device)
    fun rename(n: HopNode, device: String, name: String) = n.deviceRename(device, name)
    fun session(n: HopNode, device: String, s: SessionChoice) = n.deviceSession(device, s.core())
    fun handoverStart(n: HopNode, device: String) = n.handoverStart(device)
    fun handoverCancel(n: HopNode) = n.handoverCancel()
    fun sessionLeft(n: HopNode): Long? = n.sessionLeftMs()
    fun appUsed(n: HopNode) = n.appUsed()
    fun appClosing(n: HopNode): Boolean = n.appClosing()
    fun signOut(n: HopNode) = n.signOutDevice()
    fun pending(n: HopNode): List<PendingRequest> = n.pendingRequests().map {
        PendingRequest(it.id, it.createdMs, it.failed, it.reason, it.summary)
    }
    fun retry(n: HopNode, id: String) = n.retryRequest(id)
    fun discard(n: HopNode, id: String) = n.discardRequest(id)

    fun prepare(dataDir: String, code: String): LinkPreview =
        uniffi.hop.linkPrepare(dataDir, code).let { LinkPreview(it.account, it.confirmCode) }

    fun link(dataDir: String, code: String, name: String, kind: Int, config: CoreConfig): HopNode =
        HopNode.link(dataDir, code, name, kind.toUByte(), config)

    fun scan(n: HopNode, code: String) = n.linkScan(code)

    fun requestCode(dataDir: String): LinkRequest =
        uniffi.hop.linkRequestCode(dataDir).let { LinkRequest(it.code, it.qr, it.expiresMs) }

    fun cancelAwaiting(dataDir: String) = uniffi.hop.linkCancel(dataDir)

    fun awaiting(
        dataDir: String,
        name: String,
        kind: Int,
        waitMs: Long,
        config: CoreConfig,
        onDialed: (String, String) -> Unit,
    ): HopNode {
        // The core calls this from the thread it waits on, while linkAwaiting is still blocked.
        val watcher = object : LinkWatcher {
            override fun onDialed(account: String, confirmCode: String) = onDialed(account, confirmCode)
        }
        return HopNode.linkAwaiting(dataDir, name, kind.toUByte(), waitMs, config, watcher)
    }
}
