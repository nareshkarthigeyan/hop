package social.hop.service

import social.hop.platform.sync
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import social.hop.HopApp
import social.hop.MainActivity
import social.hop.shared.R
import social.hop.data.SyncMode
import social.hop.data.model.HopEvent

/**
 * Keeps the node online. Hop has no servers: while this runs, the phone carries
 * posts between friends. In Full relay mode it stops itself when the phone is
 * unplugged or leaves Wi-Fi.
 */
class HopService : LifecycleService() {

    private var mode: SyncMode = SyncMode.AlwaysOn
    private var statusJob: Job? = null
    private var powerReceiver: BroadcastReceiver? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        mode = intent?.getStringExtra(EXTRA_MODE)?.let { runCatching { SyncMode.valueOf(it) }.getOrNull() } ?: mode
        HopNotifier.createChannels(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(null, null), type)
        running = true
        val container = (application as HopApp).container
        statusJob?.cancel()
        statusJob = lifecycleScope.launch {
            if (container.session.ensureOpen() == null) {
                stopSelfCleanly()
                return@launch
            }
            runCatching { container.backend.start() }
            refresh()
            launch {
                container.backend.events.filter { it is HopEvent.StatusChanged }.collect { refresh() }
            }
            while (true) {
                delay(60_000)
                // reconnect (#124): the app's own check runs while it is on screen.
                if (container.sync?.appInForeground != true) container.watchdog.check()
                refresh()
            }
        }
        if (mode == SyncMode.FullRelay) watchRelayConditions() else unwatch()
        return START_STICKY
    }

    private suspend fun refresh() {
        val status = runCatching { (application as HopApp).container.backend.status() }.getOrNull() ?: return
        val title = when (mode) {
            SyncMode.FullRelay -> "Relaying for your friends"
            else -> "Connected to your friends"
        }
        val text = buildString {
            append(if (status.peers == 1) "1 peer" else "${status.peers} peers")
            append(" · ")
            append(if (status.feeds == 1) "1 feed" else "${status.feeds} feeds")
        }
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun buildNotification(title: String?, text: String?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, HopService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, HopNotifier.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_stat_hop)
            .setContentTitle(title ?: "Hop is connecting")
            .setContentText(text ?: "Finding your friends' phones")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Pause", stop)
            .build()
    }

    private fun watchRelayConditions() {
        if (powerReceiver == null) {
            powerReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_POWER_DISCONNECTED) stopSelfCleanly()
                }
            }
            ContextCompat.registerReceiver(
                this, powerReceiver, IntentFilter(Intent.ACTION_POWER_DISCONNECTED), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        if (netCallback == null) {
            val cm = getSystemService(ConnectivityManager::class.java)
            netCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    if (!SyncController.isOnWifi(this@HopService)) stopSelfCleanly()
                }
            }
            runCatching { cm?.registerDefaultNetworkCallback(netCallback!!) }
        }
    }

    private fun unwatch() {
        powerReceiver?.let { runCatching { unregisterReceiver(it) } }
        powerReceiver = null
        netCallback?.let { cb -> runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        netCallback = null
    }

    private fun stopSelfCleanly() {
        running = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        unwatch()
        running = false
        val container = (application as HopApp).container
        // 0.9.2: not while in a Jam (its room lives in the node); the app's own stop comes after it.
        if (container.sync?.appInForeground != true && container.jam.jam.value == null) {
            container.scope.launch { runCatching { container.backend.stop() } }
        }
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_ID = 1
        private const val EXTRA_MODE = "mode"
        private const val ACTION_STOP = "social.hop.STOP"

        @Volatile var running: Boolean = false
            private set

        fun intent(context: Context, mode: SyncMode): Intent =
            Intent(context, HopService::class.java).putExtra(EXTRA_MODE, mode.name)

        fun stop(context: Context) {
            if (running) context.stopService(Intent(context, HopService::class.java))
        }
    }
}
