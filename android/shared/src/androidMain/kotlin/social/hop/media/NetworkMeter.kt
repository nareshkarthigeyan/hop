package social.hop.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the current default network costs money. The core uses it to decide
 * whether friends-of-friends images download on their own.
 */
actual class NetworkMeter actual constructor(context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _metered = MutableStateFlow(cm?.isActiveNetworkMetered ?: true)
    actual val metered: StateFlow<Boolean> = _metered.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            _metered.value = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

        override fun onLost(network: Network) {
            _metered.value = cm?.isActiveNetworkMetered ?: true
        }
    }

    actual fun start() {
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
    }
}
