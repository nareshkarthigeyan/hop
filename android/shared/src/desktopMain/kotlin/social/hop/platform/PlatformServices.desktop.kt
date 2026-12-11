package social.hop.platform

import social.hop.AppContainer

/** Nothing extra yet: the desktop window keeps the node open while it runs (docs/DESKTOP.md). */
actual class PlatformServices actual constructor(context: PlatformContext?, container: AppContainer) {
    actual fun start() {}
}
