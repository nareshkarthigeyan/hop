package social.hop.update

import java.io.File
import social.hop.platform.PlatformContext

/** Installs Hop's own updates (Android: the PackageInstaller; the desktop has its own installers). */
expect object Installer {
    fun canInstall(context: PlatformContext): Boolean

    /** Opens the system setting that lets Hop install its updates. */
    fun openInstallSettings(context: PlatformContext)

    /** True when [apk] is signed exactly like the running app. */
    fun sameSigner(context: PlatformContext, apk: File): Boolean

    fun install(context: PlatformContext, apk: File)

    /** This install came from an update (not a fresh install); null if unknown. */
    fun upgraded(context: PlatformContext): Boolean?
}
