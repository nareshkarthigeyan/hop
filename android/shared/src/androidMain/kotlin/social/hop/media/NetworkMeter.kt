package social.hop.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the current default network costs money (the core uses it to decide
 * whether friends-of-friends images download on their own), and when the
 * network changes (reconnect #124: the core cannot watch the network itself on
 * Android, so the app tells it).
 */
actual class NetworkMeter actual constructor(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _metered = MutableStateFlow(cm?.isActiveNetworkMetered ?: true)
    actual val metered: StateFlow<Boolean> = _metered.asStateFlow()

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** A new default network, its loss, or it reaching the internet (the reason). */
    actual val changes: SharedFlow<String> = _changes
    @Volatile private var current: Network? = null
    /** The network that last reported working internet (VALIDATED). */
    @Volatile private var validated: Network? = null
    /** Android blocks Hop's traffic on the default network right now. */
    @Volatile private var blocked = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (current != network) {
                current = network
                _changes.tryEmit("available")
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            _metered.value = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            // A network often becomes the default before it is known to reach the
            // internet: dials made then can fail, so tell the core again once it does.
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && validated != network) {
                validated = network
                _changes.tryEmit("validated")
            }
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            // Doze, Data Saver or background limits can cut Hop off while the
            // network itself works: no use fixing the node then, and the moment
            // it lifts is a network change for Hop.
            val was = this@NetworkMeter.blocked
            this@NetworkMeter.blocked = blocked
            if (was && !blocked) _changes.tryEmit("unblocked")
        }

        override fun onLost(network: Network) {
            _metered.value = cm?.isActiveNetworkMetered ?: true
            if (validated == network) validated = null
            if (current == network) {
                current = null
                blocked = false
                _changes.tryEmit("lost")
            }
        }
    }

    actual fun start() {
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
    }

    /** The phone has a default network that reaches the internet (Android validated it) and Hop may use it. */
    actual fun hasValidatedNetwork(): Boolean {
        if (blocked) return false
        val c = cm ?: return true
        val caps = runCatching { c.getNetworkCapabilities(c.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
