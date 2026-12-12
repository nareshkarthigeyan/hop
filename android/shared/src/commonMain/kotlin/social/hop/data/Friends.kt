package social.hop.data

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.data.model.FeedId
import social.hop.data.model.Profile

/*
 * 0.6 friends: a friend is a mutual follow. Pure rules here (unit-tested); the
 * declined requests and the nudge quiet periods are kept on this phone only.
 */

/** Where I stand with someone. */
enum class FriendState {
    /** Neither follows the other (or I declined their request): "Add friend". */
    None,
    /** I follow them, they don't follow me yet: "Requested". */
    Requested,
    /** They follow me, I don't follow them: "Accept". */
    Incoming,
    /** Mutual: "Friends". */
    Friends,
}

object FriendRules {
    fun state(iFollow: Boolean, followsMe: Boolean, declined: Boolean = false): FriendState = when {
        iFollow && followsMe -> FriendState.Friends
        iFollow -> FriendState.Requested
        followsMe && !declined -> FriendState.Incoming
        else -> FriendState.None
    }

    fun state(p: Profile, declined: Set<FeedId> = emptySet()): FriendState =
        if (p.isMe) FriendState.None else state(p.iFollow, p.followsMe, p.feed in declined)

    /** The button text for each state. */
    fun label(s: FriendState): String = when (s) {
        FriendState.None -> "Add friend"
        FriendState.Requested -> "Requested"
        FriendState.Incoming -> "Accept"
        FriendState.Friends -> "Friends"
    }

    /** Tapping the button follows ([None], [Incoming]) or, after a confirm, unfollows. */
    fun follows(s: FriendState): Boolean = s == FriendState.None || s == FriendState.Incoming

    /** The confirm before a tap unfollows; null when the tap needs no confirm. */
    fun confirm(s: FriendState, name: String): String? = when (s) {
        FriendState.Friends -> "Remove $name as a friend?"
        FriendState.Requested -> "Cancel your friend request to $name?"
        else -> null
    }

    /** "1 friend", "12 friends". */
    fun count(n: Int): String = if (n == 1) "1 friend" else "$n friends"

    /** Requests still to show: [incoming] without the ones I declined. */
    fun visibleRequests(incoming: List<Profile>, declined: Set<FeedId>): List<Profile> = incoming.filter { it.feed !in declined }

    /**
     * Declines to keep. One that no longer follows me is forgotten, so if they follow me
     * again later (unfollow, then follow) it shows as a new request.
     */
    fun keepDeclined(declined: Set<FeedId>, incoming: Collection<FeedId>): Set<FeedId> = declined.intersect(incoming.toSet())
}

object NudgeRules {
    /** One nudge per friend per hour, each way. Matches the core's limit. */
    const val INTERVAL_MS: Long = 60 * 60 * 1000L

    /** How long before I can nudge again, given my last nudge to them; 0 = now. */
    fun waitMs(lastSent: Long?, now: Long): Long = if (lastSent == null) 0 else (lastSent + INTERVAL_MS - now).coerceAtLeast(0)

    /** chat lane: a nudge war waits this long for the next reply. Matches the core. */
    const val WAR_WINDOW_MS: Long = 10 * 60 * 1000L

    /** chat lane: shortest gap between two of my replies in a nudge war. Matches the core. */
    const val WAR_REPLY_GAP_MS: Long = 5_000L

    /** chat lane: replying to their nudge: theirs is the newest of ours and still fresh. */
    fun isReply(now: Long, mine: Long?, theirs: Long?): Boolean =
        theirs != null && now - theirs <= WAR_WINDOW_MS && (mine == null || theirs > mine)

    /**
     * chat lane: how long before I can nudge, given when each of us last nudged; 0 = now. A reply
     * in a nudge war only waits for [WAR_REPLY_GAP_MS]; otherwise the hourly rule applies.
     */
    fun waitMs(now: Long, mine: Long?, theirs: Long?): Long =
        if (isReply(now, mine, theirs)) (if (mine == null) 0 else (mine + WAR_REPLY_GAP_MS - now).coerceAtLeast(0)) else waitMs(mine, now)

    /** chat lane (#99): the same, from our nudges, oldest first ([nudgeMarks]). */
    fun waitMs(now: Long, marks: List<NudgeMark>): Long =
        waitMs(now, marks.lastOrNull { it.fromMe }?.ts, marks.lastOrNull { !it.fromMe }?.ts)

