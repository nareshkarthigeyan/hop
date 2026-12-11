package social.hop.platform

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import java.io.File

/**
 * Where the app runs (docs/DESKTOP.md). On Android this is `android.content.Context` itself,
 * so Android code keeps passing its contexts; on the desktop it is the desktop app's context
 * (its data folder). Shared code reaches the platform through the functions below.
 */
expect abstract class PlatformContext

/** The composition's [PlatformContext] (Android: `LocalContext`). */
expect val LocalPlatformContext: ProvidableCompositionLocal<PlatformContext>

/** Private files that are backed up (Android: `Context.filesDir`). */
expect val PlatformContext.filesDir: File

/** Files that may be cleared (Android: `Context.cacheDir`). */
expect val PlatformContext.cacheDir: File

/** Private files that are never backed up (Android: `Context.noBackupFilesDir`). */
expect val PlatformContext.noBackupFilesDir: File

/** A small store of named values (Android: the SharedPreferences file [name], unchanged). */
/** The process-wide context (Android: the application context). */
expect val PlatformContext.applicationContext: PlatformContext

expect fun PlatformContext.keyValues(name: String): KeyValues

/**
 * The preferences DataStore [name] (Android: the same file `preferencesDataStore(name)` uses,
 * `files/datastore/<name>.preferences_pb`). One instance per name per process.
 */
expect fun PlatformContext.preferencesDataStore(name: String): DataStore<Preferences>

/** A file the app ships with (Android: `assets/`), or null. */
expect fun PlatformContext.readAsset(path: String): ByteArray?

/** A stream over the bundled asset at [path], or null. */
expect fun PlatformContext.openAsset(path: String): java.io.InputStream?

/** Puts [text] on the clipboard. */
expect fun PlatformContext.copyText(text: String, label: String = "Hop")

/** Offers [text] to other apps (Android: the share sheet; desktop: the clipboard). */
expect fun PlatformContext.shareText(text: String)

/** Opens [url] outside Hop (the browser, or the app that handles it). False if nothing can. */
expect fun PlatformContext.openUrl(url: String): Boolean

/** The subset of SharedPreferences that Hop uses, so stores work the same on every platform. */
interface KeyValues {
    fun getString(key: String, default: String?): String?
    fun getStringSet(key: String, default: Set<String>?): Set<String>?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getLong(key: String, default: Long): Long
    fun getInt(key: String, default: Int): Int
    fun contains(key: String): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putStringSet(key: String, value: Set<String>?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putLong(key: String, value: Long): Editor
        fun putInt(key: String, value: Int): Editor
        fun remove(key: String): Editor
        fun apply()
        fun commit(): Boolean
    }
}

/** URL component encoding, as `android.net.Uri.encode` / `decode` do it. */
object Uri {
    private const val ALLOWED = "_-!.~'()*"

    fun encode(s: String): String {
        val out = StringBuilder(s.length)
        for (b in s.encodeToByteArray()) {
            val c = (b.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in ALLOWED) out.append(c)
            else out.append('%').append("0123456789ABCDEF"[(b.toInt() shr 4) and 0xf]).append("0123456789ABCDEF"[b.toInt() and 0xf])
        }
        return out.toString()
    }

    fun decode(s: String): String = java.net.URLDecoder.decode(s.replace("+", "%2B"), Charsets.UTF_8)
}

/** The screen host (Android: the Activity), for system sheets that need one. */
expect open class PlatformActivity

/** The current [PlatformActivity], if any (never on the desktop yet). */
expect val LocalPlatformActivity: androidx.compose.runtime.CompositionLocal<PlatformActivity?>

/** Closes [activity] (Android: Activity.finish). */
expect fun finishActivity(activity: PlatformActivity)
