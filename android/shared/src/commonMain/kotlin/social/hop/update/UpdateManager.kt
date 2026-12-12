package social.hop.update

import social.hop.platform.PlatformContext
import social.hop.platform.cacheDir
import social.hop.platform.keyValues
import social.hop.platform.KeyValues
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the update UI shows. */
data class UpdateState(
    val current: String,
    /** A newer release, whether or not the user said "Later". */
    val available: Release? = null,
    /** The user said "Later" for this version: no card, the Settings row still offers it. */
    val dismissed: Boolean = false,
    val checking: Boolean = false,
    val lastChecked: Long = 0,
    /** 0..1 while downloading. */
    val progress: Float? = null,
    val phase: Phase = Phase.Idle,
    val error: String? = null,
) {
    enum class Phase { Idle, Downloading, Verifying, NeedsPermission, Installing }

    val showCard: Boolean get() = available != null && !dismissed
}

/** Last check time, dismissed version and the HTTP cache, in plain SharedPreferences. */
interface UpdateStore : ReleaseCache {
    var lastCheck: Long
    var dismissedTag: String?
    /** The version whose "What's new" was last shown (or that was installed fresh). */
    var seenVersion: String?
}

class MemoryUpdateStore : UpdateStore {
    override var etag: String? = null
    override var body: String? = null
    override var retryAfter: Long = 0
    override var lastCheck: Long = 0
    override var dismissedTag: String? = null
    override var seenVersion: String? = null
}

class PrefsUpdateStore(context: PlatformContext) : UpdateStore {
    private val p: KeyValues = context.keyValues("updates")
    override var etag: String? get() = p.getString("etag", null); set(v) = p.edit().putString("etag", v).apply()
    override var body: String? get() = p.getString("body", null); set(v) = p.edit().putString("body", v).apply()
    override var retryAfter: Long get() = p.getLong("retryAfter", 0); set(v) = p.edit().putLong("retryAfter", v).apply()
    override var lastCheck: Long get() = p.getLong("lastCheck", 0); set(v) = p.edit().putLong("lastCheck", v).apply()
    override var dismissedTag: String? get() = p.getString("dismissed", null); set(v) = p.edit().putString("dismissed", v).apply()
    override var seenVersion: String? get() = p.getString("seenVersion", null); set(v) = p.edit().putString("seenVersion", v).apply()
}

/**
 * Checks GitHub Releases (at most every 12 hours, or when asked), downloads the
 * APK, verifies its SHA-256 and signer, and hands it to the system installer.
 * Hop runs no update server. [context] is null in unit tests.
 */