    /** Whole minutes, rounded up: "try again in 42 min". */
    fun waitMinutes(waitMs: Long): Long = (waitMs + 59_999) / 60_000

    /** The button stays short so it never pushes the rest of its row aside; the wait goes under it ([waitText]). */
    fun label(waitMs: Long): String = if (waitMs <= 0) "Nudge" else "Nudged"

    /** The line under the profile's friends row while a nudge is cooling down; null when it isn't. */
    fun waitText(waitMs: Long): String? = if (waitMs <= 0) null else "You can nudge again in ${waitMinutes(waitMs)} min"

    /**
     * Whether a nudge sent at [ts] gets a notification. Not when the last one I was
     * notified about from that person ([lastNotified]) is under an hour older, and not
     * for an old nudge that only now arrived (a phone catching up after days away).
     */
    fun shouldNotify(lastNotified: Long?, ts: Long, now: Long): Boolean {
        if (now - ts > INTERVAL_MS) return false
        return lastNotified == null || ts - lastNotified >= INTERVAL_MS
    }

    fun notificationTitle(name: String) = "$name nudged you 👋"

    /** The centred row in a chat. */
    fun rowText(fromMe: Boolean, name: String) = if (fromMe) "You nudged $name" else "$name nudged you"
}

/** Friend choices kept on this phone: declined requests and when each friend's nudge last alerted me. */
interface FriendPrefs {
    val declined: StateFlow<Set<FeedId>>
    fun decline(feed: FeedId)
    /** Forgets declines of people who no longer follow me (see [FriendRules.keepDeclined]). */
    fun keepDeclined(incoming: Collection<FeedId>)
    fun lastNudgeNotified(feed: FeedId): Long?
    fun setNudgeNotified(feed: FeedId, ts: Long)
}

open class MemoryFriendPrefs : FriendPrefs {
    protected val _declined = MutableStateFlow<Set<FeedId>>(emptySet())
    protected val notified = HashMap<FeedId, Long>()
    override val declined: StateFlow<Set<FeedId>> = _declined.asStateFlow()

    override fun decline(feed: FeedId) {
        _declined.update { it + feed }
        saved()
    }

    override fun keepDeclined(incoming: Collection<FeedId>) {
        val before = _declined.value
        val after = FriendRules.keepDeclined(before, incoming)
        if (after != before) {
            _declined.value = after
            saved()
        }
    }

    override fun lastNudgeNotified(feed: FeedId): Long? = synchronized(notified) { notified[feed] }

    override fun setNudgeNotified(feed: FeedId, ts: Long) {
        synchronized(notified) { notified[feed] = ts }
        saved()
    }

    /** Called after every change; the stored version writes to disk. */
    protected open fun saved() {}

    /** `feed=ts` lines for storage. */
    protected fun notifiedLines(): Set<String> = synchronized(notified) { notified.map { (k, v) -> "$k=$v" }.toSet() }

    protected fun loadNotified(lines: Set<String>) = synchronized(notified) {
        for (e in lines) {
            val cut = e.lastIndexOf('=')
            if (cut > 0) e.substring(cut + 1).toLongOrNull()?.let { notified.putIfAbsent(e.substring(0, cut), it) }
        }
    }
}

private val PlatformContext.friendPrefsStore: DataStore<Preferences> get() = preferencesDataStore("hop_friends")

class DataStoreFriendPrefs(private val context: PlatformContext, private val scope: CoroutineScope) : MemoryFriendPrefs() {
    private val declinedKey = stringSetPreferencesKey("declined")
    private val notifiedKey = stringSetPreferencesKey("nudge_notified")

    init {
        scope.launch {
            val p = runCatching { context.friendPrefsStore.data.first() }.getOrNull() ?: return@launch
            _declined.update { it + p[declinedKey].orEmpty() }
            loadNotified(p[notifiedKey].orEmpty())
        }
    }

    override fun saved() {
        val declined = _declined.value
        val lines = notifiedLines()
        scope.launch {
            runCatching {
                context.friendPrefsStore.edit {
                    it[declinedKey] = declined
                    it[notifiedKey] = lines
                }
            }
        }
    }
}
