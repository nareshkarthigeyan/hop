package social.hop.platform

import social.hop.AppContainer

/** The window keeps the node open while it runs; file transfers start with the app, as on the phone. */
actual class PlatformServices actual constructor(context: PlatformContext?, private val container: AppContainer) {
    actual fun start() {
        social.hop.ui.files.FileTransfers.of(container)
    }
}
