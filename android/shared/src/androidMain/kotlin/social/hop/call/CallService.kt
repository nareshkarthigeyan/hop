package social.hop.call

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import social.hop.shared.R
import social.hop.data.model.CallState

/**
 * Keeps a call alive with the screen off or the app in the background: a
 * foreground service of type microphone (plus camera while it's on).
 */
class CallService : android.app.Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every startForegroundService() must be answered with startForeground(), even when the
        // call has already ended (a busy or declined call can end before this runs). Skipping it,
        // or stopService() before it, kills the app with ForegroundServiceDidNotStartInTimeException.
        CallNotifications.createChannels(this)
        val call = current
        val ok = runCatching {
            ServiceCompat.startForeground(this, CallNotifications.ID_ONGOING, notification(this, call), foregroundType(this, call))
        }.isSuccess
        if (pending > 0) pending--
        if (call == null || !ok) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        @Volatile private var current: CallUi? = null

        /** startForegroundService() calls that onStartCommand() hasn't answered yet (main thread). */
        @Volatile internal var pending = 0
            private set

        fun start(context: Context?, call: CallUi) {
            context ?: return
            current = call
            val started = runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }.isSuccess
            if (started) pending++
        }

        /** Refreshes the notification, and the service type when the camera changes. */
        fun update(context: Context?, call: CallUi) {
            context ?: return
            val wasCamera = current?.cameraOn
            current = call
            if (wasCamera != call.cameraOn) {
                start(context, call)
            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < 33) {
                runCatching { NotificationManagerCompat.from(context).notify(CallNotifications.ID_ONGOING, notification(context, call)) }
            }
        }

        fun stop(context: Context?) {
            current = null
            context ?: return
            // A start still in flight must reach startForeground() first; onStartCommand() sees no
            // call and stops the service itself.
            if (pending > 0) return
            runCatching { context.stopService(Intent(context, CallService::class.java)) }
        }

        private fun foregroundType(context: Context, call: CallUi?): Int {
            if (Build.VERSION.SDK_INT < 30) return 0
            var t = 0
            if (granted(context, Manifest.permission.RECORD_AUDIO)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (call?.cameraOn == true && granted(context, Manifest.permission.CAMERA)) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (t == 0 && Build.VERSION.SDK_INT >= 34) t = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            return t
        }

        private fun granted(context: Context, perm: String) = ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

        private fun notification(context: Context, call: CallUi?): Notification {
            if (call == null) {
                // Only shown for the instant between startForeground() and stopForeground().
                return NotificationCompat.Builder(context, CallNotifications.CHANNEL_ONGOING)
                    .setSmallIcon(R.drawable.ic_stat_hop)
                    .setContentTitle("Call ended")
                    .setSilent(true)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .build()
            }
            val person = CallNotifications.person(context, call.peer)
            val text = when (call.state) {
                CallState.Outgoing -> "Calling…"
                CallState.Ringing -> "Ringing…"
                CallState.Connecting -> "Connecting…"
                else -> if (call.cameraOn) "Video call" else "Call in progress"
            }
            return NotificationCompat.Builder(context, CallNotifications.CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ic_stat_hop)
                .setColor(social.hop.ui.theme.Fixed.NOTIFICATION_ACCENT)
                .setContentTitle(if (call.isGroup) call.groupName ?: "Group call" else call.peer.name)
                .setContentText(if (call.isGroup && call.state == CallState.Active) "Group call · ${call.liveLegs.size + 1} people" else text)
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setUsesChronometer(call.activeSince != null)
                .apply { call.activeSince?.let { setWhen(it) } }
                .setContentIntent(CallNotifications.openCall(context, answer = false))
                .setStyle(NotificationCompat.CallStyle.forOngoingCall(person, CallNotifications.action(context, CallActionReceiver.ACTION_HANG_UP)))
                .addPerson(person)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
