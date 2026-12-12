package social.hop.service

import social.hop.platform.sync
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import social.hop.HopApp
import social.hop.data.model.HopEvent

/** Light sync: wake, connect, exchange what's new, sleep again. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as HopApp).container
        if (container.session.ensureOpen() == null) return Result.success()
        if (HopService.running) return Result.success()
        return runCatching {
            container.backend.start()
            // Give peers time to connect, then wait for the timeline to settle (no news for 5s).
            delay(5_000)
            withTimeoutOrNull(40_000) {
                while (true) {
                    val news = withTimeoutOrNull(5_000) { container.backend.events.first { it is HopEvent.TimelineChanged } }
                    if (news == null) break
                }
            }
            if (container.sync?.appInForeground != true && !HopService.running && container.jam.jam.value == null) container.backend.stop()
            Result.success()
        }.getOrElse { Result.retry() }
    }

    companion object {
        const val NAME = "hop-light-sync"
    }
}

/** Fires when the phone is charging on Wi-Fi: promotes the node to a relaying foreground service. */
class RelayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as HopApp).container
        if (container.session.ensureOpen() == null) return Result.success()
        if (!HopService.running) container.sync?.startService(social.hop.data.SyncMode.FullRelay)
        return Result.success()
    }

    companion object {
        const val NAME = "hop-relay"
    }
}
