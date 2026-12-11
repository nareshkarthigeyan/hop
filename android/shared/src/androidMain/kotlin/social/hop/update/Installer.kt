package social.hop.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.security.MessageDigest
import social.hop.HopApp

/** Signer checks and the PackageInstaller session. */
actual object Installer {

    actual fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    actual fun openInstallSettings(context: Context) {
        runCatching { context.startActivity(unknownSourcesIntent(context)) }
    }

    actual fun upgraded(context: Context): Boolean? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    }.getOrNull()

    /** Settings → Install unknown apps, for Hop. */
    fun unknownSourcesIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** True when the APK's signing certificates are exactly the running app's. */
    @Suppress("DEPRECATION")
    actual fun sameSigner(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        fun digests(sigs: Array<android.content.pm.Signature>?): Set<String> =
            sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
        val mine: Set<String>
        val theirs: Set<String>
        if (Build.VERSION.SDK_INT >= 28) {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
            if (archive.packageName != context.packageName) return false
            val installed = pm.getPackageInfo(context.packageName, flags)
            mine = digests(installed.signingInfo?.apkContentsSigners)
            theirs = digests(archive.signingInfo?.apkContentsSigners)
        } else {
            val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES) ?: return false
            if (archive.packageName != context.packageName) return false
            mine = digests(pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures)
            theirs = digests(archive.signatures)
        }
        return mine.isNotEmpty() && mine == theirs
    }

    /** Streams the APK into an install session; Android shows its confirmation. */
    actual fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("hop.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION_RESULT)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    const val ACTION_RESULT = "social.hop.update.INSTALL_RESULT"
}

/** Shows the system confirmation when asked, and reports failures back to the UI. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updates = (context.applicationContext as? HopApp)?.container?.updates
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { runCatching { context.startActivity(it) } }
            }
            PackageInstaller.STATUS_SUCCESS -> updates?.installFinished(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> updates?.installFinished(null)
            else -> updates?.installFinished(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { "The update wasn't installed: $it" } ?: "The update wasn't installed.")
        }
    }
}
