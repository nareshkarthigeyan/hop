package social.hop.data.feed

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.FeedId
import social.hop.data.model.MsgId
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.ThemeMode

/** A poll being written: the question is the draft's text. */
data class PollDraft(
    val options: List<String> = listOf("", ""),
    val durationSecs: Int = PollDurations.DEFAULT,
)

/** An unsent post, kept on this phone only. */
data class Draft(
    val id: String,
    val text: String,
    val replyTo: MsgId? = null,
    val quote: MsgId? = null,
    val poll: PollDraft? = null,
    val updatedAt: Long,
    /** The rest of an auto-thread: posts 2, 3, … each a reply to the one before. */
    val more: List<String> = emptyList(),
    /** #124: a doodle goes with it (the picture is kept on this phone, [DoodleDrafts]). */
    val doodle: Boolean = false,
) {
    val isEmpty: Boolean get() = !doodle && text.isBlank() && more.all { it.isBlank() } && (poll == null || poll.options.all { it.isBlank() })
}

object PollDurations {
    const val DEFAULT = 24 * 3600
    /** (seconds, label) the composer offers. */
    val choices = listOf(3600 to "1 hour", 6 * 3600 to "6 hours", 24 * 3600 to "1 day", 3 * 24 * 3600 to "3 days", 7 * 24 * 3600 to "7 days")
    fun label(secs: Int) = choices.firstOrNull { it.first == secs }?.second ?: "${secs / 3600} hours"
}

/**
 * Everything the feed features keep on this phone and never publish:
 * appearance, bookmarks, drafts, muted words and blocked accounts.
 */
data class FeedLocalState(
    val themeMode: ThemeMode = ThemeMode.System,
    val palette: HopPalette = HopPalette.Hop,
    /** Newest first. */
    val bookmarks: List<MsgId> = emptyList(),
    /** Newest first. */
    val drafts: List<Draft> = emptyList(),
    val mutedWords: List<String> = emptyList(),
    val blocked: Set<FeedId> = emptySet(),
    /** Off: deleted posts are left out of every list, with no "deleted" placeholder. */
    val showDeleted: Boolean = false,
    /** profile (#97): people put away from "People you may know", one swipe at a time. */
    val peopleAway: Set<FeedId> = emptySet(),
    /** profile (#97): when "People you may know" was put away as a whole (epoch ms); 0 if never. */
    val peopleHiddenAt: Long = 0,
)

/**
 * The store behind [FeedLocalState]. Reads are synchronous ([state]); writes
 * update memory at once and persist in the background, latest state last.
 */
class FeedLocalStore(
    initial: FeedLocalState = FeedLocalState(),
    private val scope: CoroutineScope? = null,
    private val persist: (suspend (FeedLocalState) -> Unit)? = null,
) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<FeedLocalState> = _state.asStateFlow()
    private val writes = Mutex()

    init {
        BlockList.blocked = initial.blocked
    }

    private fun update(f: (FeedLocalState) -> FeedLocalState) {
        val next = _state.updateAndGet(f)
        BlockList.blocked = next.blocked
        val p = persist ?: return
        scope?.launch { writes.withLock { p(_state.value) } }
    }

    fun setThemeMode(mode: ThemeMode) = update { it.copy(themeMode = mode) }
    fun setPalette(palette: HopPalette) = update { it.copy(palette = palette) }

    fun isBookmarked(id: MsgId) = id in _state.value.bookmarks

    /** Returns true if [id] is bookmarked afterwards. */
    fun toggleBookmark(id: MsgId): Boolean {
        val now = !isBookmarked(id)
        update { s -> s.copy(bookmarks = if (now) listOf(id) + (s.bookmarks - id) else s.bookmarks - id) }
        return now
    }

    fun removeBookmark(id: MsgId) = update { it.copy(bookmarks = it.bookmarks - id) }

    /** Saves (or with an empty draft, deletes) [draft], newest first. */
    fun saveDraft(draft: Draft) = update { s ->
        val rest = s.drafts.filterNot { it.id == draft.id }
        s.copy(drafts = if (draft.isEmpty) rest else (listOf(draft) + rest).take(MAX_DRAFTS))
    }

    fun deleteDraft(id: String) = update { s -> s.copy(drafts = s.drafts.filterNot { it.id == id }) }
    fun draft(id: String): Draft? = _state.value.drafts.firstOrNull { it.id == id }

    /** Adds a muted word or phrase; returns false if it is empty or already there. */
    fun addMutedWord(word: String): Boolean {
        val w = MutedWords.normalize(word)
        if (w.isEmpty() || w.length > MAX_MUTED_LENGTH || _state.value.mutedWords.any { it.equals(w, ignoreCase = true) }) return false
        update { it.copy(mutedWords = it.mutedWords + w) }
        return true
    }

    fun removeMutedWord(word: String) = update { it.copy(mutedWords = it.mutedWords - word) }
    fun block(feed: FeedId) = update { it.copy(blocked = it.blocked + feed) }
    fun unblock(feed: FeedId) = update { it.copy(blocked = it.blocked - feed) }
    fun isBlocked(feed: FeedId) = feed in _state.value.blocked
    fun setShowDeleted(on: Boolean) = update { it.copy(showDeleted = on) }

    /** profile (#97): puts one suggestion away, for good and on this device only. */
    fun putPersonAway(feed: FeedId) = update { it.copy(peopleAway = it.peopleAway + feed) }

    /**
     * profile (#97): puts "People you may know" away as a whole, with everyone it is showing, so the
     * section stays quiet until a face it has never offered turns up.
     */
    fun hidePeopleSection(feeds: Collection<FeedId>, now: Long) =
        update { it.copy(peopleAway = it.peopleAway + feeds, peopleHiddenAt = now) }

    companion object {
        const val MAX_DRAFTS = 50
        const val MAX_MUTED_LENGTH = 80

        /** Backed by DataStore; reads the saved state once, synchronously, so the first frame has the right theme. */
        fun persistent(context: PlatformContext, scope: CoroutineScope): FeedLocalStore {
            val ds = context.feedDataStore
            val initial = runCatching { runBlocking { FeedLocalCodec.decode(ds.data.first()) } }.getOrDefault(FeedLocalState())
            return FeedLocalStore(initial, scope) { s -> ds.edit { FeedLocalCodec.encode(it, s) } }
        }
    }
}

