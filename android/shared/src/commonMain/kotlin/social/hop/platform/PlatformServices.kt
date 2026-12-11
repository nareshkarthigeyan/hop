package social.hop.platform

import social.hop.AppContainer

/**
 * What only one platform runs in the background for the app (Android: the sync service and
 * system notifications; desktop: its own tray and window hooks). Made once per [AppContainer],
 * after everything shared is built, and started by the app (HopApp / desktop Main).
 */
expect class PlatformServices(context: PlatformContext?, container: AppContainer) {
    fun start()
}
