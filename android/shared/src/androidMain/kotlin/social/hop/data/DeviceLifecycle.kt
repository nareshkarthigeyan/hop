package social.hop.data

import kotlinx.coroutines.launch
import social.hop.AppContainer

/**
 * multi-device (#126), Android: session timers. Each time the app comes forward counts as use
 * (the idle limit), and when the person closes the app for good a "sign out when Hop closes"
 * session erases this device.
 */
object DeviceLifecycle {
    fun observe(activity: androidx.activity.ComponentActivity, container: AppContainer) {
        activity.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = DeviceEvents.used(container)

            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                if (!activity.isFinishing || activity.isChangingConfigurations) return
                container.scope.launch {
                    if (DeviceEvents.closing(container)) {
                        // Erased and closed: nothing of the account stays, and the app doesn't reopen.
                        AppDataWiper.clear(activity.applicationContext)
                        Runtime.getRuntime().exit(0)
                    }
                }
            }
        })
    }
}