/**
 * Refusing calls from blocked accounts: CallManager asks this before it rings.
 * Kept up to date by [FeedLocalStore].
 */
object BlockList {
    @Volatile var blocked: Set<FeedId> = emptySet()

    fun refuses(feed: FeedId): Boolean = feed in blocked
}

private val PlatformContext.feedDataStore: DataStore<Preferences> get() = preferencesDataStore("hop_feed")

internal object FeedLocalCodec {
    private val themeMode = stringPreferencesKey("theme_mode")
    private val palette = stringPreferencesKey("palette")
    private val bookmarks = stringPreferencesKey("bookmarks")
    private val drafts = stringPreferencesKey("drafts")
    private val muted = stringPreferencesKey("muted_words")
    private val blocked = stringSetPreferencesKey("blocked")
    private val showDeleted = androidx.datastore.preferences.core.booleanPreferencesKey("show_deleted")
    private val peopleAway = stringSetPreferencesKey("people_away")
    private val peopleHiddenAt = androidx.datastore.preferences.core.longPreferencesKey("people_hidden_at")

    fun decode(p: Preferences) = FeedLocalState(
        themeMode = p[themeMode]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.System,
        palette = HopPalette.byName(p[palette]),
        bookmarks = p[bookmarks]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList(),
        drafts = p[drafts]?.let { decodeDrafts(it) } ?: emptyList(),
        mutedWords = p[muted]?.let { decodeStrings(it) } ?: emptyList(),
        blocked = p[blocked] ?: emptySet(),
        showDeleted = p[showDeleted] ?: false,
        peopleAway = p[peopleAway] ?: emptySet(),
        peopleHiddenAt = p[peopleHiddenAt] ?: 0,
    )

    fun encode(p: MutablePreferences, s: FeedLocalState) {
        p[themeMode] = s.themeMode.name
        p[palette] = s.palette.name
        p[bookmarks] = s.bookmarks.joinToString("\n")
        p[drafts] = encodeDrafts(s.drafts)
        p[muted] = JSONArray(s.mutedWords).toString()
        p[blocked] = s.blocked
        p[showDeleted] = s.showDeleted
        p[peopleAway] = s.peopleAway
        p[peopleHiddenAt] = s.peopleHiddenAt
    }

    private fun decodeStrings(json: String): List<String> = runCatching {
        val a = JSONArray(json)
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    fun encodeDrafts(drafts: List<Draft>): String = JSONArray().apply {
        for (d in drafts) {
            put(
                JSONObject().apply {
                    put("id", d.id)
                    put("text", d.text)
                    d.replyTo?.let { put("replyTo", it) }
                    d.quote?.let { put("quote", it) }
                    put("updatedAt", d.updatedAt)
                    if (d.more.isNotEmpty()) put("more", JSONArray(d.more))
                    if (d.doodle) put("doodle", true)
                    d.poll?.let { poll ->
                        put("poll", JSONObject().put("options", JSONArray(poll.options)).put("durationSecs", poll.durationSecs))
                    }
                },
            )
        }
    }.toString()

    /** Unreadable entries are skipped, never fatal. */
    fun decodeDrafts(json: String): List<Draft> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                val poll = o.optJSONObject("poll")?.let { p ->
                    val opts = p.getJSONArray("options")
                    PollDraft(List(opts.length()) { opts.getString(it) }, p.optInt("durationSecs", PollDurations.DEFAULT))
                }
                Draft(
                    id = o.getString("id"),
                    text = o.optString("text", ""),
                    replyTo = o.optString("replyTo").takeIf { it.isNotEmpty() },
                    quote = o.optString("quote").takeIf { it.isNotEmpty() },
                    poll = poll,
                    updatedAt = o.optLong("updatedAt", 0L),
                    more = o.optJSONArray("more")?.let { m -> List(m.length()) { m.getString(it) } }.orEmpty(),
                    doodle = o.optBoolean("doodle"),
                )
            }.getOrNull()
        }
    }.getOrDefault(emptyList())
}
