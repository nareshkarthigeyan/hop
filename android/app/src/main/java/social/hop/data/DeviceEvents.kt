package social.hop.data

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.HopEvent

/**
 * multi-device (#126): app-wide reactions to device events.
 * - [HopEvent.Wiped]: this linked device signed out (revoked, session over, or signed out by
 *   hand) and the core erased its keys: clear the app and start again at onboarding.
 * - [HopEvent.HandoverState] "restart": this device is the main device now; start a fresh
 *   process so the node opens with the account key.
 */
object DeviceEvents {
    fun start(context: Context, container: AppContainer) {
        container.scope.launch {
            container.backend.events
                .filter { it is HopEvent.Wiped || (it is HopEvent.HandoverState && it.state == "restart") }
                .collect { e ->
                    if (e is HopEvent.Wiped) {
                        AppDataWiper(context).wipeAndRestart()
                    } else {
                        restart(context.applicationContext)
                    }
                }
        }
    }

    /**
     * Session timers: each time the app comes forward counts as use (the idle limit), and when the
     * person closes the app for good a "sign out when Hop closes" session erases this device.
     */
    fun observe(activity: androidx.activity.ComponentActivity, container: AppContainer) {
        activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                container.scope.launch { runCatching { container.backend.appUsed() } }
            }
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                if (!activity.isFinishing || activity.isChangingConfigurations) return
                container.scope.launch {
                    if (runCatching { container.backend.appClosing() }.getOrDefault(false)) {
                        // Erased and closed: nothing of the account stays, and the app doesn't reopen.
                        AppDataWiper.clear(activity.applicationContext)
                        Runtime.getRuntime().exit(0)
                    }
                }
            }
        })
    }

    /** Starts the app again (a linked device's node opens with its device key). */
    fun restartApp(container: AppContainer) {
        container.context?.let { restart(it.applicationContext) }
    }

    private fun restart(app: Context) {
        runCatching { app.stopService(Intent(app, social.hop.service.HopService::class.java)) }
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (launch != null) app.startActivity(launch)
        Runtime.getRuntime().exit(0)
    }
}
