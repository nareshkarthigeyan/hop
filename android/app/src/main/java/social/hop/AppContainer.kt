package social.hop

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import social.hop.data.HopBackend
import social.hop.data.Prefs
import social.hop.data.SeenStore
import social.hop.data.MemorySeenStore
import social.hop.data.DataStoreSeenStore
import social.hop.media.ImageStore
import social.hop.media.NetworkMeter
import social.hop.data.model.NodeConfig
import social.hop.data.model.Profile
import social.hop.service.HopNotifier
import social.hop.service.SyncController

/**
 * Manual dependency injection: one container per process, created in [HopApp].
 * Tests build their own with a FakeBackend and MemoryPrefs.
 */
class AppContainer(
    val context: Context?,
    /** The real backend; the UI reads it through [backend] (feed: local moderation). */
    backend: HopBackend,
    val prefs: Prefs,
    /** True when [backend] is the in-memory demo network. */
    val isDemo: Boolean,
    /** Wall clock for relative timestamps; tests pin it. */
    val clock: () -> Long = System::currentTimeMillis,
    seenStore: SeenStore? = null,
    /** Where app updates are looked up. Null: GitHub Releases in the app, nothing in unit tests. */
    releaseSource: social.hop.update.ReleaseSource? = null,
    updateStore: social.hop.update.UpdateStore? = null,
    defaultPubsStore: social.hop.data.DefaultPubsStore? = null,
    pubsFetcher: social.hop.data.PubsFetcher? = null,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // feed: appearance, bookmarks, drafts, muted words and blocks, kept on this phone.
    val feedLocal: social.hop.data.feed.FeedLocalStore =
        context?.let { social.hop.data.feed.FeedLocalStore.persistent(it, scope) } ?: social.hop.data.feed.FeedLocalStore()

    /** A theme the app wears instead of the saved one, never saved: the onboarding theme tour. */
    val themePreview = MutableStateFlow<social.hop.ui.theme.ThemeLook?>(null)

    /** #124: doodles of saved post drafts (nothing kept without a context: tests, previews). */
    val doodleDrafts: social.hop.data.feed.DoodleDrafts by lazy {
        social.hop.data.feed.DoodleDrafts(context?.filesDir?.let { java.io.File(it, "draft-doodles") })
    }

    /** Everything the UI reads, with blocked accounts and muted words filtered out (feed). */
    val backend: HopBackend = social.hop.data.feed.FilteredBackend(backend, feedLocal)

    /** The backend without local filtering (e.g. to reach FakeBackend's test hooks). */
    val rawBackend: HopBackend get() = (backend as social.hop.data.feed.FilteredBackend).inner

    /** Replies already seen in the feed (they load folded). */
    val seen: SeenStore = seenStore ?: context?.let { DataStoreSeenStore(it, scope) } ?: MemorySeenStore()

    /** Decoded post images and the full-screen viewer. */
    val images = ImageStore(backend, scope).also { it.start() }
    // links: link cards' metadata and pictures, and display names for @mentions.
    val links = social.hop.links.LinkPreviews(context, prefs, scope)
    /** Pages to open when a sideways swipe arrives at Home or Messages (see ui/SwipeTabs.kt). */
    val tabSwipe = social.hop.ui.TabSwipe()
    /** Whether photos block screenshots (Settings → Privacy). Off until the person turns it on. */
    val blockPhotoScreenshots: kotlinx.coroutines.flow.StateFlow<Boolean> =
        prefs.settings.map { it.blockPhotoScreenshots }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    /** The photo grid layout the person picked (Portrait until they choose). */
    val photoGrid: kotlinx.coroutines.flow.StateFlow<social.hop.data.PhotoGridStyle> =
        prefs.settings.map { it.photoGrid }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, social.hop.data.PhotoGridStyle.Portrait)
    val mentions = social.hop.links.MentionDirectory(this.backend, scope, clock).also { it.start() }
    /** Karma totals for what is on screen, and my tier-ups. */
    val karma = social.hop.data.KarmaRepository(this.backend, scope).also { it.start() }

    /** fix091: game moves on their way, kept on disk until the core has them. */
    val gameOutbox = social.hop.data.GameOutbox(
        this.backend, scope, context?.filesDir?.let { java.io.File(it, "game-outbox.json") }, clock,
    ) { chat -> social.hop.ui.messages.ChatApps.touched(chat) }

    val session = Session(backend, prefs) { applyMediaSettings(); syncDefaultPubs(); gameOutbox.resume() }

    /** Default pubs (baked list, refreshed daily from GitHub). Not in demo mode. */
    val defaultPubs = social.hop.data.DefaultPubs(
        backend,
        prefs,
        defaultPubsStore ?: context?.let { social.hop.data.PrefsDefaultPubsStore(it) } ?: social.hop.data.MemoryDefaultPubsStore(),
        pubsFetcher ?: if (context != null && !isDemo) social.hop.data.HttpPubsFetcher() else null,
        clock,
    )

    /**
     * Once a node is open (a new identity during onboarding, or any start):
     * join default pubs not yet joined, then refresh the list if a day old.
     */
    fun syncDefaultPubs() {
        if (isDemo || !BuildConfig.JOIN_DEFAULT_PUBS) return
        scope.launch {
            runCatching { defaultPubs.apply() }
            if (runCatching { defaultPubs.refreshIfDue() }.getOrDefault(false)) runCatching { defaultPubs.apply() }
        }
    }

    /** Metered or not, reported to the core whenever it changes. */
    val network: NetworkMeter? = context?.let { NetworkMeter(it).also { m -> m.start() } }

    /** reconnect (#124): un-sticks the node's networking (driven by [SyncController] and [HopService]). */
    val watchdog = social.hop.service.NetworkWatchdog(
        backend = this.backend,
        hasNetwork = { network?.hasValidatedNetwork() ?: true },
        clock = clock,
    )

    init {
        network?.let { meter ->
            scope.launch {
                meter.metered.collect { m -> if (session.opened) runCatching { backend.setNetworkMetered(m) } }
            }
            // reconnect (#124): the core cannot see network changes on Android.
            scope.launch {
                meter.changes.collect { why -> if (session.opened) watchdog.networkEvent(why) }
            }
        }
        // money lane (#94): finishes downloads and resumes transfers after a restart.
        if (context != null) social.hop.ui.files.FileTransfers.of(this)
    }

    /** Pushes the image cache limit, auto-download choice and network cost to an open node. */
    suspend fun applyMediaSettings() {
        val s = prefs.current()
        runCatching { backend.setImageCacheLimit(s.imageCacheBytes) }
        runCatching { backend.setAutoDownloadNetwork(s.autoDownloadNetwork) }
        network?.let { runCatching { backend.setNetworkMetered(it.metered.value) } }
    }
    /** In-app updates from GitHub Releases (never checked in F-Droid builds: Edition.updater). */
    val updates: social.hop.update.UpdateManager = run {
        val store = updateStore ?: context?.let { social.hop.update.PrefsUpdateStore(it) } ?: social.hop.update.MemoryUpdateStore()
        val feed = social.hop.BuildConfig.UPDATE_FEED_URL
        val source = releaseSource
            ?: if (feed.isNotEmpty()) social.hop.update.UrlReleaseSource(feed)
            else social.hop.update.GitHubReleaseSource(social.hop.update.UpdateManager.REPO, store, clock)
        social.hop.update.UpdateManager(context, source, store, scope, social.hop.BuildConfig.VERSION_NAME, clock).also {
            if (social.hop.Edition.updater && (context != null || releaseSource != null)) it.checkIfDue()
        }
    }

    /** The one call at a time. */
    val calls = social.hop.call.CallManager(context, backend, scope, clock).also { it.start() }
    /** jam: the one Jam (listen and watch together) at a time. */
    val jam = social.hop.jam.JamManager(
        backend, scope, clock,
        context?.let { social.hop.jam.JamLogStore.FileStore(java.io.File(it.filesDir, "jam_logs.json")) } ?: social.hop.jam.JamLogStore.Memory(),
        // The head-bob's tempo (Deezer, title and artist only); not in unit tests.
        tempoSource = context?.let { social.hop.jam.JamTempo() },
    ).also { m ->
        m.showToFriends = { prefs.current().jamShowFriends }
        m.start()
        // Video or audio is this phone's choice, kept across Jams and restarts.
        context?.getSharedPreferences("jam", android.content.Context.MODE_PRIVATE)?.let { p ->
            p.getString("mode", null)?.let { s -> social.hop.jam.JamMode.entries.firstOrNull { it.name == s } }?.let { m.mode.value = it }
            scope.launch { m.mode.collect { p.edit().putString("mode", it.name).apply() } }
        }
    }
    /** jam (#125): my music library (saved songs, playlists, Recently played), on this phone only. */
    val music = social.hop.jam.MusicLibrary(
        context?.let { social.hop.jam.MusicLibrary.Store.FileStore(java.io.File(it.filesDir, "music_library.json")) } ?: social.hop.jam.MusicLibrary.Store.Memory(),
        clock,
        writer = if (context != null) ({ r -> scope.launch(Dispatchers.IO) { r.run() } }) else ({ r -> r.run() }),
    )
    /** jam (#125): suggestions from YouTube's radio, asked by this phone; never in unit tests. */
    val radio: social.hop.jam.JamRadio = if (context != null) social.hop.jam.JamRadio(clock = clock) else social.hop.jam.JamRadio.Offline
    /** jam (#125): Keep it going, when this phone acts for the room. */
    val autoplay = social.hop.jam.JamAutoplay(jam, radio, scope) { context == null || !social.hop.jam.JamPlayback.heldHere }.also { it.start() }

    init {
        // jam (#125): Recently played, every song a Jam I'm in plays.
        scope.launch {
            jam.jam
                .map { j -> j?.takeIf { it.playing && !it.finished }?.let { it.room to it.currentTrack } }
                .distinctUntilChanged { a, b -> a?.first == b?.first && a?.second?.id == b?.second?.id }
                .collect { p ->
                    val t = p?.second ?: return@collect
                    music.played(social.hop.jam.Song.of(t), by = if (t.addedBy.isMe) "" else t.addedBy.name, byMe = t.addedBy.isMe)
                }
        }
    }

    /** jam (#116): Continue in Jam, what another app is playing, offered on Home. */
    val nowPlaying: social.hop.jam.NowPlayingSource = context?.let { social.hop.jam.AndroidNowPlaying(it.applicationContext) } ?: social.hop.jam.NowPlayingSource.None
    val continueJam = social.hop.jam.ContinueJam(jam, this.backend, nowPlaying, scope, clock, enabled = { prefs.current().jamContinue })
        .also { social.hop.jam.ContinueJam.watch(context, it) }
    /** profile: birthdays (#101): mine, friends' for the Home banner, and reminders. */
    val birthdays = social.hop.data.BirthdayRepository(
        backend,
        context?.let { social.hop.data.PrefsBirthdayStore(it) } ?: social.hop.data.MemoryBirthdayStore(),
        scope, clock,
        notify = context?.let { c -> { list -> social.hop.service.BirthdayNotifications.show(c, list) } },
    ).also { if (context != null) { it.start(); social.hop.service.BirthdayWorker.schedule(context) } }
    val sync: SyncController? = context?.let { SyncController(it, this) }
    val notifier: HopNotifier? = context?.let { HopNotifier(it, this) }

    /** One-line confirmations and errors, shown by the root snackbar host. */
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    fun toast(message: String) {
        toasts.tryEmit(message)
    }

    /** Your invite code, reused for a while instead of minting one per share. */
    val invites = social.hop.data.InviteCache(context, backend, clock)

    /** The post whose share sheet is open (PostShareSheet, shown by HopRoot). */
    val sharing = MutableStateFlow<social.hop.data.model.Post?>(null)

    /** Someone a post's ⋯ menu asked to block: HopRoot asks to confirm, then [block]s. */
    val blocking = MutableStateFlow<social.hop.data.model.Profile?>(null)

    /** feed: blocking is local. Unfollow, then hide them everywhere (as on their profile). */
    suspend fun block(p: social.hop.data.model.Profile) {
        feedLocal.block(p.feed)
        if (p.iFollow) runCatching { backend.unfollow(p.feed) }
    }

    /** The post you just sent: the timeline plays the hop trail on it once. */
    val justPosted = MutableStateFlow<String?>(null)

    /**
     * An invite code that arrived from outside (a hop: link, text shared to Hop).
     * Onboarding or the invite screen picks it up and pre-fills it.
     */
    val pendingInvite = MutableStateFlow<String?>(null)

    /** chat: a chat was opened (and so marked read): unread badges refresh. */
    val chatsRead = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** chat: emoji I reacted with lately (the picker's Recent row), kept on this phone. */
    val emojiRecents: social.hop.data.EmojiRecents by lazy {
        context?.let { social.hop.data.SharedPrefsEmojiRecents(it) } ?: social.hop.data.MemoryEmojiRecents()
    }

    /** First-run memory: permission prompts already shown, a pending invite, the Home checklist. */
    val starter: social.hop.data.StarterPrefs =
        context?.let { social.hop.data.StarterPrefs.persistent(it) } ?: social.hop.data.StarterPrefs.inMemory()

    // chat: per-chat mute and pin, kept on this phone.
    val chatPrefs: social.hop.data.ChatPrefs by lazy {
        context?.let { social.hop.data.DataStoreChatPrefs(it, scope) } ?: social.hop.data.MemoryChatPrefs()
    }

    /** 0.6: declined friend requests and nudge quiet periods, kept on this phone. */
    /** chat lane (#99): nudge kinds, the pop-up, the shake and nudge wars. */
    val nudges: social.hop.service.NudgeCenter by lazy { social.hop.service.NudgeCenter(context, this) }

    /** chat lane (#121): view-once keys (keystore-wrapped, in the no-backup dir) and receipts. */
    val viewOnce: social.hop.service.ViewOnceCenter by lazy {
        val dir = context?.let { social.hop.service.ViewOnceCenter.dir(it.noBackupFilesDir) }
            ?: kotlin.io.path.createTempDirectory("viewonce").toFile()
        val wrap = if (context != null) social.hop.service.KeystoreKeyWrap() else social.hop.service.MemoryKeyWrap()
        social.hop.service.ViewOnceCenter(this, social.hop.data.ViewOnceVault(dir, wrap, clock))
    }

    val friendPrefs: social.hop.data.FriendPrefs by lazy {
        context?.let { social.hop.data.DataStoreFriendPrefs(it, scope) } ?: social.hop.data.MemoryFriendPrefs()
    }

    // ---- growth -------------------------------------------------------------

    /** Text or pictures shared into Hop, waiting on the share screen (held through onboarding). */
    val shareInbox = MutableStateFlow<social.hop.share.SharePayload?>(null) // growth

    /** A share the person chose to post: the composer picks it up once. */
    val shareDraft = MutableStateFlow<social.hop.share.SharePayload?>(null) // growth
}

/** Opens the node exactly once per process, whoever asks first (UI, worker, service). */
class Session(private val backend: HopBackend, private val prefs: Prefs, private val onOpened: suspend () -> Unit = {}) {
    private val mutex = Mutex()
    @Volatile var opened: Boolean = false
        private set

    suspend fun config(): NodeConfig {
        val s = prefs.current()
        return NodeConfig(pubs = s.pubs, relayMode = s.syncMode == social.hop.data.SyncMode.FullRelay)
    }

    /** Returns the identity if one exists, opening the node if needed. Null before onboarding. */
    suspend fun ensureOpen(): Profile? = mutex.withLock {
        if (opened) return@withLock backend.me()
        if (!backend.hasIdentity()) return@withLock null
        val me = backend.open(config())
        opened = true
        onOpened()
        me
    }

    suspend fun create(): Profile = mutex.withLock {
        val me = backend.createIdentity(config())
        opened = true
        onOpened()
        me
    }

    suspend fun restore(words: String): Profile = mutex.withLock {
        val me = backend.restoreIdentity(words, config())
        opened = true
        onOpened()
        me
    }
}
