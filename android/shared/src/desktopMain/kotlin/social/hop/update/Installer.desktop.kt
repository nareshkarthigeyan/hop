package social.hop.update

import java.io.File
import social.hop.platform.PlatformContext

/** The desktop is updated by its own installer (dmg/msi/deb), never from inside the app. */
actual object Installer {
    actual fun canInstall(context: PlatformContext): Boolean = false
    actual fun openInstallSettings(context: PlatformContext) {}
    actual fun sameSigner(context: PlatformContext, apk: File): Boolean = false
    actual fun install(context: PlatformContext, apk: File) {}
    actual fun upgraded(context: PlatformContext): Boolean? = null
}
