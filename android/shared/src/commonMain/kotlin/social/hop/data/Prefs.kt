package social.hop.data

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

enum class SyncMode(val title: String, val detail: String) {
    FullRelay(
        "Full relay",
        "When charging on Wi-Fi, stay connected and carry friends' posts to each other. Otherwise sync lightly.",
    ),
    Light(
        "Light",
        "Sync every 15 minutes or so. Easiest on the battery.",
    ),
    AlwaysOn(
        "Always on",
        "Stay connected all the time. Posts and messages arrive instantly. Uses more battery.",
    ),
}

data class AppSettings(
    // Always on by default: with no servers, posts and messages only flow while
    // some phone is online, and new users judge Hop by whether things arrive.
    val syncMode: SyncMode = SyncMode.AlwaysOn,
    val pubs: List<String> = emptyList(),
    val onboardingDone: Boolean = false,
    val demoMode: Boolean = false,
    /** Byte limit for other people's images (own images are pinned). 50 MB to 2 GB. */
    val imageCacheBytes: Long = DEFAULT_IMAGE_CACHE,
    /** Fetch friends-of-friends' images automatically on unmetered networks. */
    val autoDownloadNetwork: Boolean = false,
    /** links: fetch previews (title, picture) for links in posts and chats. Reveals this phone's IP to the site. */
    val linkPreviews: Boolean = true,
    /** Photos can't be screenshotted or screen-recorded while they are on screen (Android's secure-window flag). */
    val blockPhotoScreenshots: Boolean = false,
    val photoGrid: PhotoGridStyle = PhotoGridStyle.Portrait,
    val feedFilter: FeedFilter = FeedFilter.Everything,
    /** jam: a Jam keeps playing with the app hidden or the screen off (only where [social.hop.Edition.jamBackgroundPlay]). */
    val jamBackground: Boolean = true,
    /** The [social.hop.ui.onboarding.Consent.VERSION] this person agreed to; 0 if never. */
    val consentVersion: Int = 0,
    /** When they agreed (epoch millis); 0 if never. */
    val consentAt: Long = 0,
    /** jam (#92): my friends see when I'm in a personal Jam. */
    val jamShowFriends: Boolean = true,
    /** jam (#116): offer to bring what another app is playing into a Jam (needs Notification access). */
    val jamContinue: Boolean = true,
) {
    companion object {
        const val DEFAULT_IMAGE_CACHE = 200L * 1024 * 1024
        const val MIN_IMAGE_CACHE = 50L * 1024 * 1024
        const val MAX_IMAGE_CACHE = 2048L * 1024 * 1024
    }
}

/** App settings. An interface so tests and previews can keep them in memory. */
interface Prefs {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings = settings.first()
    suspend fun setSyncMode(mode: SyncMode)
    suspend fun setPubs(pubs: List<String>)
    suspend fun setOnboardingDone(done: Boolean)
    suspend fun setDemoMode(on: Boolean)
    suspend fun setImageCacheBytes(bytes: Long)
    suspend fun setAutoDownloadNetwork(on: Boolean)
    suspend fun setLinkPreviews(on: Boolean) // links
    suspend fun setBlockPhotoScreenshots(on: Boolean)
    suspend fun setPhotoGrid(style: PhotoGridStyle)
    suspend fun setFeedFilter(filter: FeedFilter)
    suspend fun setJamBackground(on: Boolean)
    /** Records agreeing to consent [version] at [at] (epoch millis). */
    suspend fun setConsent(version: Int, at: Long)
    suspend fun setJamShowFriends(on: Boolean)
    suspend fun setJamContinue(on: Boolean)
}

private val PlatformContext.dataStore: DataStore<Preferences> get() = preferencesDataStore("hop_settings")

class DataStorePrefs(private val context: PlatformContext, private val demoDefault: Boolean) : Prefs {
    private object Keys {
        val syncMode = stringPreferencesKey("sync_mode")
        val pubs = stringSetPreferencesKey("pubs")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val demoMode = booleanPreferencesKey("demo_mode")
        val imageCache = longPreferencesKey("image_cache_bytes")
        val autoNet = booleanPreferencesKey("auto_download_network")
        val linkPreviews = booleanPreferencesKey("link_previews") // links
        val blockShots = booleanPreferencesKey("block_photo_screenshots")
        val photoGrid = stringPreferencesKey("photo_grid")
        val feedFilter = stringPreferencesKey("feed_filter")
        val jamBackground = booleanPreferencesKey("jam_background")
        val consentVersion = intPreferencesKey("consent_version")
        val consentAt = longPreferencesKey("consent_at")
        val jamShowFriends = booleanPreferencesKey("jam_show_friends")
        val jamContinue = booleanPreferencesKey("jam_continue")
    }