class UpdateManager(
    private val context: PlatformContext?,
    private val source: ReleaseSource,
    private val store: UpdateStore,
    private val scope: CoroutineScope,
    currentVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(UpdateState(current = currentVersion, lastChecked = store.lastCheck))
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    /** On app start: checks unless the last check was less than 12 hours ago. */
    fun checkIfDue() {
        if (clock() - store.lastCheck < INTERVAL_MS) {
            // Still show what we learned last time.
            store.body?.let { GitHubReleaseSource.parse(it) }?.let(::offer)
            return
        }
        check()
    }

    fun check(manual: Boolean = false) {
        // Builds without the updater (F-Droid, Google Play) never look: R8 then drops the
        // download and install code from them.
        if (!social.hop.Edition.updater) return
        if (_state.value.checking) return
        _state.update { it.copy(checking = true, error = null) }
        scope.launch {
            val release = runCatching { source.latest() }.getOrNull()
            store.lastCheck = clock()
            _state.update { it.copy(checking = false, lastChecked = store.lastCheck) }
            if (release != null) offer(release) else _state.update { it.copy(available = null) }
            if (manual && release == null) _state.update { it.copy(error = null) }
        }
    }

    private fun offer(r: Release) {
        val newer = Version.isNewer(r.tag, _state.value.current)
        _state.update { it.copy(available = r.takeIf { newer }, dismissed = newer && store.dismissedTag == r.tag) }
    }

    /** The slim "update ready" row on Home was tapped: show the full card again. */
    fun reopen() {
        store.dismissedTag = null
        _state.update { it.copy(dismissed = false) }
    }

    /**
     * "What's new" to show once on the first launch after an update, or null. [upgraded] says
     * this install replaced an older one (a fresh install records its version and shows nothing).
     */
    fun whatsNew(upgraded: Boolean): WhatsNew.Notes? {
        val current = _state.value.current
        val seen = store.seenVersion
        if (seen == null && !upgraded) {
            store.seenVersion = current
            return null
        }
        if (!WhatsNew.isNewerRelease(current, seen)) return null
        return WhatsNew.notesFor(current)
            ?: store.body?.let { GitHubReleaseSource.parse(it) }?.takeIf { it.version == current }?.let { WhatsNew.Notes(current, it.notes) }
            ?: run { store.seenVersion = current; null }
    }

    fun whatsNewSeen() {
        store.seenVersion = _state.value.current
    }

    fun later() {
        val r = _state.value.available ?: return
        store.dismissedTag = r.tag
        _state.update { it.copy(dismissed = true) }
    }

    /** Downloads, verifies and installs. Asks for "install unknown apps" first if needed. */
    fun update() {
        if (!social.hop.Edition.updater) return
        val ctx = context ?: return
        val r = _state.value.available ?: return
        if (job?.isActive == true) return
        if (!Installer.canInstall(ctx)) {
            _state.update { it.copy(phase = UpdateState.Phase.NeedsPermission) }
            return
        }
        job = scope.launch {
            _state.update { it.copy(phase = UpdateState.Phase.Downloading, progress = 0f, error = null) }
            val result = runCatching {
                val dir = File(ctx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val apk = File(dir, r.apkName)
                val sumsUrl = r.sumsUrl ?: error("This release has no SHA256SUMS file, so Hop can't check it.")
                val expected = Checksums.parse(download(sumsUrl, null)).get(r.apkName)
                    ?: error("SHA256SUMS doesn't list ${r.apkName}.")
                val actual = downloadTo(r.apkUrl, apk, r.apkSize)
                _state.update { it.copy(phase = UpdateState.Phase.Verifying, progress = null) }
                if (!actual.equals(expected, ignoreCase = true)) { apk.delete(); error("The download didn't match its checksum. Nothing was installed.") }
                if (!Installer.sameSigner(ctx, apk)) { apk.delete(); error("This update isn't signed by the same key as your Hop. Nothing was installed.") }
                _state.update { it.copy(phase = UpdateState.Phase.Installing) }
                Installer.install(ctx, apk)
            }
            result.onFailure { e -> _state.update { it.copy(phase = UpdateState.Phase.Idle, progress = null, error = e.message ?: "The update didn't download. Try again later.") } }
        }
    }

    /** The system installer came back (cancelled or failed). */
    fun installFinished(message: String?) {
        _state.update { it.copy(phase = UpdateState.Phase.Idle, progress = null, error = message) }
    }

    fun permissionHandled() = _state.update { it.copy(phase = UpdateState.Phase.Idle) }

    private suspend fun download(url: String, limit: Long?): String = withContext(Dispatchers.IO) {
        val c = source.open(url)
        try {
            if (c.responseCode !in 200..299) error("Download failed (${c.responseCode})")
            c.inputStream.bufferedReader().use { it.readText().take((limit ?: 64_000L).toInt()) }
        } finally { c.disconnect() }
    }

    /** Streams to [file], reporting progress; returns the SHA-256 in hex. */
    private suspend fun downloadTo(url: String, file: File, size: Long): String = withContext(Dispatchers.IO) {
        val c = source.open(url)
        try {
            if (c.responseCode !in 200..299) error("Download failed (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: size
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastReport = 0L
            c.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0 && done - lastReport > 128 * 1024) {
                            lastReport = done
                            _state.update { it.copy(progress = (done.toFloat() / total).coerceIn(0f, 1f)) }
                        }
                    }
                }
            }
            Checksums.hex(digest.digest())
        } finally { c.disconnect() }
    }

    companion object {
        const val INTERVAL_MS = 12 * 60 * 60_000L
        const val REPO = "nareshkarthigeyan/hop"
    }
}
