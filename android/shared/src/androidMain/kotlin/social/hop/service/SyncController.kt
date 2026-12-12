package social.hop.service

import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.SyncMode
import java.util.concurrent.TimeUnit

/**
 * Decides when the node runs:
 *  - app in the foreground: always running;
 *  - Light: a WorkManager job every 15 minutes;
 *  - Full relay: Light, plus a foreground service while charging on Wi-Fi;
 *  - Always on: a foreground service all the time.
 */
class SyncController(private val context: Context, private val container: AppContainer) {

    @Volatile var appInForeground: Boolean = false
        private set
    private var stopJob: Job? = null
    private var watchJob: Job? = null

    fun start() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = onForeground()
            override fun onStop(owner: LifecycleOwner) = onBackground()
        })
        container.scope.launch {
            container.prefs.settings.map { it.syncMode to it.onboardingDone }.distinctUntilChanged().collect { (mode, done) ->
                if (done) apply(mode)
            }
        }
    }

    private fun apply(mode: SyncMode) {
        val wm = WorkManager.getInstance(context)
        val light = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(SyncWorker.NAME, ExistingPeriodicWorkPolicy.UPDATE, light)
        when (mode) {
            SyncMode.FullRelay -> {
                val relay = PeriodicWorkRequestBuilder<RelayWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.UNMETERED)
                            .setRequiresCharging(true)
                            .build(),
                    )
                    .build()
                wm.enqueueUniquePeriodicWork(RelayWorker.NAME, ExistingPeriodicWorkPolicy.UPDATE, relay)
                if (relayConditionsMet(context)) startService(mode)
            }
            SyncMode.Light -> {
                wm.cancelUniqueWork(RelayWorker.NAME)
                HopService.stop(context)
            }
            SyncMode.AlwaysOn -> {
                wm.cancelUniqueWork(RelayWorker.NAME)
                startService(mode)
            }
        }
    }

    /** Starting a foreground service from the background can be refused; WorkManager retries later. */
    fun startService(mode: SyncMode): Boolean = runCatching {
        ContextCompat.startForegroundService(context, HopService.intent(context, mode))
        true
    }.getOrDefault(false)

    private fun onForeground() {
        appInForeground = true
        stopJob?.cancel()
        watchWhileOnScreen()
        container.scope.launch {
            if (container.session.ensureOpen() != null) {
                runCatching { container.backend.start() }
                // reconnect (#124): after a long sleep the node may hold dead paths.
                container.watchdog.networkEvent("resume")
            }
            val s = container.prefs.current()
            if (s.onboardingDone && (s.syncMode == SyncMode.AlwaysOn || (s.syncMode == SyncMode.FullRelay && relayConditionsMet(context)))) {
                withContext(Dispatchers.Main) { startService(s.syncMode) }
            }
        }
    }

    /** reconnect (#124): checks the node every few seconds while the app is on screen. */
    private fun watchWhileOnScreen() {
        watchJob?.cancel()
        watchJob = container.scope.launch {
            while (appInForeground) {
                delay(NetworkWatchdog.FOREGROUND_EVERY_MS)
                if (appInForeground && container.session.opened) container.watchdog.check()
            }
        }
    }

    private fun onBackground() {
        appInForeground = false
        watchJob?.cancel()
        stopJob = container.scope.launch {
            // A short grace period keeps quick app switches from dropping connections.
            delay(30_000)
            // 0.9.2: a Jam lives in the node, and its player plays on in the background: stopping
            // the node dropped the room under the app ("you're not in a Jam" on return). Stop
            // once the Jam is over.
            container.jam.jam.first { it == null }
            if (!appInForeground && !HopService.running) runCatching { container.backend.stop() }
        }
    }

    companion object {
        fun relayConditionsMet(context: Context): Boolean = isCharging(context) && isOnWifi(context)

        fun isCharging(context: Context): Boolean {
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val plugged = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            return plugged != 0
        }

        /** Whether the phone has any network that claims internet access (false in airplane mode). */
        fun hasNetwork(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        fun isOnWifi(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

        fun isIgnoringBatteryOptimizations(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    }
}
