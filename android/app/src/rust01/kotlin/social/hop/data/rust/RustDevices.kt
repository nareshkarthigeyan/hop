package social.hop.data.rust

import social.hop.data.DeviceInfo
import social.hop.data.LinkPreview
import social.hop.data.PendingRequest
import social.hop.data.SessionChoice
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import uniffi.hop.HopNode
import uniffi.hop.HopEvent as CoreEvent
import uniffi.hop.NodeConfig as CoreConfig

/** multi-device (#126): not in these bindings. */
internal object RustDevices {
    const val AVAILABLE = false

    private fun no(): Nothing = throw HopException.Invalid("Linking devices needs a newer Hop core.")

    @Suppress("UNUSED_PARAMETER")
    fun event(e: CoreEvent): HopEvent? = null
    fun isLinked(n: HopNode): Boolean = false
    fun linkCode(n: HopNode): String = no()
    fun approve(n: HopNode, device: String, history: Int, s: SessionChoice): Unit = no()
    fun deny(n: HopNode, device: String): Unit = no()
    fun devices(n: HopNode): List<DeviceInfo> = emptyList()
    fun revoke(n: HopNode, device: String): Unit = no()
    fun rename(n: HopNode, device: String, name: String): Unit = no()
    fun session(n: HopNode, device: String, s: SessionChoice): Unit = no()
    fun handoverStart(n: HopNode, device: String): Unit = no()
    fun handoverCancel(n: HopNode): Unit = no()
    fun sessionLeft(n: HopNode): Long? = null
    fun appUsed(n: HopNode) {}
    fun appClosing(n: HopNode): Boolean = false
    fun signOut(n: HopNode): Unit = no()
    fun pending(n: HopNode): List<PendingRequest> = emptyList()
    fun retry(n: HopNode, id: String): Unit = no()
    fun discard(n: HopNode, id: String): Unit = no()
    fun prepare(dataDir: String, code: String): LinkPreview = no()
    fun link(dataDir: String, code: String, name: String, kind: Int, config: CoreConfig): HopNode = no()
}