    override val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            syncMode = p[Keys.syncMode]?.let { runCatching { SyncMode.valueOf(it) }.getOrNull() } ?: SyncMode.AlwaysOn,
            pubs = p[Keys.pubs]?.sorted() ?: emptyList(),
            onboardingDone = p[Keys.onboardingDone] ?: false,
            demoMode = p[Keys.demoMode] ?: demoDefault,
            imageCacheBytes = p[Keys.imageCache] ?: AppSettings.DEFAULT_IMAGE_CACHE,
            autoDownloadNetwork = p[Keys.autoNet] ?: false,
            linkPreviews = p[Keys.linkPreviews] ?: true,
            blockPhotoScreenshots = p[Keys.blockShots] ?: false,
            photoGrid = p[Keys.photoGrid]?.let { runCatching { PhotoGridStyle.valueOf(it) }.getOrNull() } ?: PhotoGridStyle.Portrait,
            feedFilter = p[Keys.feedFilter]?.let { runCatching { FeedFilter.valueOf(it) }.getOrNull() } ?: FeedFilter.Everything,
            jamBackground = p[Keys.jamBackground] ?: true,
            consentVersion = p[Keys.consentVersion] ?: 0,
            consentAt = p[Keys.consentAt] ?: 0,
            jamShowFriends = p[Keys.jamShowFriends] ?: true,
            jamContinue = p[Keys.jamContinue] ?: true,
        )
    }

    override suspend fun setSyncMode(mode: SyncMode) {
        context.dataStore.edit { it[Keys.syncMode] = mode.name }
    }

    override suspend fun setPubs(pubs: List<String>) {
        context.dataStore.edit { it[Keys.pubs] = pubs.toSet() }
    }

    override suspend fun setOnboardingDone(done: Boolean) {
        context.dataStore.edit { it[Keys.onboardingDone] = done }
    }

    override suspend fun setDemoMode(on: Boolean) {
        context.dataStore.edit { it[Keys.demoMode] = on }
    }

    override suspend fun setImageCacheBytes(bytes: Long) {
        context.dataStore.edit { it[Keys.imageCache] = bytes }
    }

    override suspend fun setAutoDownloadNetwork(on: Boolean) {
        context.dataStore.edit { it[Keys.autoNet] = on }
    }

    override suspend fun setLinkPreviews(on: Boolean) {
        context.dataStore.edit { it[Keys.linkPreviews] = on }
    }

    override suspend fun setBlockPhotoScreenshots(on: Boolean) {
        context.dataStore.edit { it[Keys.blockShots] = on }
    }

    override suspend fun setPhotoGrid(style: PhotoGridStyle) {
        context.dataStore.edit { it[Keys.photoGrid] = style.name }
    }

    override suspend fun setFeedFilter(filter: FeedFilter) {
        context.dataStore.edit { it[Keys.feedFilter] = filter.name }
    }

    override suspend fun setJamBackground(on: Boolean) {
        context.dataStore.edit { it[Keys.jamBackground] = on }
    }

    override suspend fun setConsent(version: Int, at: Long) {
        context.dataStore.edit {
            it[Keys.consentVersion] = version
            it[Keys.consentAt] = at
        }
    }

    override suspend fun setJamShowFriends(on: Boolean) {
        context.dataStore.edit { it[Keys.jamShowFriends] = on }
    }

    override suspend fun setJamContinue(on: Boolean) {
        context.dataStore.edit { it[Keys.jamContinue] = on }
    }
}

class MemoryPrefs(initial: AppSettings = AppSettings()) : Prefs {
    private val state = MutableStateFlow(initial)
    override val settings: Flow<AppSettings> = state
    override suspend fun setSyncMode(mode: SyncMode) = state.update { it.copy(syncMode = mode) }
    override suspend fun setPubs(pubs: List<String>) = state.update { it.copy(pubs = pubs) }
    override suspend fun setOnboardingDone(done: Boolean) = state.update { it.copy(onboardingDone = done) }
    override suspend fun setDemoMode(on: Boolean) = state.update { it.copy(demoMode = on) }
    override suspend fun setImageCacheBytes(bytes: Long) = state.update { it.copy(imageCacheBytes = bytes) }
    override suspend fun setAutoDownloadNetwork(on: Boolean) = state.update { it.copy(autoDownloadNetwork = on) }
    override suspend fun setLinkPreviews(on: Boolean) = state.update { it.copy(linkPreviews = on) }
    override suspend fun setBlockPhotoScreenshots(on: Boolean) = state.update { it.copy(blockPhotoScreenshots = on) }
    override suspend fun setPhotoGrid(style: PhotoGridStyle) = state.update { it.copy(photoGrid = style) }
    override suspend fun setFeedFilter(filter: FeedFilter) = state.update { it.copy(feedFilter = filter) }
    override suspend fun setJamBackground(on: Boolean) = state.update { it.copy(jamBackground = on) }
    override suspend fun setConsent(version: Int, at: Long) = state.update { it.copy(consentVersion = version, consentAt = at) }
    override suspend fun setJamShowFriends(on: Boolean) = state.update { it.copy(jamShowFriends = on) }
    override suspend fun setJamContinue(on: Boolean) = state.update { it.copy(jamContinue = on) }
}
