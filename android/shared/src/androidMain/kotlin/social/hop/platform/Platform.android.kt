package social.hop.platform

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap

actual typealias PlatformContext = Context

actual val LocalPlatformContext: ProvidableCompositionLocal<PlatformContext> get() = LocalContext

actual val PlatformContext.filesDir: File get() = getFilesDir()
actual val PlatformContext.cacheDir: File get() = getCacheDir()
actual val PlatformContext.noBackupFilesDir: File get() = getNoBackupFilesDir()

actual fun PlatformContext.keyValues(name: String): KeyValues = SharedPrefsKeyValues(getSharedPreferences(name, Context.MODE_PRIVATE))

private val dataStores = ConcurrentHashMap<String, DataStore<Preferences>>()

actual fun PlatformContext.preferencesDataStore(name: String): DataStore<Preferences> {
    val app = applicationContext ?: this
    return dataStores.getOrPut(name) {
        PreferenceDataStoreFactory.create(produceFile = { app.preferencesDataStoreFile(name) })
    }
}

actual fun PlatformContext.readAsset(path: String): ByteArray? =
    runCatching { assets.open(path).use { it.readBytes() } }.getOrNull()

actual val PlatformContext.applicationContext: PlatformContext get() = this.applicationContext

actual fun PlatformContext.openAsset(path: String): java.io.InputStream? = runCatching { assets.open(path) }.getOrNull()

actual fun PlatformContext.copyText(text: String, label: String) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

actual fun PlatformContext.shareText(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

actual fun PlatformContext.openUrl(url: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: android.content.ActivityNotFoundException) {
    false
}

/** [KeyValues] over a SharedPreferences file. */
class SharedPrefsKeyValues(val prefs: SharedPreferences) : KeyValues {
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? = prefs.getStringSet(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun getLong(key: String, default: Long): Long = prefs.getLong(key, default)
    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun edit(): KeyValues.Editor = Editor(prefs.edit())

    private class Editor(val e: SharedPreferences.Editor) : KeyValues.Editor {
        override fun putString(key: String, value: String?) = apply { e.putString(key, value) }
        override fun putStringSet(key: String, value: Set<String>?) = apply { e.putStringSet(key, value) }
        override fun putBoolean(key: String, value: Boolean) = apply { e.putBoolean(key, value) }
        override fun putLong(key: String, value: Long) = apply { e.putLong(key, value) }
        override fun putInt(key: String, value: Int) = apply { e.putInt(key, value) }
        override fun remove(key: String) = apply { e.remove(key) }
        override fun apply() = e.apply()
        override fun commit(): Boolean = e.commit()
    }
}

actual typealias PlatformActivity = android.app.Activity

actual val LocalPlatformActivity: androidx.compose.runtime.CompositionLocal<PlatformActivity?> get() = androidx.activity.compose.LocalActivity

actual fun finishActivity(activity: PlatformActivity) = activity.finish()
internal actual val deviceNoun: String = "phone"
