package social.hop.data

import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent

/**
 * multi-device (#126): app-wide reactions to device events, on every platform.
 * - [HopEvent.Wiped]: this linked device signed out (revoked, session over, or signed out by
 *   hand) and the core erased its keys: clear the app and start again at onboarding.
 * - [HopEvent.HandoverState] "restart": this device is the main device now; start a fresh
 *   process so the node opens with the account key.
 *
 * The session timers (use counts, "sign out when Hop closes") hang off each platform's
 * lifecycle: Android's activity (DeviceLifecycle), the desktop's window and Quit.
 */
object DeviceEvents {
    fun start(container: AppContainer) {
        container.scope.launch {
            container.backend.events
                .filter { it is HopEvent.Wiped || (it is HopEvent.HandoverState && it.state == "restart") }
                .collect { e ->
                    val context = container.context ?: return@collect
                    if (e is HopEvent.Wiped) {
                        social.hop.platform.appDataWiper(context).wipeAndRestart()
                    } else {
                        social.hop.platform.restartApp(context)
                    }
                }
        }
    }

    /** Starts the app again (a linked device's node opens with its device key). */
    fun restartApp(container: AppContainer) {
        container.context?.let { social.hop.platform.restartApp(it) }
    }

    /** The app came forward: counts as use for a session's idle limit. */
    fun used(container: AppContainer) {
        container.scope.launch { runCatching { container.backend.appUsed() } }
    }

    /**
     * The app is closing for good. True if the session said "sign out when Hop closes": the core
     * has erased the keys and the platform must clear the rest of the app's data.
     */
    suspend fun closing(container: AppContainer): Boolean = runCatching { container.backend.appClosing() }.getOrDefault(false)
}
