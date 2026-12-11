package social.hop.data

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * account: after "Delete account", removes everything Hop kept on this phone and starts it again
 * at onboarding. The core has already removed the identity, database and images; this clears the
 * app's own settings, caches and files (drafts, bookmarks, chat prefs, link previews, Jam logs).
 */
fun interface AccountWiper {
    suspend fun wipeAndRestart()
}

class AppDataWiper(private val context: Context) : AccountWiper {
    override suspend fun wipeAndRestart() {
        val app = context.applicationContext
        // Nothing should wake up and open a node while the files go.
        runCatching { androidx.work.WorkManager.getInstance(app).cancelAllWork() }
        runCatching { app.stopService(Intent(app, social.hop.service.HopService::class.java)) }
        runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancelAll() }
        clear(app)
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (launch != null) app.startActivity(launch)
        // A fresh process: nothing of the old account stays in memory.
        Runtime.getRuntime().exit(0)
    }

    companion object {
        /** Deletes the app's files, caches, databases and settings. */
        fun clear(app: Context) {
            app.databaseList().forEach { runCatching { app.deleteDatabase(it) } }
            val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
            prefsDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".xml")) runCatching { app.deleteSharedPreferences(f.name.removeSuffix(".xml")) }
            }
            listOfNotNull(app.filesDir, app.cacheDir, app.noBackupFilesDir, app.externalCacheDir)
                .forEach { dir -> dir.listFiles()?.forEach { runCatching { it.deleteRecursively() } } }
        }
    }
}
