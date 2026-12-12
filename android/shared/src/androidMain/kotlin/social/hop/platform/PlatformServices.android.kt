package social.hop.platform

import social.hop.AppContainer
import social.hop.service.HopNotifier
import social.hop.service.SyncController

actual class PlatformServices actual constructor(private val context: PlatformContext?, private val container: AppContainer) {
    val sync: SyncController? = context?.let { SyncController(it, container) }
    val notifier: HopNotifier? = context?.let { HopNotifier(it, container) }

    actual fun start() {
        // money lane (#94): finishes downloads and resumes transfers after a restart.
        if (context != null) social.hop.ui.files.FileTransfers.of(container)
        notifier?.start()
        sync?.start()
    }
}

/** Foreground/background and the sync service (Android only). */
val AppContainer.sync: SyncController? get() = platform.sync

/** System notifications (Android only). */
val AppContainer.notifier: HopNotifier? get() = platform.notifier
