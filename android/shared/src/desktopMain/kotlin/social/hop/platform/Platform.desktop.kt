package social.hop.platform

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/** The desktop app's context: everything lives under [dataDir]. */
actual abstract class PlatformContext {
    abstract val dataDir: File
}

/** A [PlatformContext] over a data folder. */
class DesktopContext(override val dataDir: File) : PlatformContext() {
    init {
        dataDir.mkdirs()
    }
}

actual val LocalPlatformContext: ProvidableCompositionLocal<PlatformContext> =
    staticCompositionLocalOf { error("No PlatformContext: wrap the UI in CompositionLocalProvider(LocalPlatformContext provides …)") }

actual val PlatformContext.filesDir: File get() = File(dataDir, "files").also { it.mkdirs() }
actual val PlatformContext.cacheDir: File get() = File(dataDir, "cache").also { it.mkdirs() }
actual val PlatformContext.noBackupFilesDir: File get() = File(dataDir, "no_backup").also { it.mkdirs() }

private val keyValueFiles = ConcurrentHashMap<String, PropertiesKeyValues>()

actual fun PlatformContext.keyValues(name: String): KeyValues {
    val file = File(File(dataDir, "shared_prefs").also { it.mkdirs() }, "$name.properties")
    return keyValueFiles.getOrPut(file.path) { PropertiesKeyValues(file) }
}

private val dataStores = ConcurrentHashMap<String, DataStore<Preferences>>()

actual fun PlatformContext.preferencesDataStore(name: String): DataStore<Preferences> {
    val file = File(File(filesDir, "datastore").also { it.mkdirs() }, "$name.preferences_pb")
    return dataStores.getOrPut(file.path) { PreferenceDataStoreFactory.create(produceFile = { file }) }
}

actual fun PlatformContext.readAsset(path: String): ByteArray? =
    PlatformContext::class.java.getResourceAsStream("/assets/$path")?.use { it.readBytes() }

actual val PlatformContext.applicationContext: PlatformContext get() = this

actual fun PlatformContext.openAsset(path: String): java.io.InputStream? = PlatformContext::class.java.getResourceAsStream("/assets/$path")

actual fun PlatformContext.copyText(text: String, label: String) {
    runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
}

/** The desktop has no share sheet: the text goes on the clipboard. */
actual fun PlatformContext.shareText(text: String) = copyText(text)

actual fun PlatformContext.openUrl(url: String): Boolean = runCatching {
    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) return false
    Desktop.getDesktop().browse(URI(url))
    true
}.getOrDefault(false)

/** [KeyValues] in a properties file, written on apply/commit. String sets are stored one per line. */
class PropertiesKeyValues(private val file: File) : KeyValues {
    private val props = Properties().apply { if (file.isFile) file.inputStream().use { load(it) } }

    @Synchronized private fun get(key: String): String? = props.getProperty(key)

    override fun getString(key: String, default: String?) = get("s:$key") ?: default
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? =
        get("set:$key")?.let { v -> if (v.isEmpty()) emptySet() else v.split('\n').toSet() } ?: default
    override fun getBoolean(key: String, default: Boolean) = get("b:$key")?.toBooleanStrictOrNull() ?: default
    override fun getLong(key: String, default: Long) = get("l:$key")?.toLongOrNull() ?: default
    override fun getInt(key: String, default: Int) = get("i:$key")?.toIntOrNull() ?: default
    @Synchronized override fun contains(key: String) = props.stringPropertyNames().any { it.substringAfter(':') == key }
    override fun edit(): KeyValues.Editor = Editor()

    private inner class Editor : KeyValues.Editor {
        private val changes = mutableListOf<(Properties) -> Unit>()
        private fun put(k: String, v: String?) = apply { changes += { p -> if (v == null) p.remove(k) else p.setProperty(k, v) } }
        override fun putString(key: String, value: String?) = put("s:$key", value)
        override fun putStringSet(key: String, value: Set<String>?) = put("set:$key", value?.joinToString("\n"))
        override fun putBoolean(key: String, value: Boolean) = put("b:$key", value.toString())
        override fun putLong(key: String, value: Long) = put("l:$key", value.toString())
        override fun putInt(key: String, value: Int) = put("i:$key", value.toString())
        override fun remove(key: String) = apply {
            changes += { p -> p.stringPropertyNames().filter { it.substringAfter(':') == key }.forEach(p::remove) }
        }
        override fun apply() {
            commit()
        }
        override fun commit(): Boolean = synchronized(this@PropertiesKeyValues) {
            changes.forEach { it(props) }
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.path + ".tmp")
                tmp.outputStream().use { props.store(it, null) }
                tmp.renameTo(file) || run { file.delete(); tmp.renameTo(file) }
            }.getOrDefault(false)
        }
    }
}

actual open class PlatformActivity

private val NoActivity = androidx.compose.runtime.staticCompositionLocalOf<PlatformActivity?> { null }

actual val LocalPlatformActivity: androidx.compose.runtime.CompositionLocal<PlatformActivity?> get() = NoActivity

actual fun finishActivity(activity: PlatformActivity) {}
internal actual val deviceNoun: String = "computer"
