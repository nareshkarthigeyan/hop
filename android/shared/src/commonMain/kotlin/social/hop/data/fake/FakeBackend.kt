package social.hop.data.fake

import social.hop.platform.DeviceWords
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.data.HopBackend
import social.hop.data.hopLength
import social.hop.data.model.CallMediaListener
import social.hop.data.model.CallState
import social.hop.data.model.CallStats
import social.hop.data.model.CallUpdate
import social.hop.data.model.ChatMessage
import social.hop.data.model.Group
import social.hop.data.model.GroupMessage
import social.hop.data.model.ImageInput
import social.hop.data.model.NotificationGroup
import social.hop.data.model.NotificationPriority
import social.hop.data.model.PostImage
import social.hop.data.model.ReplySummary
import social.hop.data.model.StorageUsage
import social.hop.data.model.priority
import social.hop.data.model.Conversation
import social.hop.data.model.FeedId
import social.hop.data.model.HopEvent
import social.hop.data.model.HopException
import social.hop.data.model.Limits
import social.hop.data.model.MsgId
import social.hop.data.model.NodeConfig
import social.hop.data.model.NodeStatus
import social.hop.data.model.Notification
import social.hop.data.model.NotificationKind
import social.hop.data.model.Post
import social.hop.data.model.Profile
import social.hop.data.model.QuotedPost
import social.hop.data.model.SearchResults
import social.hop.data.model.Thread
import social.hop.data.model.Poll // feed
import social.hop.data.model.PollLimits // feed

/**
 * A complete in-memory Hop node. Used for previews, tests and the debug-only demo
 * mode. Everything is deterministic given the [clock]; with [simulateActivity]
 * friends react to your posts and answer your messages a moment later.
 */
class FakeBackend(
    private val clock: () -> Long = System::currentTimeMillis,
    private val simulateActivity: Boolean = false,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Start with an identity already joined to the demo network. */
    startOnboarded: Boolean = false,
    /** Runs simulated activity (call progress, image downloads, replies). Tests pass their dispatcher. */
    activityDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Media for the simulated call peer (synthetic video on the phone). Null: loop our own media back. */
    private val peerMedia: FakePeerMedia? = null,
    /** multi-device (#126): the demo's devices (FakeDevices.kt). */
    private val fakeDevices: FakeDevices = FakeDevices(clock),
) : HopBackend, social.hop.data.DeviceBackend by fakeDevices {

    // ---- State ----------------------------------------------------------------

    private class UserRec(
        val feed: FeedId,
        val key: ByteArray,
        val generatedName: String,
        val handle: String,
        var displayName: String?,
        var bio: String?,
        var avatar: ByteArray? = null,
    )

    private class ImgRec(
        val hash: String,
        val width: Int,
        val height: Int,
        val preview: ByteArray,
        val mime: String,
        val scene: FakeImages.Scene? = null,
        val variant: Int = 0,
    )

    private class PostRec(
        val id: MsgId,
        val author: FeedId,
        var text: String?,
        val ts: Long,
        val replyTo: MsgId?,
        val quote: MsgId?,
        val images: List<ImgRec> = emptyList(),
        /** Shared with the photo flow. */
        var photo: Boolean = false,
        /** Shared quietly (profile only). */
        var quiet: Boolean = false,
        /** The album the author put the photo in ("" for none). */
        var album: String = "",
    )

    private class RepostRec(val by: FeedId, val target: MsgId, val ts: Long)
    private class LikeRec(val by: FeedId, val target: MsgId, val ts: Long)
    private class NotifRec(
        val id: String,
        val kind: NotificationKind,
        val actor: FeedId,
        val post: MsgId?,
        val ts: Long,
        var read: Boolean = false,
    )

    private class ChatRec(val id: String, val fromMe: Boolean, val text: String, val ts: Long)

    private val lock = Any()
    private val users = LinkedHashMap<FeedId, UserRec>()
    private val slugs = HashMap<String, FeedId>()
    private val follows = HashMap<FeedId, MutableSet<FeedId>>()
    /** account: who joined through whose invite (acceptor to inviter and when); the first one counts. */
    private val joinedVia = HashMap<FeedId, Pair<FeedId, Long>>()
    private val blocked = HashSet<FeedId>()
    /** Posts their author archived: gone from every list but the author's own archive. */
    private val archivedIds = LinkedHashSet<MsgId>()
    private val posts = ArrayList<PostRec>()
    private val postsById = HashMap<MsgId, PostRec>()
    private val reposts = ArrayList<RepostRec>()
    private val likes = ArrayList<LikeRec>()
    private val notifs = ArrayList<NotifRec>()
    private val chats = LinkedHashMap<FeedId, MutableList<ChatRec>>()
    private val unreadChats = HashMap<FeedId, Int>()
    private var me: FeedId? = null
    private var mnemonic: String? = null
    private var online = false
    private var counter = 0
    private var identities = 0
    private var invites = 0

    // 0.2 state
    private class GroupRec(val id: String, var name: String, var admin: FeedId, val members: MutableList<FeedId>) {
        val messages = ArrayList<GroupMsgRec>()
        var unread = 0
        var left = false
        // 0.6
        val admins = ArrayList<FeedId>()
        var description = ""
        var photo: social.hop.data.model.GroupPhoto? = null
        var settings = social.hop.data.model.GroupSettings()
        var uses06 = false
        var addedBy: FeedId? = null
        /** chat: the admin who removed me, if one did. */
        var removedBy: FeedId? = null
        // profile (#68, #97)
        var link: social.hop.data.GroupInviteLink? = null
        var public = false
        val joinRequests = ArrayList<Pair<FeedId, Long>>()

        fun isAdmin(f: FeedId) = f in members && (f == admin || f in admins)

        /** Drops [f]; the longest-serving admin (else the earliest member) takes over from an owner. */
        fun drop(f: FeedId) {
            members.remove(f)
            admins.remove(f)
            if (f == admin) admin = admins.removeFirstOrNull() ?: members.firstOrNull() ?: admin
        }
    }
    private class GroupMsgRec(val id: String, val author: FeedId, val text: String?, val event: String?, val ts: Long)
    private class CallRec(val id: String, val peer: FeedId, var video: Boolean, var state: CallState, val outgoing: Boolean) {
        /** calls: the group call this is a leg of (echoed in events, so demo group calls hold together). */
        var session: String? = null
        var muted = false
        var cameraOn = video
        var startedAt = 0L
    }

    private val imageOwner = HashMap<String, PostRec>()
    private val blobs = HashMap<String, ByteArray>()
    /** Images fetched on request (hop 2) or posted by me. */
    private val localImages = HashSet<String>()
    private val ownImages = HashSet<String>()
    private var imageCacheLimit = 200L * 1024 * 1024
    private var metered = false
    private var autoDownloadNetwork = false
    private val groupRecs = LinkedHashMap<String, GroupRec>()
    // calls: group calls running without me, by group id
    private val liveGroupCalls = HashMap<String, social.hop.data.model.LiveGroupCall>()
    private var call: CallRec? = null
    @Volatile private var mediaListener: CallMediaListener? = null
    private val loopback = ArrayDeque<ShortArray>()

    private val scope = CoroutineScope(SupervisorJob() + activityDispatcher)
    private val _events = MutableSharedFlow<HopEvent>(extraBufferCapacity = 64)
    override val events: Flow<HopEvent> = _events.asSharedFlow()

    init {
        fakeDevices.emit = { _events.tryEmit(it) }
    }

    private val baseTs: Long = clock()

    // feed: poll state, declared before init so seedPolls can use it
    private class PollRec(val question: String, val options: List<String>, val closesAt: Long)
    private val pollRecs = HashMap<MsgId, PollRec>()
    private val pollVotes = HashMap<MsgId, MutableList<social.hop.data.feed.PollVote>>()
    private var voteSeq = 0L

    init {
        seedNetwork()
        seedPolls() // feed
        if (startOnboarded) {
            synchronized(lock) { createIdentityLocked() }
        }
    }

    private fun seedNetwork() {
        for (u in DemoData.users) {
            val key = FakeIds.sha256("hop-demo-key:${u.slug}")
            val generated = FakeIds.generatedName(key)
            val feed = FakeIds.feedId(key)
            users[feed] = UserRec(feed, key, generated, FakeIds.handle(generated, key), u.displayName, u.bio)
            slugs[u.slug] = feed
            follows[feed] = linkedSetOf()
        }
        for ((from, tos) in DemoData.follows) {
            follows.getValue(feed(from)).addAll(tos.map(::feed))
        }
        for (p in DemoData.posts) {
            val imgs = DemoData.postImages[p.key].orEmpty().mapIndexed { i, (scene, w, h) ->
                val hash = FakeIds.base32(FakeIds.sha256("demo-image:${p.key}:$i"))
                // The preview is tiny: decoding the scene at 32 px is cheap, the full image is made on demand.
                val (pw, ph) = if (w >= h) 32 to (32 * h / w).coerceAtLeast(1) else (32 * w / h).coerceAtLeast(1) to 32
                ImgRec(hash, w, h, FakeImages.png(scene, pw, ph, i), "image/png", scene, i)
            }
            val rec = PostRec(
                id = FakeIds.msgId("seed:${p.key}"),
                author = feed(p.author),
                // links: "{@slug}" in seed text is that person's real handle.
                text = p.text.replace(Regex("""\{@(\w+)\}""")) { "@" + users.getValue(feed(it.groupValues[1])).handle },
                ts = baseTs - p.minutesAgo * MINUTE,
                replyTo = p.replyTo?.let { FakeIds.msgId("seed:$it") },
                quote = p.quote?.let { FakeIds.msgId("seed:$it") },
                images = imgs,
                // Demo: a short caption on a picture is a photo; a longer text with a picture attached is a post.
                photo = imgs.isNotEmpty() && p.text.length < 60,
            )
            // Demo: sort some photos into albums so profiles have tabs to try.
            if (rec.photo) rec.album = listOf("Travel", "Food", "")[(p.key.hashCode() and 0x7fffffff) % 3]
            addPost(rec)
            imgs.forEach { imageOwner[it.hash] = rec }
        }
        for (r in DemoData.reposts) {
            reposts += RepostRec(feed(r.by), FakeIds.msgId("seed:${r.post}"), baseTs - r.minutesAgo * MINUTE)
        }
        // Deterministic likes: each post is liked by a stable subset of the author's neighbourhood.
        val all = users.keys.toList()
        for ((i, p) in posts.withIndex()) {
            for ((j, u) in all.withIndex()) {
                if (u == p.author) continue
                if ((i * 7 + j * 13 + p.text!!.length) % 5 == 0) {
                    likes += LikeRec(u, p.id, p.ts + (j + 1) * MINUTE)
                }
            }
        }
    }

    private fun feed(slug: String): FeedId = slugs.getValue(slug)

    private fun addPost(p: PostRec) {
        posts += p
        postsById[p.id] = p
    }

    // ---- Identity -------------------------------------------------------------

    private fun createIdentityLocked(words: String? = null): Profile {
        val phrase = words ?: run {
            identities++
            val seed = FakeIds.sha256("hop-demo-identity:$identities")
            (0 until 24).joinToString(" ") { i ->
                FakeIds.mnemonicWords[(seed[i].toInt() and 0xFF) % FakeIds.mnemonicWords.size]
            }
        }
        val key = FakeIds.sha256("hop-demo-mnemonic:$phrase")
        val generated = FakeIds.generatedName(key)
        val myFeed = FakeIds.feedId(key)
        users[myFeed] = UserRec(myFeed, key, generated, FakeIds.handle(generated, key), null, null)
        follows[myFeed] = linkedSetOf()
        me = myFeed
        mnemonic = phrase
        joinDemoNetwork(myFeed)
        return profileLocked(myFeed)
    }

    /** The demo network adopts a new identity: follows both ways, a welcome, a few DMs. */
    private fun joinDemoNetwork(myFeed: FeedId) {
        follows.getValue(myFeed).addAll(DemoData.myFollows.map(::feed))
        for ((i, slug) in DemoData.followMe.withIndex()) {
            follows.getValue(feed(slug)).add(myFeed)
            notifs += NotifRec(nextId("n"), NotificationKind.Follow, feed(slug), null, baseTs - (40 + i * 25) * MINUTE)
        }
        for (slug in DemoData.wantMe) {
            follows.getValue(feed(slug)).add(myFeed)
            notifs += NotifRec(nextId("n"), NotificationKind.Follow, feed(slug), null, baseTs - 15 * MINUTE)
        }
        val myHandle = users.getValue(myFeed).handle
        val welcome = PostRec(
            nextId("p"), feed("theo"),
            "Say hello to @$myHandle, who just joined through Maya's invite. Their posts reach you the moment one of us syncs.",
            baseTs - 3 * MINUTE, null, null,
        )
        addPost(welcome)
        notifs += NotifRec(nextId("n"), NotificationKind.Mention, feed("theo"), welcome.id, welcome.ts)
        notifs += NotifRec(nextId("n"), NotificationKind.InviteAccepted, feed("maya"), null, baseTs - 120 * MINUTE, read = true)

        // A first post of mine, already travelling: likes, reposts, a reply and a quote.
        val mine = PostRec(nextId("p"), myFeed, "First post from Hop. If you can read this, it hopped from my phone to yours.", baseTs - 150 * MINUTE, null, null)
        addPost(mine)
        val likers = listOf("kenji", "ines", "priya", "theo", "maya", "jonas")
        for ((i, slug) in likers.withIndex()) {
            val ts = baseTs - (20 + i * 17) * MINUTE
            likes += LikeRec(feed(slug), mine.id, ts)
            notifs += NotifRec(nextId("n"), NotificationKind.Like, feed(slug), mine.id, ts, read = i >= 3)
        }
        for ((i, slug) in listOf("theo", "priya").withIndex()) {
            val ts = baseTs - (70 + i * 10) * MINUTE
            reposts += RepostRec(feed(slug), mine.id, ts)
            notifs += NotifRec(nextId("n"), NotificationKind.Repost, feed(slug), mine.id, ts, read = true)
        }
        val reply = PostRec(nextId("p"), feed("maya"), "It did! Two hops, about four seconds. Welcome.", baseTs - 9 * MINUTE, mine.id, null)
        addPost(reply)
        notifs += NotifRec(nextId("n"), NotificationKind.Reply, feed("maya"), reply.id, reply.ts)
        val quote = PostRec(nextId("p"), feed("priya"), "This is the whole pitch in one sentence.", baseTs - 100 * MINUTE, null, mine.id)
        addPost(quote)
        notifs += NotifRec(nextId("n"), NotificationKind.Quote, feed("priya"), quote.id, quote.ts, read = true)

        for (g in DemoData.groups) {
            val members = (g.members.map(::feed) + myFeed).toMutableList()
            val rec = GroupRec(FakeIds.base32(FakeIds.sha256("demo-group:${g.key}")).take(26), g.name, feed(g.admin), members)
            rec.addedBy = feed(g.admin)
            val first = g.lines.maxOf { it.third } + 30
            rec.messages += GroupMsgRec(nextId("g"), feed(g.admin), null, "${users.getValue(feed(g.admin)).displayName ?: users.getValue(feed(g.admin)).generatedName} created the group", baseTs - first * MINUTE)
            rec.messages += GroupMsgRec(nextId("g"), feed(g.admin), null, "${shortName(feed(g.admin))} added you", baseTs - (first - 1) * MINUTE)
            for ((author, text, ago) in g.lines) rec.messages += GroupMsgRec(nextId("g"), feed(author), text, null, baseTs - ago * MINUTE)
            rec.unread = if (g.key == "ride") 2 else 0
            groupRecs[rec.id] = rec
            // calls: a voice call already running in "Kiln Fridays", for the join banner.
            if (g.key == "kiln") liveGroupCalls[rec.id] = social.hop.data.model.LiveGroupCall(rec.id.take(16) + "c0ffee00", false, listOf(feed("ines"), feed("priya")))
        }
        for ((slug, lines) in DemoData.conversations) {
            val peer = feed(slug)
            val list = chats.getOrPut(peer) { mutableListOf() }
            for ((i, line) in lines.withIndex()) {
                val ts = baseTs - (lines.size - i) * 7 * MINUTE - DemoData.conversations.indexOfFirst { it.first == slug } * 50 * MINUTE
                list += ChatRec(nextId("dm"), line.first, line.second, ts)
            }
            if (!lines.last().first) unreadChats[peer] = 1
        }
    }

    private fun nextId(prefix: String): String = FakeIds.msgId("$prefix:${++counter}")

    private fun requireMe(): FeedId = me ?: throw HopException.Invalid("No identity yet")

    override suspend fun hasIdentity(): Boolean = io { me != null }

    override suspend fun createIdentity(config: NodeConfig): Profile = io {
        if (me != null) throw HopException.Invalid("An identity already exists on this device")
        createIdentityLocked()
    }

    override suspend fun open(config: NodeConfig): Profile = io { profileLocked(requireMe()) }

    override suspend fun restoreIdentity(mnemonic: String, config: NodeConfig): Profile = io {
        val words = mnemonic.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size != 24) throw HopException.Invalid("Backup phrases have 24 words. This one has ${words.size}.")
        if (words.any { w -> !w.all { it in 'a'..'z' } }) throw HopException.Invalid("Backup words contain only letters")
        if (me != null) throw HopException.Invalid("An identity already exists on this device")
        createIdentityLocked(words.joinToString(" "))
    }

    override suspend fun start() {
        io { online = true }
        emit(HopEvent.StatusChanged)
    }

    override suspend fun stop() {
        io { online = false }
        emit(HopEvent.StatusChanged)
    }

    override suspend fun me(): Profile = io { profileLocked(requireMe()) }

    override suspend fun exportMnemonic(): String = io { requireMe(); mnemonic!! }

    // account: delete account. Withdraws my posts, reposts, likes, profile and follows the way
    // the core does, then forgets the identity (the demo network keeps everyone else).
    override suspend fun deleteAccount(words: String, waitSecs: Int): social.hop.data.model.AccountDeletion {
        val done = io {
            val m = requireMe()
            if (social.hop.data.model.BackupWords.normalise(words) != mnemonic) {
                throw HopException.Invalid("Those aren't the backup words of this account.")
            }
            var deleted = 0
            for (p in posts) if (p.author == m && p.text != null) { p.text = null; deleted++ }
            deleted += reposts.count { it.by == m }
            reposts.removeAll { it.by == m }
            val liked = likes.count { it.by == m }
            likes.removeAll { it.by == m }
            val following = follows[m].orEmpty().filter { it != m }
            follows[m]?.clear()
            users[m]?.let { it.displayName = null; it.bio = null; it.avatar = null }
            me = null
            mnemonic = null
            online = false
            social.hop.data.model.AccountDeletion(deleted, liked, following.size, peersReached = following.size, wiped = true)
        }
        emit(HopEvent.TimelineChanged)
        emit(HopEvent.StatusChanged)
        return done
    }

    // ---- Writing ----------------------------------------------------------------

    override suspend fun post(text: String, replyTo: MsgId?, quote: MsgId?): Post {
        val trimmed = text.trim()
        val created = io {
            val author = requireMe()
            if (trimmed.isEmpty()) throw HopException.Invalid("Write something first")
            // karma: my tier decides how long my posts may be.
            val limit = karmaLocked(author).tier.postLimit
            if (trimmed.hopLength() > limit) {
                throw HopException.Invalid("Posts are limited to $limit characters")
            }
            replyTo?.let { if (it !in postsById) throw HopException.NotFound("The post you're replying to isn't here") }
            quote?.let { if (it !in postsById) throw HopException.NotFound("The quoted post isn't here") }
            val rec = PostRec(nextId("p"), author, trimmed, clock(), replyTo, quote)
            addPost(rec)
            postLocked(rec, null)
        }
        emit(HopEvent.TimelineChanged)
        if (simulateActivity) simulateReactions(created)
        return created
    }

    override suspend fun like(id: MsgId) {
        io {
            val m = requireMe()
            if (id !in postsById) throw HopException.NotFound()
            if (likes.none { it.by == m && it.target == id }) likes += LikeRec(m, id, clock())
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun unlike(id: MsgId) {
        io {
            val m = requireMe()
            likes.removeAll { it.by == m && it.target == id }
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun repost(id: MsgId) {
        io {
            val m = requireMe()
            if (id !in postsById) throw HopException.NotFound()
            // Toggle: reposting twice undoes it, as in the app's UI.
            if (!reposts.removeAll { it.by == m && it.target == id }) reposts += RepostRec(m, id, clock())
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun deletePost(id: MsgId) {
        io {
            val p = postsById[id] ?: throw HopException.NotFound()
            if (p.author != requireMe()) throw HopException.Invalid("You can only delete your own posts")
            p.text = null
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun follow(feed: FeedId) {
        io {
            val m = requireMe()
            if (feed == m) throw HopException.Invalid("You can't add yourself as a friend")
            if (feed !in users) throw HopException.NotFound()
            blocked.remove(feed)
            if (follows.getValue(m).add(feed)) followTs[m to feed] = clock()
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun unfollow(feed: FeedId) {
        io { follows.getValue(requireMe()).remove(feed) }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun block(feed: FeedId) {
        io {
            val m = requireMe()
            if (feed == m) throw HopException.Invalid("You can't block yourself")
            follows.getValue(m).remove(feed)
            blocked.add(feed)
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun unblock(feed: FeedId) {
        io { blocked.remove(feed) }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun setProfile(displayName: String?, bio: String?) {
        io {
            val u = users.getValue(requireMe())
            u.displayName = displayName?.trim()?.take(Limits.DISPLAY_NAME_MAX)?.ifEmpty { null }
            u.bio = bio?.trim()?.take(Limits.BIO_MAX)?.ifEmpty { null }
        }
        emit(HopEvent.ProfilesChanged(listOf(me!!)))
        emit(HopEvent.TimelineChanged)
    }

    // ---- Graph ---------------------------------------------------------------------

    private fun hopOf(feed: FeedId): Int? {
        val m = me ?: return null
        if (feed == m) return 0
        if (feed in blocked) return null
        val one = follows.getValue(m)
        if (feed in one) return 1
        if (one.any { f -> f !in blocked && feed in follows.getValue(f) }) return 2
        return null
    }

    private fun visible(feed: FeedId): Boolean = feed !in blocked && hopOf(feed) != null

    private fun profileLocked(feed: FeedId): Profile {
        val u = users[feed] ?: throw HopException.NotFound("Unknown feed")
        val m = me
        return Profile(
            feed = feed,
            handle = u.handle,
            generatedName = u.generatedName,
            displayName = u.displayName,
            bio = u.bio,
            avatarSeed = FakeIds.avatarSeed(u.key),
            hop = hopOf(feed),
            followingCount = follows.getValue(feed).size,
            followersCount = follows.count { (_, set) -> feed in set },
            postsCount = posts.count { it.author == feed && it.text != null && it.id !in archivedIds },
            photosCount = posts.count { it.author == feed && it.photo && it.text != null && it.id !in archivedIds },
            isMe = feed == m,
            iFollow = m != null && feed in follows.getValue(m),
            followsMe = m != null && m in follows.getValue(feed),
            blocked = feed in blocked,
            avatarImage = u.avatar,
        )
    }

    private fun postLocked(p: PostRec, repostedBy: FeedId?, repostTs: Long? = null): Post {
        val m = me
        val quoted = p.quote?.let { postsById[it] }?.let { q ->
            QuotedPost(q.id, profileLocked(q.author), q.text, q.ts, q.images.map { PostImage(it.hash, it.width, it.height, it.preview, imageAvailableLocked(it.hash)) })
        }
        return Post(
            id = p.id,
            author = profileLocked(p.author),
            text = p.text,
            ts = p.ts,
            replyTo = p.replyTo,
            replyToHandle = p.replyTo?.let { postsById[it] }?.let { users.getValue(it.author).handle },
            quote = quoted,
            replyCount = posts.count { it.replyTo == p.id && it.text != null && it.author !in blocked },
            likeCount = likes.count { it.target == p.id && it.by !in blocked },
            repostCount = reposts.count { it.target == p.id && it.by !in blocked },
            likedByMe = m != null && likes.any { it.by == m && it.target == p.id },
            repostedByMe = m != null && reposts.any { it.by == m && it.target == p.id },
            repostedBy = repostedBy?.let { profileLocked(it) },
            repostTs = repostTs,
            images = p.images.map { PostImage(it.hash, it.width, it.height, it.preview, imageAvailableLocked(it.hash)) },
            parent = p.replyTo?.let { postsById[it] }?.let { q -> QuotedPost(q.id, profileLocked(q.author), q.text, q.ts) },
            root = p.replyTo?.let { rootOf(p) },
            poll = pollLocked(p), // feed
            isPhoto = p.photo && p.text != null,
            isQuiet = p.photo && p.quiet && p.text != null,
            album = p.album.ifEmpty { null },
        )
    }

    private fun rootOf(p: PostRec): MsgId {
        var cur = p
        var guard = 0
        while (guard++ < 64) cur = cur.replyTo?.let { postsById[it] } ?: break
        return cur.id
    }

    private class Row(val post: PostRec, val by: FeedId?, val ts: Long)

    private fun timeline(limit: Int, beforeTs: Long?, include: (FeedId) -> Boolean): List<Post> {
        val rows = ArrayList<Row>()
        posts.filter { include(it.author) && it.text != null && it.id !in archivedIds && !sealedLocked(it) }.mapTo(rows) { Row(it, null, it.ts) }
        reposts.filter { include(it.by) }.forEach { r ->
            postsById[r.target]?.takeIf { it.text != null && it.author !in blocked && it.id !in archivedIds }?.let { rows += Row(it, r.by, r.ts) }
        }
        return rows.asSequence()
            .filter { beforeTs == null || it.ts < beforeTs }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { postLocked(it.post, it.by, if (it.by != null) it.ts else null) }
            .toList()
    }

    // ---- Reading -------------------------------------------------------------------

    override suspend fun homeTimeline(limit: Int, beforeTs: Long?): List<Post> = io {
        requireMe()
        timeline(limit, beforeTs) { hopOf(it).let { h -> h == 0 || h == 1 } }
    }

    override suspend fun networkTimeline(limit: Int, beforeTs: Long?): List<Post> = io {
        requireMe()
        timeline(limit, beforeTs) { hopOf(it) == 2 }
    }

    override suspend fun thread(id: MsgId): Thread = io {
        val p = postsById[id] ?: throw HopException.NotFound("This post hasn't reached ${DeviceWords.yourDevice}")
        val ancestors = ArrayList<Post>()
        var cursor = p.replyTo?.let { postsById[it] }
        var guard = 0
        while (cursor != null && guard++ < 64) {
            ancestors.add(0, postLocked(cursor, null))
            cursor = cursor.replyTo?.let { postsById[it] }
        }
        val replies = posts.filter { it.replyTo == id && it.author !in blocked }
            .sortedBy { it.ts }
            .map { postLocked(it, null) }
        Thread(ancestors, postLocked(p, null), replies)
    }

    override suspend fun profile(feed: FeedId): Profile = io { profileLocked(feed) }

    override suspend fun postsBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> = io {
        val rows = ArrayList<Row>()
        posts.filter { it.author == feed && it.replyTo == null && it.text != null && it.id !in archivedIds && !sealedLocked(it) }.mapTo(rows) { Row(it, null, it.ts) }
        reposts.filter { it.by == feed }.forEach { r -> postsById[r.target]?.takeIf { it.id !in archivedIds }?.let { rows += Row(it, feed, r.ts) } }
        rows.asSequence()
            .filter { beforeTs == null || it.ts < beforeTs }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { postLocked(it.post, it.by, if (it.by != null) it.ts else null) }
            .toList()
    }

    override suspend fun repliesBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> = io {
        posts.asSequence()
            .filter { it.author == feed && it.replyTo != null && it.text != null && it.id !in archivedIds }
            .filter { beforeTs == null || it.ts < beforeTs }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { postLocked(it, null) }
            .toList()
    }

    override suspend fun likesBy(feed: FeedId, limit: Int, beforeTs: Long?): List<Post> = io {
        likes.asSequence()
            .filter { it.by == feed }
            .filter { beforeTs == null || it.ts < beforeTs }
            .sortedByDescending { it.ts }
            .mapNotNull { l -> postsById[l.target]?.takeIf { it.text != null && it.author !in blocked && it.id !in archivedIds } }
            .take(limit)
            .map { postLocked(it, null) }
            .toList()
    }

    override suspend fun following(feed: FeedId): List<Profile> = io {
        follows.getValue(feed).filter { it !in blocked }.map(::profileLocked)
    }

    override suspend fun followers(feed: FeedId): List<Profile> = io {
        follows.filter { (f, set) -> feed in set && f !in blocked }.keys.map(::profileLocked)
    }

    override suspend fun suggestions(limit: Int): List<Profile> = io {
        val m = requireMe()
        val mine = follows.getValue(m)
        users.keys
            .filter { hopOf(it) == 2 }
            .map { f -> f to mine.count { mf -> f in follows.getValue(mf) } }
            .sortedWith(compareByDescending<Pair<FeedId, Int>> { it.second }.thenBy { users.getValue(it.first).handle })
            .take(limit)
            .map { profileLocked(it.first) }
    }

    // ---- 0.6: friends and nudges ----------------------------------------------------

    private fun isFriendLocked(a: FeedId, b: FeedId) = b in follows.getValue(a) && a in follows.getValue(b)

    /** When each follow started, for "newest first" and "accepted your request" (demo: follow order). */
    private val followTs = HashMap<Pair<FeedId, FeedId>, Long>()
    private val nudgesSent = HashMap<FeedId, Long>()
    private val nudgesFrom = HashMap<FeedId, Long>()

    override suspend fun friends(feed: FeedId): List<Profile> = io {
        val m = requireMe()
        if (feed != m && hopOf(feed) != 1) return@io emptyList()
        follows.getValue(feed).filter { it !in blocked && it != feed && isFriendLocked(feed, it) }.reversed().map(::profileLocked)
    }

    override suspend fun friendsCount(feed: FeedId): Int? = io {
        val m = requireMe()
        if (feed != m && hopOf(feed) != 1) null else follows.getValue(feed).count { it !in blocked && it != feed && isFriendLocked(feed, it) }
    }

    override suspend fun friendRequests(): List<Profile> = io {
        val m = requireMe()
        val mine = follows.getValue(m)
        follows.filter { (f, set) -> m in set && f != m && f !in mine && f !in blocked }.keys
            .sortedByDescending { followTs[it to m] ?: 0L }
            .map(::profileLocked)
    }

    override suspend fun friendRequestsSent(): List<Profile> = io {
        val m = requireMe()
        follows.getValue(m).filter { m !in follows.getValue(it) }.reversed().map(::profileLocked)
    }

    override suspend fun friendsTimeline(limit: Int, beforeTs: Long?): List<Post> = io {
        val m = requireMe()
        // Friends and the people I asked: a request I sent shows their posts while it waits.
        timeline(limit, beforeTs) { it == m || (it !in blocked && it in follows.getValue(m)) }
    }

    override suspend fun nudge(feed: FeedId): Long = nudgeWith(feed, 0, "")

    override suspend fun nudgeWith(feed: FeedId, kind: Int, data: String): Long {
        val ts = io {
            val m = requireMe()
            if (feed == m) throw HopException.Invalid("You can't nudge yourself")
            if (!isFriendLocked(m, feed) || feed in blocked) throw HopException.Invalid("You can only nudge friends")
            if (kind != 0 && (kind <= social.hop.data.model.ChatAppKind.CARD_MAX || kind > 49)) throw HopException.Invalid("Not a nudge kind")
            val now = clock()
            val rules = social.hop.data.NudgeRules
            val wait = rules.waitMs(now, nudgesSent[feed], nudgesFrom[feed])
            if (wait > 0) {
                if (rules.isReply(now, nudgesSent[feed], nudgesFrom[feed])) throw HopException.Invalid("Easy, wait a few seconds")
                throw HopException.Invalid("You can nudge them again in ${rules.waitMinutes(wait)} min")
            }
            nudgesSent[feed] = now
            val id = addChatEntryLocked(feed, m, social.hop.data.ChatResolver.Body.Nudge)
            if (kind != 0) addChatEntryLocked(feed, m, social.hop.data.ChatResolver.Body.App(id, kind, data))
            now
        }
        emitChat(feed)
        if (simulateActivity) {
            scope.launch {
                delay(2_000)
                simulateNudgeFrom(feed)
            }
        }
        return ts
    }

    override suspend fun lastNudgeSent(feed: FeedId): Long? = io { nudgesSent[feed] }

    override suspend fun nudgesWith(feed: FeedId, limit: Int): List<social.hop.data.NudgeMark> = io {
        social.hop.data.nudgeMarks(chatItemsLocked(feed)).takeLast(limit.coerceAtLeast(0))
    }

    /** Test and demo hook: a friend nudges me, with a kind record ([kind] 0: none). */
    fun simulateNudgeFrom(feed: FeedId, kind: Int = 0, data: String = "") {
        val (ts, id) = synchronized(lock) {
            val m = me ?: return
            if (!isFriendLocked(m, feed)) return
            val id = addChatEntryLocked(feed, feed, social.hop.data.ChatResolver.Body.Nudge)
            if (kind != 0) addChatEntryLocked(feed, feed, social.hop.data.ChatResolver.Body.App(id, kind, data))
            nudgesFrom[feed] = clock()
            clock() to id
        }
        emitChat(feed)
        // The core's order: the nudge, then the kind record that follows it in the feed.
        emit(HopEvent.Nudged(feed, ts))
        if (kind != 0) emit(HopEvent.ChatApp(feed, feed, kind, id, data))
    }

    override suspend fun chatCardSend(chat: String, kind: Int, text: String, data: String): social.hop.data.model.ChatItem {
        if (!social.hop.data.model.ChatAppKind.isCard(kind)) throw HopException.Invalid("Not a card kind")
        if (data.toByteArray().size > social.hop.data.model.ChatAppKind.MAX_DATA) throw HopException.Invalid("That's too large to send in a chat")
        if (text.isBlank()) throw HopException.Invalid("A card needs a line of text")
        val id = if (social.hop.data.model.ChatIds.isGroup(chat)) sendGroupMessage(chat, text.trim()).id else sendMessage(chat, text.trim()).id
        val item = io {
            addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.App(id, kind, data))
            chatItemsLocked(chat).first { it.id == id }
        }
        emitChat(chat)
        return item
    }

    override suspend fun chatAppSend(chat: String, target: String, kind: Int, data: String) {
        chatAppGate?.await()
        chatAppFailure?.let { throw it }
        if (!social.hop.data.model.ChatAppKind.isApp(kind)) throw HopException.Invalid("Unknown app record kind")
        if (data.toByteArray().size > social.hop.data.model.ChatAppKind.MAX_DATA) throw HopException.Invalid("That's too large to send in a chat")
        io {
            requireChatMemberLocked(chat)
            if (chatItemsLocked(chat).none { it.id == target }) throw HopException.NotFound("That message isn't in this chat")
            addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.App(target, kind, data))
        }
        emitChat(chat)
    }

    /**
     * fix091: test hooks for game moves. [appDelivery] pins a record's tick and who holds it (by
     * its seq); [chatAppGate], when set, holds every [chatAppSend] until it completes (a slow
     * network); [chatAppFailure], when set, makes it throw.
     */
    val appDelivery = java.util.concurrent.ConcurrentHashMap<Long, Pair<social.hop.data.model.ChatTick, List<FeedId>>>()
    @Volatile var chatAppGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    @Volatile var chatAppFailure: HopException? = null

    /** The seq of my newest app record in [chat] (tests pin its delivery with [appDelivery]). */
    fun lastAppSeq(chat: String): Long? = synchronized(lock) { chatEntriesLocked(chat).filter { it.author == me && it.body is social.hop.data.ChatResolver.Body.App }.maxOfOrNull { it.seq } }

    /** Demo: like a message's tick, by age; everyone has it once delivered. */
    private fun fakeAppDelivery(ts: Long, others: List<FeedId>): Pair<social.hop.data.model.ChatTick, List<FeedId>> {
        val age = clock() - ts
        return when {
            age < 800 -> social.hop.data.model.ChatTick.Pending to emptyList()
            age < 2_500 -> social.hop.data.model.ChatTick.Sent to emptyList()
            else -> social.hop.data.model.ChatTick.Delivered to others
        }
    }

    /** Test and demo hook: someone in [chat] sends an app record about [target]. */
    fun simulateChatApp(chat: String, from: FeedId, target: String, kind: Int, data: String) {
        synchronized(lock) { addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.App(target, kind, data)) }
        emitChat(chat)
        emit(HopEvent.ChatApp(chat, from, kind, target, data))
    }

    /** Test and demo hook: someone in [chat] starts a card. Returns its id. */
    fun simulateChatCard(chat: String, from: FeedId, kind: Int, text: String, data: String): String {
        val id = synchronized(lock) {
            val id = addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.Text(text))
            addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.App(id, kind, data))
            id
        }
        emitChat(chat)
        emit(HopEvent.ChatApp(chat, from, kind, id, data))
        return id
    }

    /** How many of the people I follow also follow [feed]. */
    suspend fun mutuals(feed: FeedId): Int = io {
        val m = requireMe()
        follows.getValue(m).count { feed in follows.getValue(it) }
    }

    // links: an exact handle lookup over everyone this phone can see.
    override suspend fun profilesByHandle(handles: Collection<String>): Map<String, Profile> = io {
        val want = handles.toSet()
        users.values.filter { it.handle in want && (visible(it.feed) || it.feed == me) }
            .associate { it.handle to profileLocked(it.feed) }
    }

    override suspend fun search(query: String): SearchResults = io {
        val q = query.trim().removePrefix("@").lowercase()
        if (q.isEmpty()) return@io SearchResults(emptyList(), emptyList())
        val people = users.values
            .filter { visible(it.feed) }
            .filter { u ->
                u.handle.contains(q) || u.generatedName.lowercase().contains(q) ||
                    (u.displayName?.lowercase()?.contains(q) == true) || (u.bio?.lowercase()?.contains(q) == true)
            }
            .sortedBy { hopOf(it.feed) ?: 9 }
            .map { profileLocked(it.feed) }
        val found = posts.asSequence()
            .filter { it.text?.lowercase()?.contains(q) == true && visible(it.author) && it.id !in archivedIds }
            .sortedByDescending { it.ts }
            .take(40)
            .map { postLocked(it, null) }
            .toList()
        SearchResults(people, found)
    }

    override suspend fun notifications(limit: Int): List<Notification> = io {
        requireMe()
        notifs.asSequence()
            .filter { it.actor !in blocked }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { n ->
                Notification(n.id, n.kind, profileLocked(n.actor), n.post?.let { postsById[it] }?.let { postLocked(it, null) }, n.ts, n.read)
            }
            .toList()
    }

    override suspend fun markNotificationsRead() {
        io { notifs.forEach { it.read = true } }
        emit(HopEvent.NotificationsChanged)
    }

    // ---- Messages --------------------------------------------------------------------

    override suspend fun conversations(): List<Conversation> = io {
        requireMe()
        chats.filter { (peer, list) -> list.isNotEmpty() && peer !in blocked }
            .map { (peer, list) ->
                val last = list.maxBy { it.ts }
                Conversation(profileLocked(peer), last.text, last.ts, unreadChats[peer] ?: 0)
            }
            .sortedByDescending { it.lastTs }
    }

    override suspend fun messages(withFeed: FeedId, limit: Int): List<ChatMessage> {
        val result = io {
            requireMe()
            unreadChats.remove(withFeed)
            (chats[withFeed] ?: emptyList<ChatRec>())
                .sortedBy { it.ts }
                .takeLast(limit)
                .map { ChatMessage(it.id, it.fromMe, it.text, it.ts) }
        }
        return result
    }

    override suspend fun sendMessage(toFeed: FeedId, text: String): ChatMessage {
        val msg = io {
            requireMe()
            val trimmed = text.trim()
            if (trimmed.isEmpty()) throw HopException.Invalid("Write something first")
            if (trimmed.hopLength() > Limits.DM_MAX_CHARS) throw HopException.Invalid("Messages are limited to ${Limits.DM_MAX_CHARS} characters")
            val hop = hopOf(toFeed)
            if (hop == null || hop == 0) throw HopException.Invalid("You can message people up to two hops away")
            val rec = ChatRec(nextId("dm"), true, trimmed, clock())
            chats.getOrPut(toFeed) { mutableListOf() } += rec
            ChatMessage(rec.id, true, rec.text, rec.ts)
        }
        emit(HopEvent.MessagesChanged(toFeed))
        if (simulateActivity) simulateDmReply(toFeed)
        return msg
    }

    // ---- Invites & status ------------------------------------------------------------

    override suspend fun createInvite(): String = io {
        val m = requireMe()
        invites++
        "hop1." + FakeIds.base32(FakeIds.sha256("invite:$m:$invites")).take(48)
    }

    override suspend fun acceptInvite(code: String): Profile {
        val inviter = io {
            val m = requireMe()
            val c = code.trim().removePrefix("https://hop.invalid/i#")
            if (!c.startsWith("hop1.") || c.length < 20) {
                throw HopException.Invalid("That doesn't look like a Hop invite. Codes start with hop1.")
            }
            val payload = c.removePrefix("hop1.")
            if (payload.any { it !in "abcdefghijklmnopqrstuvwxyz234567" }) {
                throw HopException.Invalid("This invite code is damaged. Try copying it again.")
            }
            for (i in 1..invites) {
                if (c == "hop1." + FakeIds.base32(FakeIds.sha256("invite:$m:$i")).take(48)) {
                    throw HopException.Invalid("That's your own invite. Send it to a friend.")
                }
            }
            val candidates = DemoData.outsiders.map(::feed)
            val pick = candidates.firstOrNull { it !in follows.getValue(m) } ?: candidates.first()
            follows.getValue(m).add(pick)
            follows.getValue(pick).add(m)
            joinedVia.putIfAbsent(m, pick to clock())
            blocked.remove(pick)
            notifs += NotifRec(nextId("n"), NotificationKind.InviteAccepted, pick, null, clock())
            profileLocked(pick)
        }
        emit(HopEvent.TimelineChanged)
        emit(HopEvent.NotificationsChanged)
        return inviter
    }

    override suspend fun status(): NodeStatus = io {
        val m = requireMe()
        val set = users.keys.filter { hopOf(it) != null }
        NodeStatus(
            online = online,
            peers = if (online) follows.getValue(m).count { it !in blocked }.coerceAtMost(8) else 0,
            feeds = set.size,
            messages = (posts.count { it.author in set } + likes.size + reposts.size).toLong(),
            nodeId = m.removePrefix("@"),
            relayUrl = if (online) "https://relay.demo.hop.invalid" else null,
        )
    }


    // ---- 0.2: profile photo ---------------------------------------------------------

    override suspend fun setAvatar(image: ByteArray?) {
        io {
            val u = users.getValue(requireMe())
            if (image != null) {
                if (image.size > Limits.AVATAR_MAX_BYTES) throw HopException.Invalid("Profile photos are limited to 4 KB")
                if (!looksLikeImage(image)) throw HopException.Invalid("That isn't a WebP, JPEG or PNG image")
            }
            u.avatar = image
        }
        emit(HopEvent.ProfilesChanged(listOf(me!!)))
        emit(HopEvent.TimelineChanged)
    }

    private fun looksLikeImage(b: ByteArray): Boolean {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        val webp = b.size > 12 && at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
            at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code
        val jpeg = at(0) == 0xFF && at(1) == 0xD8
        val png = at(0) == 0x89 && at(1) == 'P'.code && at(2) == 'N'.code && at(3) == 'G'.code
        return webp || jpeg || png
    }

    /** Test hook: a post by someone else arrives (live, as a peer's feed syncs). */
    fun simulateIncomingPost(slug: String, text: String): MsgId {
        val id = synchronized(lock) {
            val rec = PostRec(nextId("p"), feed(slug), text, clock(), null, null)
            addPost(rec)
            rec.id
        }
        _events.tryEmit(HopEvent.TimelineChanged)
        return id
    }

    /** Test hook: someone else changes their profile (name and/or photo). */
    fun simulateProfileChange(slug: String, displayName: String? = null, avatar: ByteArray? = null) {
        val f = feed(slug)
        synchronized(lock) {
            val u = users.getValue(f)
            if (displayName != null) u.displayName = displayName
            if (avatar != null) u.avatar = avatar
        }
        _events.tryEmit(HopEvent.ProfilesChanged(listOf(f)))
    }

    // ---- 0.2: images ------------------------------------------------------------------

    override suspend fun postWithImages(text: String, replyTo: MsgId?, quote: MsgId?, images: List<ImageInput>): Post {
        if (images.isEmpty()) return post(text, replyTo, quote)
        val trimmed = text.trim()
        val created = io {
            val author = requireMe()
            val limit = karmaLocked(author).tier.postLimit // karma: my tier decides the length
            if (trimmed.hopLength() > limit) throw HopException.Invalid("Posts are limited to $limit characters")
            if (images.size > Limits.IMAGES_PER_POST) throw HopException.Invalid("Up to ${Limits.IMAGES_PER_POST} images per post")
            for (img in images) {
                if (img.data.size > Limits.IMAGE_MAX_BYTES) throw HopException.Invalid("Each image must be under 200 KB")
                if (img.preview.size > Limits.PREVIEW_MAX_BYTES) throw HopException.Invalid("Image previews must be under 1200 bytes")
            }
            val recs = images.map { img ->
                val hash = FakeIds.base32(FakeIds.sha256(img.data.joinToString(",", limit = 4096) + ":" + img.data.size))
                blobs[hash] = img.data
                localImages += hash
                ownImages += hash
                ImgRec(hash, img.width, img.height, img.preview, img.mime)
            }
            val rec = PostRec(nextId("p"), author, trimmed, clock(), replyTo, quote, recs)
            addPost(rec)
            recs.forEach { imageOwner[it.hash] = rec }
            postLocked(rec, null)
        }
        emit(HopEvent.TimelineChanged)
        if (simulateActivity) simulateReactions(created)
        return created
    }

    private fun imageAvailableLocked(hash: String): Boolean {
        if (hash in localImages) return true
        val owner = imageOwner[hash] ?: return false
        val hop = hopOf(owner.author)
        return hop == 0 || hop == 1 || (hop == 2 && autoDownloadNetwork && !metered)
    }

    override suspend fun image(hash: String): ByteArray? = io {
        if (!imageAvailableLocked(hash)) return@io null
        blobs[hash] ?: run {
            val owner = imageOwner[hash] ?: return@io null
            val rec = owner.images.firstOrNull { it.hash == hash } ?: return@io null
            val scene = rec.scene ?: return@io null
            FakeImages.png(scene, rec.width, rec.height, rec.variant).also { blobs[hash] = it }
        }
    }

    override suspend fun fetchImage(hash: String) {
        io { if (hash !in imageOwner) throw HopException.NotFound("No friend has this image") }
        scope.launch {
            delay(FETCH_MS)
            synchronized(lock) { localImages += hash }
            _events.tryEmit(HopEvent.ImageReady(hash))
        }
    }

    override suspend fun setImageCacheLimit(bytes: Long) = io { imageCacheLimit = bytes }
    override suspend fun setNetworkMetered(metered: Boolean) = io { this.metered = metered }
    override suspend fun setAutoDownloadNetwork(on: Boolean) = io { autoDownloadNetwork = on }

    override suspend fun storageUsage(): StorageUsage = io {
        val own = ownImages.sumOf { (blobs[it]?.size ?: 0).toLong() }
        // Demo images are generated, so estimate them at a typical compressed size.
        val cached = localImages.filter { it !in ownImages }.size * 140_000L +
            imageOwner.keys.count { it !in localImages && imageAvailableLocked(it) } * 140_000L
        StorageUsage(
            feedsBytes = posts.sumOf { (it.text?.length ?: 0) + 220L } + likes.size * 140L + reposts.size * 140L,
            imagesBytes = cached + own,
            ownImagesBytes = own,
            limitBytes = imageCacheLimit,
        )
    }

    // ---- 0.2: reply summary and grouped notifications ----------------------------------

    override suspend fun replySummary(id: MsgId): ReplySummary = io {
        val replies = posts.filter { it.replyTo == id && it.text != null && it.author !in blocked }.sortedByDescending { it.ts }
        ReplySummary(
            count = replies.size,
            recentAuthors = replies.map { it.author }.distinct().take(3).map(::profileLocked),
            lastTs = replies.firstOrNull()?.ts ?: 0L,
        )
    }

    override suspend fun notificationsGrouped(limit: Int): List<NotificationGroup> = io {
        requireMe()
        val list = notifs.filter { it.actor !in blocked }.sortedByDescending { it.ts }
        val out = ArrayList<NotificationGroup>()
        // Open groups by (kind, target); a group stays open for 24 h from its newest item.
        val open = HashMap<Pair<NotificationKind, MsgId?>, Int>()
        val members = HashMap<Int, MutableList<NotifRec>>()
        for (n in list) {
            val priority = n.kind.priority
            val groupable = priority != NotificationPriority.High &&
                (n.kind == NotificationKind.Like || n.kind == NotificationKind.Repost || n.kind == NotificationKind.Follow)
            val key = n.kind to n.post
            val idx = if (groupable) open[key] else null
            if (idx != null && members.getValue(idx).first().ts - n.ts <= DAY) {
                members.getValue(idx) += n
            } else {
                out += NotificationGroup(n.id, n.kind, priority, emptyList(), 0, null, n.ts, n.read)
                members[out.lastIndex] = mutableListOf(n)
                if (groupable) open[key] = out.lastIndex
            }
        }
        out.mapIndexed { i, g ->
            val items = members.getValue(i)
            val actors = items.map { it.actor }.distinct()
            g.copy(
                actors = actors.take(5).map(::profileLocked),
                actorCount = actors.size,
                post = items.first().post?.let { postsById[it] }?.let { postLocked(it, null) },
                read = items.all { it.read },
            )
        }.take(limit)
    }

    // ---- 0.2: groups -------------------------------------------------------------------

    private fun shortName(f: FeedId): String {
        if (f == me) return "You"
        val u = users.getValue(f)
        return (u.displayName ?: u.generatedName).substringBefore(' ')
    }

    private fun groupLocked(g: GroupRec): Group {
        val m = requireMe()
        val last = g.messages.lastOrNull()
        val member = m in g.members && !g.left
        val role = when {
            !member -> social.hop.data.model.GroupRole.None
            g.admin == m -> social.hop.data.model.GroupRole.Owner
            m in g.admins -> social.hop.data.model.GroupRole.Admin
            else -> social.hop.data.model.GroupRole.Member
        }
        val admin = member && g.isAdmin(m)
        return Group(
            id = g.id,
            name = g.name,
            members = g.members.filter { it !in blocked }.map(::profileLocked),
            admin = g.admin,
            lastText = last?.let { msg ->
                msg.text?.let { if (msg.author == m) "You: $it" else "${shortName(msg.author)}: $it" } ?: msg.event
            },
            lastTs = last?.ts,
            unread = g.unread,
            iAmMember = member,
            admins = g.admins.toList(),
            myRole = role,
            description = g.description,
            photo = g.photo,
            settings = g.settings,
            canSend = member && (!g.settings.adminsOnlySend || admin),
            canAdd = member && (admin || g.settings.membersCanAdd),
            canEdit = member && (admin || g.settings.membersCanEdit),
            uses06 = g.uses06,
            addedBy = g.addedBy?.takeIf { it != m }?.let(::profileLocked),
            exit = when {
                member -> null
                g.removedBy != null -> social.hop.data.model.GroupExit.Removed
                else -> social.hop.data.model.GroupExit.Left
            },
            removedBy = g.removedBy?.takeIf { !member }?.let(::profileLocked),
        )
    }

    private fun groupMsgLocked(msg: GroupMsgRec) = GroupMessage(
        id = msg.id,
        author = profileLocked(msg.author),
        fromMe = msg.author == me,
        text = msg.text,
        event = msg.event,
        ts = msg.ts,
    )

    private fun requireGroup(id: String): GroupRec = groupRecs[id] ?: throw HopException.NotFound("This group isn't on ${DeviceWords.thisDevice}")

    private fun requireAdmin(g: GroupRec) {
        if (!g.isAdmin(requireMe())) throw HopException.Invalid("Only admins can do that")
    }

    private fun requireEditor(g: GroupRec) {
        val m = requireMe()
        if (!g.isAdmin(m) && !(m in g.members && g.settings.membersCanEdit)) throw HopException.Invalid("Only admins can edit this group")
    }

    private fun requireOwner(g: GroupRec) {
        if (g.admin != requireMe() || requireMe() !in g.members) throw HopException.Invalid("Only the owner can do that")
    }

    private fun note(g: GroupRec, text: String) {
        g.messages += GroupMsgRec(nextId("g"), requireMe(), null, text, clock())
    }

    override suspend fun createGroup(name: String, members: List<FeedId>): Group {
        val group = io {
            val m = requireMe()
            val n = name.trim()
            if (n.isEmpty()) throw HopException.Invalid("Give the group a name")
            val chosen = members.distinct().filter { it != m }
            if (chosen.isEmpty()) throw HopException.Invalid("Add at least one person")
            if (chosen.size + 1 > Limits.GROUP_MAX_MEMBERS) throw HopException.Invalid("Groups have up to ${Limits.GROUP_MAX_MEMBERS} people")
            chosen.forEach { f ->
                val hop = hopOf(f)
                if (hop == null || hop == 0) throw HopException.Invalid("You can add people up to two hops away")
            }
            val g = GroupRec(nextId("grp").removePrefix("%").take(26), n.take(Limits.GROUP_NAME_MAX), m, (listOf(m) + chosen).toMutableList())
            g.messages += GroupMsgRec(nextId("g"), m, null, "You created the group", clock())
            g.messages += GroupMsgRec(nextId("g"), m, null, "You added ${chosen.joinToString(", ") { shortName(it) }}", clock())
            groupRecs[g.id] = g
            groupLocked(g)
        }
        emit(HopEvent.GroupsChanged(group.id))
        return group
    }

    override suspend fun groupAdd(groupId: String, members: List<FeedId>) {
        io {
            val g = requireGroup(groupId)
            if (!g.isAdmin(requireMe()) && !(requireMe() in g.members && g.settings.membersCanAdd)) throw HopException.Invalid("Only admins can add people to this group")
            val add = members.distinct().filter { it !in g.members }
            if (g.members.size + add.size > Limits.GROUP_MAX_MEMBERS) throw HopException.Invalid("Groups have up to ${Limits.GROUP_MAX_MEMBERS} people")
            if (add.isEmpty()) return@io
            g.members += add
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You added ${add.joinToString(", ") { shortName(it) }}", clock())
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupRemove(groupId: String, members: List<FeedId>) {
        io {
            val g = requireGroup(groupId)
            requireAdmin(g)
            val gone = members.filter { it in g.members && it != g.admin && it != requireMe() }
            if (gone.any { it in g.admins } && g.admin != requireMe()) throw HopException.Invalid("Only the owner can remove admins")
            if (gone.isEmpty()) return@io
            gone.forEach(g::drop)
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You removed ${gone.joinToString(", ") { shortName(it) }}", clock())
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupRename(groupId: String, name: String) {
        io {
            val g = requireGroup(groupId)
            requireEditor(g)
            val n = name.trim().take(Limits.GROUP_NAME_MAX)
            if (n.isEmpty()) throw HopException.Invalid("Give the group a name")
            g.name = n
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You renamed the group to \"$n\"", clock())
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun leaveGroup(groupId: String) {
        io {
            val g = requireGroup(groupId)
            val m = requireMe()
            g.messages += GroupMsgRec(nextId("g"), m, null, "You left", clock())
            g.drop(m)
            g.left = true
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun deleteGroupChat(groupId: String) {
        io {
            val g = requireGroup(groupId)
            if (requireMe() in g.members && !g.left) throw HopException.Invalid("Leave the group before deleting it")
            groupRecs.remove(groupId)
            chatExtras.remove(groupId)
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    /** Test hook: an admin removes me from a group. */
    fun simulateRemovedFrom(groupId: String, bySlug: String) {
        synchronized(lock) {
            val g = requireGroup(groupId)
            val by = feed(bySlug)
            g.messages += GroupMsgRec(nextId("g"), by, null, "${shortName(by)} removed you", clock())
            g.drop(requireMe())
            g.removedBy = by
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groups(): List<Group> = io {
        requireMe()
        groupRecs.values.map(::groupLocked).sortedByDescending { it.lastTs ?: 0 }
    }

    override suspend fun groupMessages(groupId: String, limit: Int): List<GroupMessage> = io {
        val g = requireGroup(groupId)
        g.unread = 0
        g.messages.sortedBy { it.ts }.takeLast(limit).map(::groupMsgLocked)
    }

    override suspend fun sendGroupMessage(groupId: String, text: String): GroupMessage {
        val msg = io {
            val m = requireMe()
            val g = requireGroup(groupId)
            if (m !in g.members) throw HopException.Invalid("You're no longer in this group")
            if (g.settings.adminsOnlySend && !g.isAdmin(m)) throw HopException.Invalid("Only admins can send messages")
            val t = text.trim()
            if (t.isEmpty()) throw HopException.Invalid("Write something first")
            if (t.hopLength() > Limits.DM_MAX_CHARS) throw HopException.Invalid("Messages are limited to ${Limits.DM_MAX_CHARS} characters")
            val rec = GroupMsgRec(nextId("g"), m, t, null, clock())
            g.messages += rec
            groupMsgLocked(rec)
        }
        emit(HopEvent.GroupsChanged(groupId))
        if (simulateActivity) {
            scope.launch {
                delay(2_200)
                synchronized(lock) {
                    val g = groupRecs[groupId] ?: return@launch
                    val other = g.members.firstOrNull { it != me } ?: return@launch
                    g.messages += GroupMsgRec(nextId("g"), other, "Count me in.", null, clock())
                    g.unread++
                }
                _events.tryEmit(HopEvent.GroupsChanged(groupId))
            }
        }
        return msg
    }

    // ---- 0.6: group roles, info and settings ------------------------------------------

    override suspend fun groupPromote(groupId: String, members: List<FeedId>) {
        io {
            val g = requireGroup(groupId)
            requireOwner(g)
            val add = members.filter { it in g.members && it != g.admin && it !in g.admins }.distinct()
            if (add.isEmpty()) return@io
            g.admins += add
            g.uses06 = true
            note(g, "You made ${add.joinToString(", ") { shortName(it) }} " + if (add.size == 1) "an admin" else "admins")
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupDemote(groupId: String, members: List<FeedId>) {
        io {
            val g = requireGroup(groupId)
            requireAdmin(g)
            val m = requireMe()
            val gone = members.filter { it in g.admins }.distinct()
            if (g.admin != m && gone.any { it != m }) throw HopException.Invalid("Only the owner can remove other admins")
            if (gone.isEmpty()) return@io
            g.admins.removeAll(gone.toSet())
            g.uses06 = true
            note(g, if (gone == listOf(m)) "You are no longer an admin" else "You removed ${gone.joinToString(", ") { shortName(it) }} as admin")
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupTransferOwnership(groupId: String, to: FeedId) {
        io {
            val g = requireGroup(groupId)
            requireOwner(g)
            if (to == g.admin || to !in g.members) throw HopException.Invalid("The new owner must be another member")
            g.admins.remove(to)
            g.admins.add(0, g.admin)
            g.admin = to
            g.uses06 = true
            note(g, "You made ${shortName(to)} the owner")
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupSetDescription(groupId: String, description: String) {
        io {
            val g = requireGroup(groupId)
            requireEditor(g)
            val d = description.trim()
            if (d.hopLength() > Limits.GROUP_DESCRIPTION_MAX) throw HopException.Invalid("Descriptions are limited to ${Limits.GROUP_DESCRIPTION_MAX} characters")
            if (d == g.description) return@io
            g.description = d
            g.uses06 = true
            note(g, if (d.isEmpty()) "You removed the description" else "You changed the description")
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupSetPhoto(groupId: String, photo: social.hop.data.model.ChatMediaInput?) {
        io {
            val g = requireGroup(groupId)
            requireEditor(g)
            if (photo == null) {
                if (g.photo == null) return@io
                g.photo = null
                note(g, "You removed the group photo")
            } else {
                if (photo.data.isEmpty() || photo.data.size > social.hop.data.model.ChatLimits.MEDIA_MAX_BYTES) throw HopException.Invalid("Photos must be at most 200 KB")
                val hash = FakeIds.base32(FakeIds.sha256("group-photo:${++chatSeq}:${photo.data.size}"))
                chatMediaBytes[hash] = photo.data
                g.photo = social.hop.data.model.GroupPhoto(hash, photo.preview, photo.width, photo.height)
                note(g, "You changed the group photo")
            }
            g.uses06 = true
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupSetSettings(groupId: String, settings: social.hop.data.model.GroupSettings) {
        io {
            val g = requireGroup(groupId)
            requireAdmin(g)
            if (settings == g.settings) return@io
            g.settings = settings
            g.uses06 = true
            note(g, if (settings.adminsOnlySend) "You changed the settings: only admins can send messages" else "You changed the group settings")
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    /** Test hook: a member writes to a group. */
    fun simulateGroupMessage(groupId: String, slug: String, text: String) {
        synchronized(lock) {
            val g = groupRecs.getValue(groupId)
            g.messages += GroupMsgRec(nextId("g"), feed(slug), text, null, clock())
            g.unread++
        }
        _events.tryEmit(HopEvent.GroupsChanged(groupId))
    }

    // ---- 0.2: calls -----------------------------------------------------------------------

    private fun emitCall(c: CallRec) {
        _events.tryEmit(
            HopEvent.CallChanged(
                CallUpdate(c.id, c.peer, c.state, c.video, remoteMuted = false, remoteCameraOn = c.video && c.state !is CallState.Ended, session = c.session),
            ),
        )
    }

    private fun setCallState(c: CallRec, state: CallState) {
        synchronized(lock) {
            if (call !== c) return
            c.state = state
            if (state == CallState.Active) c.startedAt = clock()
            if (state is CallState.Ended) {
                call = null
                synchronized(loopback) { loopback.clear() }
            }
        }
        if (state == CallState.Active) peerMedia?.start(c.id, c.video, mediaSink)
        if (state is CallState.Ended) peerMedia?.stop()
        emitCall(c)
    }

    /** Peer media goes to whichever listener the app has installed. */
    private val mediaSink = object : CallMediaListener {
        override fun onAudio(callId: String, pcm: ShortArray) { mediaListener?.onAudio(callId, pcm) }
        override fun onVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) { mediaListener?.onVideo(callId, frame, keyframe, tsUs) }
        override fun onBitrateHint(callId: String, kbps: Int) { mediaListener?.onBitrateHint(callId, kbps) }
    }

    override suspend fun callStart(feed: FeedId, video: Boolean, session: String?): String {
        val c = io {
            requireMe()
            val hop = hopOf(feed)
            if (hop == null || hop == 0) throw HopException.Invalid("You can call people up to two hops away")
            if (call != null) throw HopException.Invalid("You're already in a call")
            CallRec(nextId("call").removePrefix("%").take(20), feed, video, CallState.Outgoing, outgoing = true).also { it.session = session; call = it }
        }
        // Like the core's callee: a 1:1 call between people who don't follow each other never
        // rings (group-call legs are exempt).
        val mutual = synchronized(lock) { me?.let { m -> feed in follows.getValue(m) && m in follows.getValue(feed) } == true }
        emitCall(c)
        scope.launch {
            delay(CALL_RING_MS)
            if (call !== c) return@launch
            if (session == null && !mutual) return@launch setCallState(c, CallState.Ended(social.hop.call.CallGate.NOT_FOLLOWING))
            setCallState(c, CallState.Ringing)
            delay(CALL_ANSWER_MS)
            if (call !== c) return@launch
            setCallState(c, CallState.Connecting)
            delay(CALL_CONNECT_MS)
            if (call !== c) return@launch
            setCallState(c, CallState.Active)
        }
        return c.id
    }

    /**
     * Test hook and demo: [slug] calls me. Returns the call id. [skipFollowCheck] rings even when
     * we don't follow each other (an older core, or one whose view of follows differs from the
     * app's), so the app's own check can be tested.
     */
    fun simulateIncomingCall(slug: String, video: Boolean = false, skipFollowCheck: Boolean = false): String {
        val mutual = synchronized(lock) { me?.let { m -> feed(slug) in follows.getValue(m) && m in follows.getValue(feed(slug)) } == true }
        if (!mutual && !skipFollowCheck) {
            // Like the core: someone who isn't a mutual follow never rings; the app only hears
            // that the call was turned away.
            val id = synchronized(lock) { nextId("call").removePrefix("%").take(20) }
            _events.tryEmit(HopEvent.CallChanged(CallUpdate(id, feed(slug), CallState.Ended(social.hop.call.CallGate.NOT_FOLLOWING), video, remoteMuted = false, remoteCameraOn = false)))
            return id
        }
        val c = synchronized(lock) {
            call?.let { return it.id }
            CallRec(nextId("call").removePrefix("%").take(20), feed(slug), video, CallState.Incoming, outgoing = false).also { call = it }
        }
        emitCall(c)
        scope.launch {
            delay(CALL_RING_TIMEOUT_MS)
            if (call === c && c.state == CallState.Incoming) setCallState(c, CallState.Ended("missed"))
        }
        return c.id
    }

    /** Test hook: the other side hangs up. */
    fun simulateRemoteHangup() {
        val c = synchronized(lock) { call } ?: return
        setCallState(c, CallState.Ended("remote"))
    }

    private fun requireCall(id: String): CallRec = synchronized(lock) { call?.takeIf { it.id == id } } ?: throw HopException.NotFound("That call has ended")

    override suspend fun callAccept(callId: String, video: Boolean) {
        val c = requireCall(callId)
        if (video) c.video = true
        c.cameraOn = video
        setCallState(c, CallState.Connecting)
        scope.launch {
            delay(CALL_CONNECT_MS)
            if (call === c) setCallState(c, CallState.Active)
        }
    }

    override suspend fun callDecline(callId: String) {
        val c = runCatching { requireCall(callId) }.getOrNull() ?: return
        setCallState(c, CallState.Ended("declined"))
    }

    override suspend fun callEnd(callId: String) {
        val c = runCatching { requireCall(callId) }.getOrNull() ?: return
        setCallState(c, CallState.Ended("hangup"))
    }

    override suspend fun callSetMuted(callId: String, muted: Boolean) {
        requireCall(callId).muted = muted
    }

    override suspend fun callSetCamera(callId: String, on: Boolean) {
        val c = requireCall(callId)
        c.cameraOn = on
        peerMedia?.localCamera(on)
        if (on && !c.video) {
            c.video = true
            emitCall(c)
        }
    }

    override suspend fun callStats(callId: String): CallStats {
        val c = requireCall(callId)
        val t = ((clock() - c.startedAt) / 1000).toInt()
        return CallStats(
            rttMs = 38 + (t * 7) % 23,
            lossPct = ((t * 13) % 10) / 10f,
            jitterMs = 4 + t % 5,
            audioKbps = 32,
            videoKbps = if (c.video && c.cameraOn) 640 else 0,
            direct = true,
        )
    }

    /** Loops our audio back ~200 ms later at half volume: you hear yourself, as from a far phone. */
    override fun callSendAudio(callId: String, pcm: ShortArray) {
        val c = call ?: return
        if (c.id != callId || c.state != CallState.Active || peerMedia?.providesAudio == true) return
        val out = synchronized(loopback) {
            loopback.addLast(ShortArray(pcm.size) { (pcm[it] / 2).toShort() })
            if (loopback.size > LOOPBACK_FRAMES) loopback.removeFirst() else null
        }
        out?.let { mediaListener?.onAudio(callId, it) }
    }

    override fun callSendVideo(callId: String, frame: ByteArray, keyframe: Boolean, tsUs: Long) {
        val c = call ?: return
        if (c.id != callId || c.state != CallState.Active || peerMedia?.providesVideo == true) return
        mediaListener?.onVideo(callId, frame, keyframe, tsUs)
    }

    override fun callRequestKeyframe(callId: String) {
        peerMedia?.requestKeyframe()
    }

    override fun setCallMediaListener(listener: CallMediaListener?) {
        mediaListener = listener
    }

    /** Test hook: the current call, if any. */
    fun currentCallId(): String? = synchronized(lock) { call?.id }
    fun currentCallMuted(): Boolean = synchronized(lock) { call?.muted == true }

    // ---- 0.4: polls (feed) -------------------------------------------------------------

    // Poll state lives above init (declared before seedPolls runs).

    private fun seedPolls() {
        val p = PostRec(FakeIds.msgId("seed:poll"), feed("maya"), "Next meetup?\n\n1. Saturday picnic\n2. Sunday hike\n3. Board games\n\nPoll: vote in Hop 0.4 or later", baseTs - 95 * MINUTE, null, null)
        addPost(p)
        pollRecs[p.id] = PollRec("Next meetup?", listOf("Saturday picnic", "Sunday hike", "Board games"), baseTs + DAY)
        val votes = pollVotes.getOrPut(p.id) { mutableListOf() }
        for ((i, slug) in listOf("kenji", "ines", "priya", "theo", "jonas").withIndex()) {
            votes += social.hop.data.feed.PollVote(feed(slug), ++voteSeq, p.ts + (i + 1) * MINUTE, if (i % 3 == 2) 2 else i % 2)
        }
    }

    private fun pollLocked(p: PostRec): Poll? {
        if (p.text == null) return null
        val rec = pollRecs[p.id] ?: return null
        val votes = pollVotes[p.id].orEmpty().filter { it.voter !in blocked }
        val counts = social.hop.data.feed.PollTally.counts(rec.options.size, rec.closesAt, votes)
        return Poll(
            question = rec.question,
            options = rec.options,
            counts = counts,
            totalVotes = counts.sum(),
            closesAt = rec.closesAt,
            ended = clock() > rec.closesAt,
            myVote = me?.let { social.hop.data.feed.PollTally.current(rec.options.size, rec.closesAt, votes)[it] },
        )
    }

    override suspend fun postPoll(question: String, options: List<String>, durationSecs: Int): Post {
        val q = question.trim()
        val opts = options.map { it.trim() }
        val created = io {
            val author = requireMe()
            if (q.isEmpty() || q.hopLength() > PollLimits.QUESTION_MAX) throw HopException.Invalid("Ask a question of up to ${PollLimits.QUESTION_MAX} characters")
            if (opts.size !in PollLimits.MIN_OPTIONS..PollLimits.MAX_OPTIONS) throw HopException.Invalid("A poll has 2 to 4 options")
            if (opts.any { it.isEmpty() || it.hopLength() > PollLimits.OPTION_MAX }) throw HopException.Invalid("Each option needs 1 to ${PollLimits.OPTION_MAX} characters")
            if (durationSecs !in 300..7 * 24 * 3600) throw HopException.Invalid("A poll stays open from 5 minutes to 7 days")
            val text = q + "\n\n" + opts.withIndex().joinToString("") { (i, o) -> "${i + 1}. $o\n" } + "\nPoll: vote in Hop 0.4 or later"
            val rec = PostRec(nextId("p"), author, text, clock(), null, null)
            addPost(rec)
            pollRecs[rec.id] = PollRec(q, opts, clock() + durationSecs * 1000L)
            postLocked(rec, null)
        }
        emit(HopEvent.TimelineChanged)
        return created
    }

    // ---- photo archive (feed) ----

    override suspend fun postPhoto(text: String, images: List<ImageInput>, quiet: Boolean): Post {
        if (images.isEmpty()) throw HopException.Invalid("A media post needs at least one photo")
        val created = postWithImages(text, null, null, images)
        io { postsById[created.id]?.let { it.photo = true; it.quiet = quiet } }
        return created.copy(isPhoto = true, isQuiet = quiet)
    }

    override suspend fun setPhotoAlbum(id: MsgId, album: String?) {
        io {
            val name = album.orEmpty().trim()
            if (name.length > Limits.ALBUM_NAME_MAX || name.contains('\n')) throw HopException.Invalid("Album names are up to ${Limits.ALBUM_NAME_MAX} characters")
            val p = postsById[id] ?: throw HopException.NotFound()
            if (p.author != requireMe() || p.text == null || p.images.isEmpty()) throw HopException.Invalid("You can only put your own photos in albums")
            if (name.isNotEmpty() && albumNamesLocked(p.author).let { name !in it && it.size >= Limits.ALBUMS_MAX }) {
                throw HopException.Invalid("At most ${Limits.ALBUMS_MAX} albums")
            }
            p.album = name
        }
        emit(HopEvent.TimelineChanged)
    }

    private val defaultAlbums = HashMap<FeedId, String>()

    override suspend fun setDefaultAlbum(album: String?) {
        val name = album.orEmpty().trim()
        io {
            if (name.isNotEmpty() && name !in albumNamesLocked(requireMe())) throw HopException.Invalid("No album by that name")
            defaultAlbums[requireMe()] = name
        }
    }

    override suspend fun defaultAlbum(feed: FeedId): String? = io {
        defaultAlbums[feed]?.takeIf { it.isNotEmpty() && it in albumNamesLocked(feed) }
    }

    private val profileGrids = HashMap<FeedId, Int>()

    override suspend fun setProfileGrid(style: Int) {
        io { profileGrids[requireMe()] = style }
        emit(HopEvent.ProfilesChanged(listOf(requireMe())))
    }

    override suspend fun profileGrid(feed: FeedId): Int? = io { profileGrids[feed] }

    // profile: links (#106). A few demo people have some, so profiles show real ones.
    private val profileLinks = HashMap<FeedId, List<social.hop.data.ProfileLink>>()

    override suspend fun setProfileLinks(links: List<social.hop.data.ProfileLink>) {
        val clean = links.map { social.hop.data.ProfileLink(it.url.trim(), it.title.trim()) }
        social.hop.data.ProfileLinks.problem(clean)?.let { throw HopException.Invalid(it) }
        io { profileLinks[requireMe()] = clean }
        emit(HopEvent.ProfilesChanged(listOf(requireMe())))
    }

    // profile: birthdays (#101). Demo friends' birthdays sit around today, so the banner and reminders show.
    private val birthdays = HashMap<FeedId, social.hop.data.Birthday>()
    private var demoBirthdaysSeeded = false

    private fun seedBirthdaysLocked() {
        if (demoBirthdaysSeeded) return
        demoBirthdaysSeeded = true
        val today = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        for ((slug, days) in DemoData.birthdayOffsets) {
            val d = today.plusDays(days.toLong())
            slugs[slug]?.let { birthdays[it] = social.hop.data.Birthday(d.dayOfMonth, d.monthValue) }
        }
    }

    override suspend fun setBirthday(date: social.hop.data.Birthday?) {
        io {
            val me = requireMe()
            if (date == null) birthdays.remove(me) else birthdays[me] = date
        }
        emit(HopEvent.ProfilesChanged(listOf(requireMe())))
    }

    override suspend fun birthday(feed: FeedId): social.hop.data.Birthday? = io {
        seedBirthdaysLocked()
        val me = me
        if (feed != me && (me == null || !isFriendLocked(me, feed))) null else birthdays[feed]
    }

    override suspend fun friendBirthdays(): List<Pair<FeedId, social.hop.data.Birthday>> = io {
        seedBirthdaysLocked()
        val me = me ?: return@io emptyList()
        birthdays.filterKeys { it != me && isFriendLocked(me, it) }.map { it.key to it.value }
    }

    // profile: private profiles (#76). A demo person I follow who isn't my friend keeps theirs private, so their
    // Media tab shows the locked state; their photos are sealed to me until we're friends.
    private val privateProfiles = HashSet<FeedId>()
    private var demoPrivateSeeded = false

    private fun seedPrivateLocked() {
        if (demoPrivateSeeded) return
        demoPrivateSeeded = true
        DemoData.privateProfiles.forEach { slug -> slugs[slug]?.let { privateProfiles += it } }
    }

    private fun sealedLocked(p: PostRec): Boolean {
        if (!p.photo) return false
        seedPrivateLocked()
        val m = me ?: return true
        return p.author != m && p.author in privateProfiles && !isFriendLocked(m, p.author)
    }

    override suspend fun setProfilePrivate(private: Boolean) {
        io { val m = requireMe(); if (private) privateProfiles += m else privateProfiles -= m }
        emit(HopEvent.ProfilesChanged(listOf(requireMe())))
    }

    override suspend fun profilePrivate(feed: FeedId): Boolean = io { seedPrivateLocked(); feed in privateProfiles }

    override suspend fun sealedPhotoCount(feed: FeedId): Int = io {
        posts.count { it.author == feed && it.text != null && sealedLocked(it) }
    }

    // ---- profile (#68, #97): group invite links and public groups ------------------------------

    /** A public group listed by someone around me that I'm not in (yet): only its link is on this phone. */
    private class ListedGroup(
        val id: String,
        val name: String,
        val members: List<FeedId>,
        val approval: Boolean,
        val listedBy: FeedId,
        val ts: Long,
        val code: String,
    )
    private val listedGroups = ArrayList<ListedGroup>()
    private val pendingJoins = LinkedHashMap<String, Long>()
    private var demoGroupsSeeded = false

    private fun demoCode(seed: String) = "hopg1." + FakeIds.base32(FakeIds.sha256("demo-link:$seed")) + FakeIds.base32(FakeIds.sha256("demo-link2:$seed"))

    /** Demo: groups listed around me, once there's a network. */
    private fun seedListedGroupsLocked() {
        if (demoGroupsSeeded || !slugs.containsKey("ama")) return
        demoGroupsSeeded = true
        val now = clock()
        fun listed(key: String, name: String, by: String, members: List<String>, approval: Boolean, minutesAgo: Long) {
            listedGroups += ListedGroup(
                FakeIds.base32(FakeIds.sha256("demo-group:$key")).take(26), name, members.map(::feed), approval,
                feed(by), now - minutesAgo * MINUTE, demoCode(key),
            )
        }
        listed("zines", "Zine swap", "ama", listOf("ama", "ines", "sofia", "kenji"), approval = true, minutesAgo = 40)
        listed("allotment", "Allotment neighbours", "maya", listOf("maya", "theo", "ama"), approval = false, minutesAgo = 300)
        groupRecs.values.firstOrNull { it.name == "Sunday ride" }?.let { ride ->
            ride.public = true
            ride.link = social.hop.data.GroupInviteLink(demoCode("ride"), true, 0, 0, 0, true, profileLocked(ride.admin), now - DAY)
        }
    }

    private fun linkCodesLocked(): Map<String, Any> {
        seedListedGroupsLocked()
        val out = HashMap<String, Any>()
        listedGroups.forEach { out[it.code] = it }
        groupRecs.values.forEach { g -> g.link?.let { out[it.code] = g } }
        return out
    }

    private fun adminGroupLocked(groupId: String): GroupRec {
        val g = requireGroup(groupId)
        if (!g.isAdmin(requireMe()) || g.left) throw HopException.Invalid("Only admins can manage the invite link")
        return g
    }

    override suspend fun groupInviteLink(groupId: String): social.hop.data.GroupInviteLink? = io {
        seedListedGroupsLocked()
        val g = requireGroup(groupId)
        if (!g.isAdmin(requireMe())) null else g.link
    }

    override suspend fun createGroupInviteLink(groupId: String, approval: Boolean, expiresAt: Long, maxUses: Int): social.hop.data.GroupInviteLink {
        val link = io {
            val g = adminGroupLocked(groupId)
            if (expiresAt != 0L && expiresAt <= clock()) throw HopException.Invalid("Pick an expiry in the future")
            val made = social.hop.data.GroupInviteLink(demoCode("${g.id}:${nextId("l")}"), approval, expiresAt, maxUses, 0, true, profileLocked(requireMe()), clock())
            g.link = made
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You made a new invite link", clock())
            made
        }
        emit(HopEvent.GroupsChanged(groupId))
        if (simulateActivity) simulateJoinRequest(groupId)
        return link
    }

    override suspend fun revokeGroupInviteLink(groupId: String) {
        io {
            val g = adminGroupLocked(groupId)
            if (g.link == null) return@io
            g.link = null
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You turned off the invite link", clock())
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupLinkPreview(code: String): social.hop.data.GroupLinkPreview = io {
        val m = requireMe()
        when (val target = linkCodesLocked()[code.trim().lowercase()]) {
            is ListedGroup -> social.hop.data.GroupLinkPreview(
                target.id, target.name, target.members.size, target.approval, profileLocked(target.listedBy), 0, false,
                when {
                    groupRecs[target.id]?.let { m in it.members && !it.left } == true -> social.hop.data.GroupJoinState.Member
                    target.id in pendingJoins -> social.hop.data.GroupJoinState.Requested
                    else -> social.hop.data.GroupJoinState.None
                },
            )
            is GroupRec -> {
                val l = target.link!!
                social.hop.data.GroupLinkPreview(
                    target.id, target.name, target.members.size, l.approval, l.createdBy, l.expiresAt, false,
                    if (m in target.members && !target.left) social.hop.data.GroupJoinState.Member else social.hop.data.GroupJoinState.None,
                )
            }
            else -> throw HopException.Invalid("This group link is incomplete or damaged. Copy the whole link and try again.")
        }
    }

    override suspend fun joinGroupByLink(code: String): social.hop.data.GroupJoinState {
        val (state, groupId, wait) = io {
            val m = requireMe()
            when (val target = linkCodesLocked()[code.trim().lowercase()]) {
                is GroupRec -> if (m in target.members && !target.left) {
                    Triple(social.hop.data.GroupJoinState.Member, target.id, false)
                } else {
                    throw HopException.Invalid("This is your own group's link")
                }
                is ListedGroup -> {
                    if (groupRecs[target.id]?.let { m in it.members && !it.left } == true) {
                        Triple(social.hop.data.GroupJoinState.Member, target.id, false)
                    } else if (target.approval) {
                        pendingJoins[target.id] = clock()
                        Triple(social.hop.data.GroupJoinState.Requested, target.id, true)
                    } else {
                        letInLocked(target)
                        Triple(social.hop.data.GroupJoinState.Member, target.id, false)
                    }
                }
                else -> throw HopException.Invalid("This group link is incomplete or damaged. Copy the whole link and try again.")
            }
        }
        emit(HopEvent.GroupsChanged(groupId))
        if (wait && simulateActivity) {
            // Demo: the admin approves a little later.
            scope.launch {
                delay(4_000)
                val let = io {
                    val t = listedGroups.firstOrNull { it.id == groupId } ?: return@io false
                    if (pendingJoins.remove(groupId) == null) return@io false
                    letInLocked(t)
                    true
                }
                if (let) emit(HopEvent.GroupsChanged(groupId))
            }
        }
        return state
    }

    /** Adds me to a listed group, the way an admin's Welcome would. */
    private fun letInLocked(t: ListedGroup) {
        val m = requireMe()
        val g = groupRecs.getOrPut(t.id) { GroupRec(t.id, t.name, t.listedBy, (t.members + m).distinct().toMutableList()) }
        g.left = false
        if (m !in g.members) g.members += m
        g.public = true
        g.addedBy = t.listedBy
        g.messages += GroupMsgRec(nextId("g"), t.listedBy, null, "${shortName(t.listedBy)} added you", clock())
        pendingJoins.remove(t.id)
    }

    override suspend fun cancelGroupJoin(groupId: String) {
        io { pendingJoins.remove(groupId) }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupJoinRequests(groupId: String): List<social.hop.data.GroupJoinRequest> = io {
        val g = requireGroup(groupId)
        if (!g.isAdmin(requireMe())) emptyList() else g.joinRequests.map { (f, ts) -> social.hop.data.GroupJoinRequest(groupId, profileLocked(f), ts) }
    }

    override suspend fun approveGroupJoin(groupId: String, feed: FeedId) {
        io {
            val g = adminGroupLocked(groupId)
            if (g.joinRequests.none { it.first == feed }) throw HopException.Invalid("They're not waiting to join")
            if (g.members.size >= Limits.GROUP_MAX_MEMBERS) throw HopException.Invalid("Groups have up to ${Limits.GROUP_MAX_MEMBERS} people")
            g.joinRequests.removeAll { it.first == feed }
            g.members += feed
            g.link = g.link?.let { it.copy(uses = it.uses + 1) }
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, "You added ${shortName(feed)}", clock())
        }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun declineGroupJoin(groupId: String, feed: FeedId) {
        io { requireGroup(groupId).joinRequests.removeAll { it.first == feed } }
        emit(HopEvent.GroupsChanged(groupId))
    }

    override suspend fun groupPublic(groupId: String): Boolean = io {
        seedListedGroupsLocked()
        requireGroup(groupId).public
    }

    override suspend fun setGroupPublic(groupId: String, public: Boolean) {
        val made = io {
            val g = adminGroupLocked(groupId)
            if (g.public == public) return@io false
            g.public = public
            g.messages += GroupMsgRec(nextId("g"), requireMe(), null, if (public) "You made the group public" else "You made the group private", clock())
            if (public && g.link?.open != true) {
                g.link = social.hop.data.GroupInviteLink(demoCode("${g.id}:${nextId("l")}"), true, 0, 0, 0, true, profileLocked(requireMe()), clock())
                true
            } else {
                false
            }
        }
        emit(HopEvent.GroupsChanged(groupId))
        if (made && simulateActivity) simulateJoinRequest(groupId)
    }

    override suspend fun publicGroups(limit: Int): List<social.hop.data.PublicGroup> = io {
        seedListedGroupsLocked()
        val m = requireMe()
        val mine = groupRecs.values.filter { it.public && it.link?.open == true && it.id !in listedGroups.map { l -> l.id } }.map { g ->
            social.hop.data.PublicGroup(
                g.id, g.name, g.members.size, g.link!!.approval, g.link!!.createdBy, g.link!!.createdAt,
                if (m in g.members && !g.left) social.hop.data.GroupJoinState.Member else social.hop.data.GroupJoinState.None, g.link!!.code,
            )
        }
        val listed = listedGroups.filter { it.listedBy !in blocked }.map { t ->
            val g = groupRecs[t.id]
            val member = g != null && m in g.members && !g.left
            social.hop.data.PublicGroup(
                t.id, t.name, g?.takeIf { member }?.members?.size ?: t.members.size, t.approval, profileLocked(t.listedBy), t.ts,
                when {
                    member -> social.hop.data.GroupJoinState.Member
                    t.id in pendingJoins -> social.hop.data.GroupJoinState.Requested
                    else -> social.hop.data.GroupJoinState.None
                },
                t.code,
            )
        }
        (listed + mine).sortedByDescending { it.listedAt }.take(limit)
    }

    /** profile (#97): posts this demo network has already put in front of me, and when. */
    private val popularSeen = mutableMapOf<MsgId, Pair<Long, Long>>()

    override suspend fun popularWithFriends(limit: Int, refresh: Boolean): List<social.hop.ui.discover.PopularPost> = io {
        val m = requireMe()
        val now = clock()
        val since = now - social.hop.ui.discover.AroundYou.WEEK_MS
        val friends = follows.getValue(m).filter { isFriendLocked(m, it) && it !in blocked }.toSet()
        // Who is two hops out, for when friends have been quiet.
        val wider = friends.flatMap { follows[it].orEmpty() }.filter { it != m && it !in friends && it !in blocked }.toSet()
        val mine = (likes.filter { it.by == m }.map { it.target } + reposts.filter { it.by == m }.map { it.target }).toSet()

        fun gather(people: Set<FeedId>, weight: Double): Map<MsgId, Popularity> {
            val out = mutableMapOf<MsgId, Popularity>()
            for (e in likes.filter { it.by in people && it.ts >= since }) out.getOrPut(e.target) { Popularity() }.add(e.by, e.ts, weight, repost = false)
            for (e in reposts.filter { it.by in people && it.ts >= since }) out.getOrPut(e.target) { Popularity() }.add(e.by, e.ts, weight, repost = true)
            return out
        }

        fun showable(by: Map<MsgId, Popularity>) = by.entries.mapNotNull { (id, e) ->
            if (id in mine) return@mapNotNull null
            val p = postsById[id]?.takeIf { it.text != null && it.author != m && it.replyTo == null && it.author !in blocked && it.id !in archivedIds }
                ?: return@mapNotNull null
            p to e
        }

        val by = gather(friends, 1.0).toMutableMap()
        var rows = showable(by)
        if (rows.size < limit && wider.isNotEmpty()) {
            for ((id, e) in gather(wider, WIDER_WEIGHT)) by.getOrPut(id) { Popularity() }.merge(e)
            rows = showable(by)
        }

        val bucket = Math.floorDiv(now, ROTATE_MS)
        val (held, fresh) = rows.partition { (p, _) ->
            val seen = popularSeen[p.id] ?: return@partition false
            now - seen.second <= FORGET_MS && if (refresh) seen.first <= bucket else seen.first < bucket
        }
        val order = fresh.sortedWith(
            compareByDescending<Pair<PostRec, Popularity>> { tier(it.second.score(now)) }.thenBy { rotationKey(it.first.id, bucket) }.thenBy { it.first.id },
        ) + held.sortedWith(compareBy({ popularSeen[it.first.id]?.second ?: 0L }, { it.first.id }))

        order.take(limit).also { shown -> shown.forEach { popularSeen[it.first.id] = bucket to now } }
            .map { (p, e) -> social.hop.ui.discover.PopularPost(postLocked(p, null), e.who(false).map(::profileLocked), e.who(true).map(::profileLocked)) }
    }

    override suspend fun friendsOnline(): List<Profile> = io {
        val m = requireMe()
        // Demo: a few friends are always around.
        follows.getValue(m).filter { isFriendLocked(m, it) && it !in blocked }.take(5).map(::profileLocked)
    }

    /** Demo: someone a couple of hops away asks to join a group of mine through its link. */
    private fun simulateJoinRequest(groupId: String) {
        scope.launch {
            delay(3_000)
            val asked = io {
                val g = groupRecs[groupId] ?: return@io null
                if (g.link?.approval != true) return@io null
                val who = listOf("ama", "kenji", "sofia", "priya").mapNotNull { slugs[it] }.firstOrNull { it !in g.members && g.joinRequests.none { r -> r.first == it } }
                    ?: return@io null
                g.joinRequests += who to clock()
                HopEvent.GroupJoinRequested(groupId, g.name, profileLocked(who))
            }
            if (asked != null) {
                emit(asked)
                emit(HopEvent.GroupsChanged(groupId))
            }
        }
    }

    override suspend fun profileLinks(feed: FeedId): List<social.hop.data.ProfileLink> = io {
        profileLinks[feed] ?: DemoData.links[slugs.entries.firstOrNull { it.value == feed }?.key].orEmpty()
            .map { (url, title) -> social.hop.data.ProfileLink(url, title) }
    }

    override suspend fun renamePhotoAlbum(from: String, to: String) {
        val target = to.trim()
        if (target.isEmpty()) throw HopException.Invalid("An album needs a name")
        io {
            posts.filter { it.author == requireMe() && it.images.isNotEmpty() && it.album == from.trim() }.forEach { it.album = target }
            if (defaultAlbums[requireMe()] == from.trim()) defaultAlbums[requireMe()] = target
        }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun deletePhotoAlbum(name: String) {
        io { posts.filter { it.author == requireMe() && it.images.isNotEmpty() && it.album == name.trim() }.forEach { it.album = "" } }
        emit(HopEvent.TimelineChanged)
    }

    private fun albumPostsLocked(feed: FeedId) =
        posts.filter { it.author == feed && it.images.isNotEmpty() && it.text != null && it.id !in archivedIds && it.album.isNotEmpty() }

    private fun albumNamesLocked(feed: FeedId): Set<String> = albumPostsLocked(feed).mapTo(HashSet()) { it.album }

    override suspend fun photoAlbums(feed: FeedId): List<social.hop.data.model.PhotoAlbum> = io {
        albumPostsLocked(feed).groupBy { it.album }
            .map { (name, ps) -> Triple(name, ps.size, ps.maxOf { it.ts }) }
            .sortedWith(compareByDescending<Triple<String, Int, Long>> { it.third }.thenBy { it.first })
            .take(Limits.ALBUMS_MAX)
            .map { social.hop.data.model.PhotoAlbum(it.first, it.second) }
    }

    override suspend fun albumPhotos(feed: FeedId, album: String, limit: Int, beforeTs: Long?): List<Post> = io {
        albumPostsLocked(feed).asSequence()
            .filter { it.album == album.trim() && (beforeTs == null || it.ts < beforeTs) }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { postLocked(it, null) }
            .toList()
    }

    override suspend fun archivePost(id: MsgId) {
        io { setArchived(id, true) }
        emit(HopEvent.TimelineChanged)
    }

    override suspend fun unarchivePost(id: MsgId) {
        io { setArchived(id, false) }
        emit(HopEvent.TimelineChanged)
    }

    private fun setArchived(id: MsgId, archived: Boolean) {
        val p = postsById[id] ?: throw HopException.NotFound()
        if (p.author != requireMe() || p.text == null) throw HopException.Invalid("You can only archive your own posts")
        if (archived) archivedIds += id else archivedIds -= id
    }

    override suspend fun archivedPosts(limit: Int, beforeTs: Long?): List<Post> = io {
        val m = requireMe()
        posts.asSequence()
            .filter { it.author == m && it.replyTo == null && it.text != null && it.id in archivedIds }
            .filter { beforeTs == null || it.ts < beforeTs }
            .sortedByDescending { it.ts }
            .take(limit)
            .map { postLocked(it, null) }
            .toList()
    }

    override suspend fun votePoll(postId: MsgId, choice: Int): Post {
        val updated = io {
            val m = requireMe()
            val p = postsById[postId] ?: throw HopException.NotFound()
            val rec = pollRecs[postId] ?: throw HopException.NotFound("That post isn't a poll")
            if (clock() > rec.closesAt) throw HopException.Invalid("This poll has ended")
            if (choice !in rec.options.indices) throw HopException.Invalid("No such option")
            pollVotes.getOrPut(postId) { mutableListOf() } += social.hop.data.feed.PollVote(m, ++voteSeq, clock(), choice)
            postLocked(p, null)
        }
        emit(HopEvent.TimelineChanged)
        return updated
    }

    /** Test hook: someone else votes. */
    fun simulateVote(slug: String, postId: MsgId, choice: Int, at: Long = clock()) {
        synchronized(lock) { pollVotes.getOrPut(postId) { mutableListOf() } += social.hop.data.feed.PollVote(feed(slug), ++voteSeq, at, choice) }
        emit(HopEvent.TimelineChanged)
    }

    // ---- Simulation -------------------------------------------------------------------

    private fun simulateReactions(post: Post) {
        scope.launch {
            delay(2_500)
            val m = me ?: return@launch
            val friend = synchronized(lock) {
                follows.getValue(m).firstOrNull { it !in blocked && m in follows.getValue(it) }
            } ?: return@launch
            synchronized(lock) {
                likes += LikeRec(friend, post.id, clock())
                notifs += NotifRec(nextId("n"), NotificationKind.Like, friend, post.id, clock())
            }
            _events.tryEmit(HopEvent.TimelineChanged)
            _events.tryEmit(HopEvent.NotificationsChanged)
            if (post.replyTo != null) return@launch
            delay(3_000)
            synchronized(lock) {
                val reply = PostRec(nextId("p"), friend, "Got this one a few seconds after you posted it. Hello from two phones over.", clock(), post.id, null)
                addPost(reply)
                notifs += NotifRec(nextId("n"), NotificationKind.Reply, friend, reply.id, clock())
            }
            _events.tryEmit(HopEvent.TimelineChanged)
            _events.tryEmit(HopEvent.NotificationsChanged)
        }
    }

    private fun simulateDmReply(peer: FeedId) {
        scope.launch {
            delay(2_000)
            synchronized(lock) {
                chats.getOrPut(peer) { mutableListOf() } += ChatRec(nextId("dm"), false, "Got it. Talk soon.", clock())
                unreadChats[peer] = (unreadChats[peer] ?: 0) + 1
            }
            _events.tryEmit(HopEvent.MessagesChanged(peer))
        }
    }

    // ---- Plumbing ------------------------------------------------------------------------

    private suspend fun <T> io(block: () -> T): T = withContext(dispatcher) { synchronized(lock) { block() } }

    private fun emit(event: HopEvent) {
        _events.tryEmit(event)
    }

    /** Test hook: the demo slug's feed id. */
    fun feedOf(slug: String): FeedId = slugs.getValue(slug)

    // chat ---- 0.4 chat in demo mode ---------------------------------------------------------
    // 0.3 rows (ChatRec, GroupMsgRec) are the base; 0.4 bodies live in chatExtras and are
    // resolved with the same rules as the core (ChatResolver).

    private val chatExtras = HashMap<String, MutableList<social.hop.data.ChatResolver.Entry>>()
    /** People the app hides in chats (its local block list), like the core's `set_chat_hidden`. */
    private var chatHidden: Set<FeedId> = emptySet()
    private val chatMediaBytes = HashMap<String, ByteArray>()
    private var chatSeq = 0L
    private var readReceiptsOn = true
    private var chatDemoSeeded = false

    private fun chatEntriesLocked(chat: String): List<social.hop.data.ChatResolver.Entry> {
        val m = requireMe()
        seedChatDemoLocked(m)
        val base = if (social.hop.data.model.ChatIds.isGroup(chat)) {
            requireGroup(chat).messages.map {
                social.hop.data.ChatResolver.Entry(
                    it.id, it.author, it.ts, it.ts,
                    if (it.event != null) social.hop.data.ChatResolver.Body.Event(it.event) else social.hop.data.ChatResolver.Body.Text(it.text.orEmpty()),
                )
            }
        } else {
            chats[chat].orEmpty().map {
                social.hop.data.ChatResolver.Entry(it.id, if (it.fromMe) m else chat, it.ts, it.ts, social.hop.data.ChatResolver.Body.Text(it.text))
            }
        }
        return base + chatExtras[chat].orEmpty()
    }

    /** Demo: Maya has reacted to my message, so reactions show up on first look. */
    private fun seedChatDemoLocked(m: FeedId) {
        if (chatDemoSeeded) return
        chatDemoSeeded = true
        val maya = slugs["maya"] ?: return
        val mine = chats[maya]?.firstOrNull { it.fromMe } ?: return
        chatExtras.getOrPut(maya) { ArrayList() } +=
            social.hop.data.ChatResolver.Entry(nextId("dm"), maya, ++chatSeq, mine.ts + MINUTE, social.hop.data.ChatResolver.Body.Reaction(mine.id, "❤️"))
    }

    private fun chatTickLocked(chat: String, r: social.hop.data.ChatResolver.Resolved): social.hop.data.model.ChatTick? {
        if (r.author != me || r.event != null) return null
        val age = clock() - r.ts
        val others = chatRecipientsLocked(chat)
        return when {
            age < 800 -> social.hop.data.model.ChatTick.Pending
            age < 2_500 -> social.hop.data.model.ChatTick.Sent
            readReceiptsOn && others.isNotEmpty() && others.indices.all { age > fakeSeenAfter(it) } -> social.hop.data.model.ChatTick.Seen
            else -> social.hop.data.model.ChatTick.Delivered
        }
    }

    /** Who my messages in [chat] are for. */
    private fun chatRecipientsLocked(chat: String): List<FeedId> =
        if (social.hop.data.model.ChatIds.isGroup(chat)) groupRecs[chat]?.members?.filter { it != me }.orEmpty() else listOf(chat)

    /** Demo: the i-th recipient reads my message this long after I sent it (a private chat: 6 s). */
    private fun fakeSeenAfter(i: Int): Long = 6_000L + 1_500L * i

    private fun seenByLocked(chat: String, r: social.hop.data.ChatResolver.Resolved): Int {
        if (r.author != me || r.event != null || !readReceiptsOn || !social.hop.data.model.ChatIds.isGroup(chat)) return 0
        val age = clock() - r.ts
        return chatRecipientsLocked(chat).indices.count { age > fakeSeenAfter(it) }
    }

    override suspend fun chatReceipts(chat: String, messageId: String): social.hop.data.model.ChatReceipts = io {
        val r = social.hop.data.ChatResolver.resolve(chatEntriesLocked(chat)).firstOrNull { it.id == messageId }
            ?: throw HopException.NotFound("That message isn't here any more")
        if (r.author != me || r.event != null) throw HopException.Invalid("Message info is for your own messages")
        val age = clock() - r.ts
        val seen = ArrayList<social.hop.data.model.ChatReceipt>()
        val delivered = ArrayList<social.hop.data.model.ChatReceipt>()
        val waiting = ArrayList<social.hop.data.model.ChatReceipt>()
        chatRecipientsLocked(chat).filter { it !in blocked }.forEachIndexed { i, p ->
            val profile = profileLocked(p)
            val deliveredAt = r.ts + 2_500
            when {
                readReceiptsOn && age > fakeSeenAfter(i) -> seen += social.hop.data.model.ChatReceipt(profile, deliveredAt, r.ts + fakeSeenAfter(i))
                age >= 2_500 -> delivered += social.hop.data.model.ChatReceipt(profile, deliveredAt, null)
                else -> waiting += social.hop.data.model.ChatReceipt(profile, null, null)
            }
        }
        social.hop.data.model.ChatReceipts(
            chatTickLocked(chat, r) ?: social.hop.data.model.ChatTick.Pending,
            r.ts,
            seen.sortedByDescending { it.seenAt ?: 0 },
            delivered,
            waiting,
        )
    }

    override suspend fun chatUnreadTotal(exclude: Set<String>): Int = io {
        unreadChats.filterKeys { it !in exclude && it !in blocked }.values.sum() +
            groupRecs.values.filter { it.id !in exclude }.sumOf { it.unread }
    }

    private fun chatItemsLocked(chat: String): List<social.hop.data.model.ChatItem> {
        val resolved = social.hop.data.ChatResolver.resolve(chatEntriesLocked(chat)).filter { it.author !in blocked && it.author !in chatHidden }
        val byId = resolved.associateBy { it.id }
        return resolved.map { r ->
            social.hop.data.model.ChatItem(
                id = r.id,
                author = profileLocked(r.author),
                fromMe = r.author == me,
                ts = r.ts,
                text = r.text,
                event = r.event,
                reply = r.replyTo?.let { id ->
                    val t = byId[id]
                    social.hop.data.model.ChatReply(id, t?.let { profileLocked(it.author) }, t?.let(social.hop.data.ChatResolver::summary), t?.removed == true)
                },
                media = r.media.map { it.copy(available = it.hash in chatMediaBytes) },
                sharedPost = r.sharedPost?.let { sp -> sp.copy(author = profileLocked(sp.author.feed), inNetwork = hopOf(sp.author.feed) != null, held = sp.id in postsById) },
                edited = r.edited,
                removed = r.removed,
                reactions = r.reactions.filter { it.first !in blocked && it.first !in chatHidden }.map { (who, e) -> social.hop.data.model.ChatReaction(e, profileLocked(who)) },
                tick = chatTickLocked(chat, r),
                seenBy = seenByLocked(chat, r),
                nudge = r.nudge,
                jam = r.jam?.let { j ->
                    social.hop.data.model.JamInvite(chat, j.room, j.title, profileLocked(j.host), j.ended || j.room in jamEnded || (jam?.room != j.room && jamQuietLocked(j.room, r.ts)), jam?.room == j.room, isPrivate = jam?.room != j.room && jamLinks.closed(j.room, r.ts))
                },
                forwarded = r.forwarded,
                appCard = r.appCard,
                apps = r.apps.filter { it.author !in blocked && it.author !in chatHidden }
                    .map { a ->
                        val mine = a.author == me
                        val others = if (mine) chatRecipientsLocked(chat) else emptyList()
                        val d = if (mine) appDelivery[a.seq] ?: fakeAppDelivery(a.ts, others) else null
                        social.hop.data.model.ChatApp(a.author, mine, a.ts, a.seq, a.kind, a.data, d?.first, d?.second.orEmpty(), others.size)
                    },
            )
        }
    }

    private fun emitChat(chat: String) =
        emit(if (social.hop.data.model.ChatIds.isGroup(chat)) HopEvent.GroupsChanged(chat) else HopEvent.MessagesChanged(chat))

    private fun addChatEntryLocked(chat: String, author: FeedId, body: social.hop.data.ChatResolver.Body): String {
        val id = nextId(if (social.hop.data.model.ChatIds.isGroup(chat)) "g" else "dm")
        chatExtras.getOrPut(chat) { ArrayList() } += social.hop.data.ChatResolver.Entry(id, author, ++chatSeq, clock(), body)
        return id
    }

    private fun requireChatMemberLocked(chat: String) {
        val m = requireMe()
        if (social.hop.data.model.ChatIds.isGroup(chat)) {
            if (m !in requireGroup(chat).members) throw HopException.Invalid("You're no longer in this group")
        } else {
            val hop = hopOf(chat)
            if (hop == null || hop == 0) throw HopException.Invalid("You can message people up to two hops away")
        }
    }

    override suspend fun chatMessages(chat: String, limit: Int): List<social.hop.data.model.ChatItem> = io {
        if (social.hop.data.model.ChatIds.isGroup(chat)) requireGroup(chat).unread = 0 else unreadChats.remove(chat)
        chatItemsLocked(chat).takeLast(limit)
    }

    override suspend fun chatSend(chat: String, input: social.hop.data.model.ChatSend): social.hop.data.model.ChatItem {
        if (input.isPlainText) {
            val id = if (social.hop.data.model.ChatIds.isGroup(chat)) sendGroupMessage(chat, input.text).id else sendMessage(chat, input.text).id
            return io { chatItemsLocked(chat).first { it.id == id } }
        }
        val item = io {
            requireChatMemberLocked(chat)
            val m = requireMe()
            if (social.hop.data.model.ChatIds.isGroup(chat)) {
                val g = requireGroup(chat)
                if (g.settings.adminsOnlySend && !g.isAdmin(m)) throw HopException.Invalid("Only admins can send messages")
            }
            val text = input.text.trim()
            if (text.hopLength() > Limits.DM_MAX_CHARS) throw HopException.Invalid("Messages are limited to ${Limits.DM_MAX_CHARS} characters")
            if (input.media.size > social.hop.data.model.ChatLimits.MEDIA_PER_MESSAGE) throw HopException.Invalid("At most 4 attachments per message")
            val media = input.media.map { mi ->
                if (mi.data.isEmpty() || mi.data.size > social.hop.data.model.ChatLimits.MEDIA_MAX_BYTES) throw HopException.Invalid("Attachments must be at most 200 KB")
                if (mi.kind == social.hop.data.model.ChatMediaKind.VOICE && mi.durationMs > social.hop.data.model.ChatLimits.VOICE_MAX_MS + 1_000) {
                    throw HopException.Invalid("Voice messages can be up to a minute long")
                }
                val hash = FakeIds.base32(FakeIds.sha256("chat-media:${++chatSeq}:${mi.data.size}"))
                chatMediaBytes[hash] = mi.data
                social.hop.data.model.ChatMedia(hash, mi.kind, mi.mime, mi.width, mi.height, mi.durationMs.coerceAtMost(social.hop.data.model.ChatLimits.VOICE_MAX_MS), mi.data.size + 16, mi.preview, true)
            }
            val shared = input.sharedPostId?.let { pid ->
                val p = postsById[pid] ?: throw HopException.NotFound("That post isn't on ${DeviceWords.thisDevice}")
                social.hop.data.model.SharedPost(p.id, profileLocked(p.author), p.text.orEmpty(), p.ts, p.images.size, inNetwork = true, held = true)
            }
            if (text.isEmpty() && media.isEmpty() && shared == null) throw HopException.Invalid("Write something first")
            val id = addChatEntryLocked(chat, m, social.hop.data.ChatResolver.Body.Message(text, input.replyTo, media, shared))
            chatItemsLocked(chat).first { it.id == id }
        }
        emitChat(chat)
        if (simulateActivity && input.replyTo != null) simulateChatReaction(chat, item.id)
        return item
    }

    private fun simulateChatReaction(chat: String, target: String) {
        scope.launch {
            delay(1_500)
            synchronized(lock) {
                val other = if (social.hop.data.model.ChatIds.isGroup(chat)) groupRecs[chat]?.members?.firstOrNull { it != me } else chat
                other ?: return@launch
                addChatEntryLocked(chat, other, social.hop.data.ChatResolver.Body.Reaction(target, "👍"))
            }
            emitChat(chat)
        }
    }

    /** Test hook: someone reacts in a chat. */
    fun simulateChatReactionFrom(chat: String, slug: String, target: String, emoji: String) {
        synchronized(lock) { addChatEntryLocked(chat, feed(slug), social.hop.data.ChatResolver.Body.Reaction(target, emoji)) }
        emitChat(chat)
    }

    private fun chatItemLocked(chat: String, id: String) =
        chatItemsLocked(chat).firstOrNull { it.id == id } ?: throw HopException.NotFound("That message isn't here any more")

    override suspend fun chatReact(chat: String, messageId: String, emoji: String) {
        io {
            requireChatMemberLocked(chat)
            val t = chatItemLocked(chat, messageId)
            if (t.event != null || t.removed) throw HopException.Invalid("You can't react to that")
            addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.Reaction(messageId, emoji.trim()))
        }
        emitChat(chat)
    }

    override suspend fun chatEdit(chat: String, messageId: String, text: String) {
        io {
            val t = chatItemLocked(chat, messageId)
            if (!t.fromMe || t.event != null || t.removed) throw HopException.Invalid("You can only edit your own messages")
            val clean = text.trim()
            if (clean.isEmpty() && t.media.isEmpty() && t.sharedPost == null) throw HopException.Invalid("A message can't be empty")
            if (clean.hopLength() > Limits.DM_MAX_CHARS) throw HopException.Invalid("Messages are limited to ${Limits.DM_MAX_CHARS} characters")
            addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.Edit(messageId, clean))
        }
        emitChat(chat)
    }

    override suspend fun chatUnsend(chat: String, messageId: String) {
        io {
            val t = chatItemLocked(chat, messageId)
            if (!t.fromMe || t.event != null) throw HopException.Invalid("You can only unsend your own messages")
            if (!t.removed) addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.Unsend(messageId))
        }
        emitChat(chat)
    }

    override suspend fun chatForward(chat: String, messageId: String, to: List<String>): List<social.hop.data.model.ChatForwardResult> {
        val (item, targets) = io {
            val item = chatItemLocked(chat, messageId)
            if (!social.hop.data.ChatForward.canForward(item)) throw HopException.Invalid("Only messages can be forwarded")
            if (item.media.any { it.hash !in chatMediaBytes }) throw HopException.Invalid("Download the photo or voice message before forwarding it")
            val targets = to.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (targets.isEmpty()) throw HopException.Invalid("Pick a chat to forward to")
            if (targets.size > social.hop.data.ChatForward.MAX_TARGETS) throw HopException.Invalid("Forward to at most ${social.hop.data.ChatForward.MAX_TARGETS} chats at once")
            item to targets
        }
        return targets.map { target ->
            val sent = runCatching {
                val m = io { requireMe() }
                val id = if (item.media.isEmpty() && item.sharedPost == null) {
                    chatSend(target, social.hop.data.model.ChatSend(item.text.orEmpty())).id
                } else {
                    io {
                        requireChatMemberLocked(target)
                        addChatEntryLocked(target, m, social.hop.data.ChatResolver.Body.Message(item.text.orEmpty(), null, item.media, item.sharedPost))
                    }
                }
                io { addChatEntryLocked(target, m, social.hop.data.ChatResolver.Body.Forwarded(id)) }
                emitChat(target)
            }
            social.hop.data.model.ChatForwardResult(target, sent.exceptionOrNull()?.let { it.message ?: "Couldn't send" })
        }
    }

    override suspend fun setChatHidden(feeds: Set<FeedId>) {
        io { chatHidden = feeds.toSet() }
    }

    override suspend fun chatMedia(hash: String): ByteArray? = io { chatMediaBytes[hash] }

    // chat lane (#121): view-once, with real AES-GCM so the demo and tests hold the same promises.
    private val viewOnceBlobs = HashMap<String, ByteArray>()

    private fun sealViewOnce(media: ByteArray): Triple<String, ByteArray, ByteArray> {
        val key = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, ByteArray(12)))
        val ct = c.doFinal(media)
        val hash = social.hop.data.ViewOnce.hex(java.security.MessageDigest.getInstance("SHA-256").digest(ct))
        return Triple(hash, key, ct)
    }

    private fun viewOnceRecord(key: ByteArray?, hash: String, size: Int, details: String): String =
        org.json.JSONObject().put("k", key?.let { social.hop.data.ViewOnce.hex(it) } ?: "").put("h", hash).put("n", size)
            .put("d", runCatching { org.json.JSONObject(details) }.getOrDefault(org.json.JSONObject())).toString()

    override suspend fun viewOnceSend(chat: String, media: ByteArray, details: String): social.hop.data.model.ChatItem {
        val (hash, key, ct) = sealViewOnce(media)
        media.fill(0)
        key.fill(0)
        synchronized(lock) { viewOnceBlobs[hash] = ct }
        return chatCardSend(chat, social.hop.data.ViewOnce.KIND, social.hop.data.ViewOnce.fallback(), viewOnceRecord(null, hash, ct.size, details))
    }

    /** Test and demo hook: [from] sends me a view-once photo in [chat]; the key comes in the event only. */
    fun simulateViewOnce(chat: String, from: FeedId, media: ByteArray, details: String, held: Boolean = true): String {
        val (hash, key, ct) = sealViewOnce(media)
        val id = synchronized(lock) {
            if (held) viewOnceBlobs[hash] = ct
            val id = addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.Text(social.hop.data.ViewOnce.fallback()))
            addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.App(id, social.hop.data.ViewOnce.KIND, viewOnceRecord(null, hash, ct.size, details)))
            id
        }
        emitChat(chat)
        emit(HopEvent.ChatApp(chat, from, social.hop.data.ViewOnce.KIND, id, viewOnceRecord(key, hash, ct.size, details)))
        key.fill(0)
        return id
    }

    override suspend fun viewOnceHeld(hash: String): Boolean = io { hash in viewOnceBlobs }

    override suspend fun viewOnceOpen(hash: String, key: ByteArray): ByteArray? = io {
        val ct = viewOnceBlobs.remove(hash) ?: return@io null
        runCatching {
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, ByteArray(12)))
            c.doFinal(ct)
        }.getOrNull().also { ct.fill(0) }
    }

    override suspend fun viewOnceForget(hash: String) { io { viewOnceBlobs.remove(hash)?.fill(0) } }

    override suspend fun fetchChatMedia(hash: String) {
        if (io { hash in chatMediaBytes }) emit(HopEvent.ImageReady(hash))
    }

    override suspend fun chatPreviews(): List<social.hop.data.model.ChatPreview> = io {
        requireMe()
        val ids = (chats.keys + chatExtras.keys.filter { !social.hop.data.model.ChatIds.isGroup(it) }).filter { it !in blocked && it !in chatHidden }.distinct() + groupRecs.keys
        ids.mapNotNull { chat ->
            val items = chatItemsLocked(chat)
            val last = items.lastOrNull() ?: return@mapNotNull null
            val unread = if (social.hop.data.model.ChatIds.isGroup(chat)) groupRecs[chat]?.unread ?: 0 else unreadChats[chat] ?: 0
            val summary = when {
                last.removed -> "Message removed"
                last.event != null -> last.event
                !last.text.isNullOrBlank() -> last.text
                last.media.isNotEmpty() -> if (last.media.first().kind == social.hop.data.model.ChatMediaKind.VOICE) "Voice message" else "Photo"
                last.sharedPost != null -> "Shared a post"
                else -> ""
            }
            val K = social.hop.data.model.ChatPreviewKind
            val kind = when {
                last.removed -> K.REMOVED
                last.event != null -> K.EVENT
                !last.text.isNullOrBlank() -> K.TEXT
                last.media.any { it.kind == social.hop.data.model.ChatMediaKind.VOICE } -> K.VOICE
                last.media.isNotEmpty() -> K.PHOTO
                last.sharedPost != null -> K.POST
                else -> K.TEXT
            }
            social.hop.data.model.ChatPreview(
                chat, summary, last.ts, unread, last.tick,
                lastKind = kind,
                lastFromMe = last.fromMe,
                lastAuthor = if (last.fromMe) "You" else last.author.name,
                lastMediaCount = last.media.size,
                lastDurationMs = last.media.firstOrNull { it.kind == social.hop.data.model.ChatMediaKind.VOICE }?.durationMs ?: 0,
                lastPostAuthor = last.sharedPost?.author?.name,
            )
        }.sortedByDescending { it.lastTs ?: 0 }
    }

    override suspend fun setReadReceipts(on: Boolean) = io { readReceiptsOn = on }
    override suspend fun readReceipts(): Boolean = io { readReceiptsOn }


    // jam ---- Jam in demo mode: one room, kept here with the host's rules (JamQueue) ----------

    private class JamRec(
        val room: String,
        val chat: String,
        val title: String,
        var host: FeedId,
        val members: MutableList<FeedId>,
        var queue: social.hop.jam.JamQueue = social.hop.jam.JamQueue(),
        val chat_: MutableList<social.hop.data.model.JamChatLine> = ArrayList(),
        var control: social.hop.data.model.JamControlMode = social.hop.data.model.JamControlMode.Everyone,
        var controllers: List<FeedId> = emptyList(),
        /** #92: a personal Jam ([chat] is empty). */
        val personal: Boolean = false,
    )

    private var jam: JamRec? = null

    /** #92: a friend's personal Jam, as friends see it. */
    private class FriendJamRec(
        val room: String,
        val host: FeedId,
        val title: String,
        val track: social.hop.jam.JamQueue.Track?,
        val playing: Boolean,
        val listeners: List<FeedId>,
        val canJoin: Boolean,
        val startedMs: Long,
    )

    private val friendJams = LinkedHashMap<FeedId, FriendJamRec>()
    private val jamEnded = HashSet<String>()
    /** #130: Jam links and private rooms. */
    private val jamLinks = FakeJamLinks()
    /** When something last happened in a chat Jam's room, as this phone sees it (as the core: events and "still here"). */
    private val jamActive = HashMap<String, Long>()

    /** As the core: a chat Jam invite older than the quiet window with nothing in its room within it has ended. */
    private fun jamQuietLocked(room: String, postedMs: Long): Boolean {
        val now = clock()
        return now - postedMs >= JAM_QUIET_MS && now - (jamActive[room] ?: Long.MIN_VALUE / 2) >= JAM_QUIET_MS
    }

    /** Tests: someone in the chat Jam [room] said "still here" (or did something) now. */
    fun simulateJamActivity(room: String) {
        synchronized(lock) { jamActive[room] = clock() }
    }

    /** Tests: the app is killed in its Jam: no Leave, no "ended" posted. */
    fun simulateJamKilled() {
        synchronized(lock) {
            val j = jam ?: return
            jamActive[j.room] = clock()
            jam = null
        }
    }
    private var jamLineId = 0L

    private fun jamViewLocked(j: JamRec): social.hop.data.model.Jam {
        val q = j.queue
        return social.hop.data.model.Jam(
            room = j.room, chat = j.chat, title = j.title, host = profileLocked(j.host), amHost = j.host == me,
            members = j.members.map(::profileLocked),
            queue = q.tracks.map { social.hop.data.model.JamTrack(it.id, it.videoId, it.title, it.artist, it.durationMs, profileLocked(it.addedBy)) },
            current = q.current, playing = q.playing, positionMs = q.positionMs, atMs = q.atMs, rev = q.rev, connected = true,
            control = j.control, controllers = j.controllers,
            canControl = social.hop.data.model.JamControl.canControl(j.control, j.controllers, me ?: "", j.host),
            personal = j.personal,
            shuffle = q.shuffle, unshuffled = q.unshuffled, keepGoing = q.keepGoing,
            isPrivate = jamLinks.isPrivate(j.room),
            canShare = !jamLinks.isPrivate(j.room) && (j.personal || social.hop.data.model.JamControl.canControl(j.control, j.controllers, me ?: "", j.host)),
        )
    }

    private fun friendJamViewLocked(f: FriendJamRec) = social.hop.data.model.FriendJam(
        room = f.room, host = profileLocked(f.host), title = f.title,
        track = f.track?.let { social.hop.data.model.JamTrack(it.id, it.videoId, it.title, it.artist, it.durationMs, profileLocked(it.addedBy)) },
        playing = f.playing, listeners = f.listeners.map(::profileLocked), canJoin = f.canJoin,
        joined = jam?.room == f.room, startedMs = f.startedMs, activeMs = f.startedMs,
    )

    /**
     * Demo and tests: [host] (a friend) is in a personal Jam playing [track] with [others].
     * Null [track] ends it.
     */
    fun simulateFriendJam(host: FeedId, title: String, track: social.hop.data.model.JamTrackInput?, others: List<FeedId> = emptyList(), canJoin: Boolean = true) {
        synchronized(lock) {
            if (track == null) friendJams.remove(host)
            else friendJams[host] = FriendJamRec(
                room = FakeIds.base32(FakeIds.sha256("friendjam:$host:${clock()}")).take(32), host = host, title = title,
                track = social.hop.jam.JamQueue.Track(0, track.videoId, track.title, track.artist, track.durationMs, host),
                playing = true, listeners = listOf(host) + others, canJoin = canJoin, startedMs = clock(),
            )
        }
        emit(HopEvent.FriendsJamsChanged)
    }

    override suspend fun jamStartPersonal(title: String, friendsCanJoin: Boolean, showToFriends: Boolean): social.hop.data.model.Jam {
        val view = io {
            if (jam != null) throw HopException.Invalid("You're already in a Jam")
            val m = requireMe()
            val clean = title.trim().replace(Regex("\\s+"), " ").take(social.hop.data.model.JamLimits.TITLE_MAX_CHARS).ifEmpty { "Jam" }
            val room = FakeIds.base32(FakeIds.sha256("jam:${++chatSeq}:${clock()}")).take(32)
            jam = JamRec(room, "", clean, m, mutableListOf(m), personal = true)
            // 0.9.1: my own is listed with friends' ones (as their phones see it).
            if (showToFriends) friendJams[m] = FriendJamRec(room, m, clean, null, false, listOf(m), friendsCanJoin, clock())
            jamViewLocked(jam!!)
        }
        emit(HopEvent.JamChanged(view))
        if (showToFriends) emit(HopEvent.FriendsJamsChanged)
        return view
    }

    override fun liveJams() = social.hop.jam.LiveJams.flow(this, clock, tick = false)
    override val personalJams: Boolean get() = true

    override suspend fun friendsJams(): List<social.hop.data.model.FriendJam> = io {
        val m = me ?: return@io emptyList()
        friendJams.values.filter { (it.host == m || isFriendLocked(m, it.host)) && it.host !in blocked }.map(::friendJamViewLocked).reversed()
    }

    override suspend fun jamJoinFriend(host: FeedId): social.hop.data.model.Jam {
        val view = io {
            val m = requireMe()
            if (host != m && !isFriendLocked(m, host)) throw HopException.Invalid("Only their friends can join their Jams")
            val f = friendJams[host] ?: throw HopException.Invalid("This Jam has ended")
            // As the core: I can always go back into mine.
            if (!f.canJoin && host != m) throw HopException.Invalid("They haven't let friends join this Jam")
            jam?.let { if (it.room == f.room) return@io jamViewLocked(it) else throw HopException.Invalid("Leave your Jam first") }
            val q = f.track?.let { social.hop.jam.JamQueue(tracks = listOf(it), current = it.id, playing = f.playing, atMs = clock(), nextId = 1) }
                ?: social.hop.jam.JamQueue()
            jam = JamRec(f.room, "", f.title, f.host, (f.listeners + m).distinct().toMutableList(), queue = q, personal = true)
            jamViewLocked(jam!!)
        }
        emit(HopEvent.JamChanged(view))
        emit(HopEvent.FriendsJamsChanged)
        return view
    }

    private fun emitJamLocked() {
        jam?.let { emit(HopEvent.JamChanged(jamViewLocked(it))) }
    }

    /** Someone else in the chat, for the demo's simulated friend. */
    private fun jamOtherLocked(chat: String): FeedId? =
        if (social.hop.data.model.ChatIds.isGroup(chat)) groupRecs[chat]?.members?.firstOrNull { it != me } else chat

    override suspend fun jamStart(chat: String, title: String): social.hop.data.model.Jam {
        val view = io {
            if (chat.isNotEmpty()) requireChatMemberLocked(chat) // profile (#97): "" is a personal Jam (#92)
            if (jam != null) throw HopException.Invalid("You're already in a Jam")
            val m = requireMe()
            val clean = title.trim().replace(Regex("\\s+"), " ").take(social.hop.data.model.JamLimits.TITLE_MAX_CHARS).ifEmpty { "Jam" }
            val room = FakeIds.base32(FakeIds.sha256("jam:${++chatSeq}:${clock()}")).take(32)
            if (chat.isNotEmpty()) addChatEntryLocked(chat, m, social.hop.data.ChatResolver.Body.JamInvite(room, clean, m))
            jam = JamRec(room, chat, clean, m, mutableListOf(m))
            jamActive[room] = clock()
            jamViewLocked(jam!!)
        }
        if (chat.isNotEmpty()) emitChat(chat)
        emit(HopEvent.JamChanged(view))
        if (simulateActivity && chat.isNotEmpty()) {
            scope.launch {
                delay(2_500)
                synchronized(lock) {
                    val j = jam?.takeIf { it.room == view.room } ?: return@launch
                    val other = jamOtherLocked(chat) ?: return@launch
                    if (other !in j.members) j.members += other
                    emitJamLocked()
                }
            }
        }
        return view
    }

    override suspend fun jamJoin(chat: String, messageId: String): social.hop.data.model.Jam {
        val view = io {
            val item = chatItemLocked(chat, messageId)
            val inv = item.jam ?: throw HopException.NotFound("That isn't a Jam invite")
            jam?.let { if (it.room == inv.room) return@io jamViewLocked(it) else throw HopException.Invalid("Leave your Jam first") }
            if (inv.ended) throw HopException.Invalid("That Jam has ended")
            if (inv.isPrivate) throw HopException.Invalid("this Jam is private now")
            val m = requireMe()
            val host = inv.host.feed
            val j = JamRec(inv.room, chat, inv.title, host, mutableListOf(host, m))
            // The demo host already has something playing.
            j.queue = j.queue.apply(
                social.hop.data.model.JamCommand.Add(
                    listOf(
                        social.hop.data.model.JamTrackInput("jfKfPfyJRdk", "lofi hip hop radio", "Lofi Girl", 0),
                        social.hop.data.model.JamTrackInput("dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", 213_000),
                    ),
                ),
                host, clock(),
            )
            j.chat_ += social.hop.data.model.JamChatLine(++jamLineId, profileLocked(host), false, "hiii welcome 🎧", clock())
            jam = j
            jamActive[j.room] = clock()
            jamViewLocked(j)
        }
        emitChat(chat)
        emit(HopEvent.JamChanged(view))
        return view
    }

    override suspend fun jamInvite(chat: String) {
        io {
            requireChatMemberLocked(chat)
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            addChatEntryLocked(chat, requireMe(), social.hop.data.ChatResolver.Body.JamInvite(j.room, j.title, j.host))
        }
        emitChat(chat)
    }

    override suspend fun jamCommand(command: social.hop.data.model.JamCommand) {
        val changed = io {
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            val m = requireMe()
            val controls = social.hop.data.model.JamControl.canControl(j.control, j.controllers, m, j.host)
            val ok = controls ||
                social.hop.data.model.JamControl.allowedWithoutControl(command, j.queue.current) { id -> j.queue.tracks.any { it.id == id && it.addedBy == m } }
            if (!ok) throw HopException.Invalid("Only people with control can do that")
            j.queue = j.queue.apply(command, m, clock(), controls)
            (command as? social.hop.data.model.JamCommand.SetPrivate)?.let { jamLinks.setPrivate(j.room, it.on, clock()) } == true
        }
        synchronized(lock) { emitJamLocked() }
        if (changed) emitPrivateAction((command as social.hop.data.model.JamCommand.SetPrivate).on)
    }

    override suspend fun jamChat(text: String) {
        val line = io {
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            val clean = text.trim()
            if (clean.isEmpty()) throw HopException.Invalid("Write something first")
            if (clean.hopLength() > social.hop.data.model.JamLimits.CHAT_MAX_CHARS) throw HopException.Invalid("Keep it under 300 characters")
            social.hop.data.model.JamChatLine(++jamLineId, profileLocked(requireMe()), true, clean, clock()).also { j.chat_ += it }
        }
        emit(HopEvent.JamChat(line))
        if (simulateActivity) {
            scope.launch {
                delay(1_800)
                val reply = synchronized(lock) {
                    val j = jam ?: return@launch
                    val other = j.members.firstOrNull { it != me } ?: return@launch
                    social.hop.data.model.JamChatLine(++jamLineId, profileLocked(other), false, listOf("this one slaps", "turn it up", "haha yes", "🔥🔥").random(), clock())
                        .also { j.chat_ += it }
                }
                emit(HopEvent.JamChat(reply))
            }
        }
    }

    override suspend fun jamLeave(endForEveryone: Boolean) {
        val ended = io {
            val j = jam ?: return@io null
            val m = requireMe()
            jam = null
            jamActive[j.room] = clock()
            val over = j.host == m && (endForEveryone || j.members.none { it != m })
            // 0.9.1: my own personal Jam stays listed while others are still in it.
            friendJams[m]?.takeIf { it.room == j.room }?.let { f ->
                if (over) friendJams.remove(m)
                else friendJams[m] = FriendJamRec(f.room, f.host, f.title, f.track, f.playing, j.members.filter { it != m }, f.canJoin, f.startedMs)
            }
            if (over) {
                jamEnded += j.room
                if (!j.personal) addChatEntryLocked(j.chat, m, social.hop.data.ChatResolver.Body.JamEnded(j.room))
            }
            HopEvent.JamEnded(j.room, j.chat, if (over && endForEveryone) "ended" else "left") to j.chat
        } ?: return
        emit(ended.first)
        if (ended.second.isNotEmpty()) emitChat(ended.second) else emit(HopEvent.FriendsJamsChanged)
    }

    override suspend fun jamSetControl(mode: social.hop.data.model.JamControlMode) {
        io {
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            if (j.host != requireMe()) throw HopException.Invalid("Only the host can change that")
            j.control = mode
        }
        synchronized(lock) { emitJamLocked() }
    }

    override suspend fun jamGrantControl(member: FeedId, granted: Boolean) {
        io {
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            if (j.host != requireMe()) throw HopException.Invalid("Only the host can change that")
            if (member !in j.members) throw HopException.Invalid("They're not in the Jam")
            j.controllers = social.hop.data.model.JamControl.grant(j.controllers, member, granted, j.members)
        }
        synchronized(lock) { emitJamLocked() }
    }

    override suspend fun jamMakeHost(member: FeedId) {
        io {
            val j = jam ?: throw HopException.Invalid("You're not in a Jam")
            val m = requireMe()
            if (j.host != m) throw HopException.Invalid("Only the host can do that")
            if (member == m || member !in j.members) throw HopException.Invalid("They're not in the Jam")
            // As in the core: the new host goes first, the old one rejoins last.
            j.members.remove(member)
            j.members.remove(m)
            j.members.add(0, member)
            j.members.add(m)
            j.host = member
        }
        synchronized(lock) { emitJamLocked() }
    }

    override suspend fun jamCurrent(): social.hop.data.model.Jam? = io { jam?.let(::jamViewLocked) }

    override suspend fun jamChatLog(): List<social.hop.data.model.JamChatLine> = io { jam?.chat_?.toList().orEmpty() }

    /** Test and demo hook: [slug] starts a Jam in [chat] and invites me. */
    fun simulateJamInviteFrom(chat: String, slug: String, title: String = "Friday night"): String {
        val from = feed(slug)
        val (id, profile) = synchronized(lock) {
            val room = FakeIds.base32(FakeIds.sha256("jam:${++chatSeq}:$slug")).take(32)
            addChatEntryLocked(chat, from, social.hop.data.ChatResolver.Body.JamInvite(room, title, from)) to profileLocked(from)
        }
        emitChat(chat)
        emit(HopEvent.JamInvited(chat, id, profile, title))
        return id
    }

    /** Test and demo hook: [slug], the last host of the Jam [room] in [chat], ends it: its end is posted there (as the core: a chat event only). */
    fun simulateJamEndedBy(chat: String, slug: String, room: String) {
        synchronized(lock) { addChatEntryLocked(chat, feed(slug), social.hop.data.ChatResolver.Body.JamEnded(room)) }
        emitChat(chat)
    }

    // #130: Jam links and private Jams (FakeJamLinks keeps them).

    override suspend fun jamShareLink(fresh: Boolean): String = io {
        val j = jam ?: throw HopException.Invalid("you're not in a Jam")
        if (jamLinks.isPrivate(j.room)) throw HopException.Invalid("make the Jam public to share a link")
        if (!jamViewLocked(j).canShare) throw HopException.Invalid("only people who can control the Jam can share a link")
        jamLinks.link(j.room, requireMe(), j.title, fresh)
    }

    override suspend fun jamLinkPreview(code: String): social.hop.data.model.JamLinkPreview = io {
        val m = requireMe()
        val l = jamLinks.read(code)
        social.hop.data.model.JamLinkPreview(l.room, l.title, profileLocked(l.from), l.from == m || isFriendLocked(m, l.from), jam?.room == l.room)
    }

    override suspend fun jamJoinLink(code: String): social.hop.data.model.Jam {
        if (simulateActivity) delay(1_500) // the demo's sharer takes a moment to answer
        val view = io {
            val m = requireMe()
            val l = jamLinks.read(code)
            jam?.let { if (it.room == l.room) return@io jamViewLocked(it) else throw HopException.Invalid("Leave your Jam first") }
            jamLinks.refusal(code, ended = l.room in jamEnded)?.let { throw HopException.Invalid(it) }
            // Not friends yet: the link makes us friends (as an invite does), then they let me in.
            if (l.from != m && !isFriendLocked(m, l.from)) {
                if (follows.getValue(m).add(l.from)) followTs[m to l.from] = clock()
                if (follows.getValue(l.from).add(m)) followTs[l.from to m] = clock()
                blocked.remove(l.from)
            }
            val j = JamRec(l.room, "", l.title, l.from, mutableListOf(l.from, m), personal = true)
            j.queue = j.queue.apply(
                social.hop.data.model.JamCommand.Add(listOf(social.hop.data.model.JamTrackInput("jfKfPfyJRdk", "lofi hip hop radio", "Lofi Girl", 0))),
                l.from, clock(),
            )
            jam = j
            jamViewLocked(j)
        }
        emit(HopEvent.TimelineChanged)
        emit(HopEvent.JamChanged(view))
        return view
    }

    private fun emitPrivateAction(on: Boolean) {
        val me = synchronized(lock) { profileLocked(requireMe()) }
        emit(HopEvent.JamAction(social.hop.data.model.JamAction(me, true, if (on) "private_on" else "private_off", null, 0, 0)))
    }

    /** Tests and demo: [slug] is in a Jam called [title] and shares its link. Returns the code. */
    fun simulateJamLink(slug: String, title: String = "Friday night"): String = synchronized(lock) {
        val room = FakeIds.base32(FakeIds.sha256("jam:${++chatSeq}:link:$slug")).take(32)
        jamLinks.link(room, feed(slug), title, fresh = false)
    }

    /** Tests: the host of the Jam [room] (one I'm not in) made it private ([on]) or public. */
    fun simulateJamPrivate(room: String, on: Boolean) {
        synchronized(lock) { jamLinks.setPrivate(room, on, clock()) }
    }

    /** Tests: what happens to the Jam [code] is for. Returns the link that works now (a new one after [FakeJamLinkChange.NewLink]). */
    fun simulateJamLinkChange(code: String, change: FakeJamLinkChange): String = synchronized(lock) {
        val l = jamLinks.read(code)
        when (change) {
            FakeJamLinkChange.Ended -> jamEnded += l.room
            FakeJamLinkChange.Unreachable -> jamLinks.unreachable += l.room
            FakeJamLinkChange.NewLink -> return@synchronized jamLinks.link(l.room, l.from, l.title, fresh = true)
        }
        code
    }

    // ---- growth: network health -----------------------------------------------------------

    /**
     * Two demo pubs: one connected while online, one automatic pub last seen hours ago.
     * The connected pub gets my posts a few seconds after I write them.
     */
    override suspend fun networkHealth(): social.hop.data.model.NetworkHealth = io { // growth
        val m = requireMe()
        val now = clock()
        val mine = posts.filter { it.author == m }
        val latest = mine.maxByOrNull { it.ts }
        val seq = mine.size.toLong()
        val delivered = online && latest != null && now - latest.ts >= FAKE_PUB_DELAY_MS
        val pubs = listOf(
            social.hop.data.model.PubHealth(
                feed = "@demo-pub-community",
                name = "Hop community pub",
                auto = false,
                connected = online,
                lastSyncMs = if (online) now - 40_000 else now - 26 * MINUTE,
                mySeq = if (delivered) seq else (seq - 1).coerceAtLeast(0),
            ),
            social.hop.data.model.PubHealth(
                feed = "@demo-pub-frankfurt",
                name = "Frankfurt pub",
                auto = true,
                connected = false,
                lastSyncMs = now - 3 * 60 * MINUTE,
                mySeq = (seq - 2).coerceAtLeast(0),
            ),
        )
        social.hop.data.model.NetworkHealth(
            online = online,
            peers = if (online) follows.getValue(m).count { it !in blocked }.coerceAtMost(8) + 1 else 0,
            following = follows.getValue(m).count { it !in blocked },
            friendsOfFriends = users.keys.count { hopOf(it) == 2 },
            pubs = pubs,
            latestPostSeq = latest?.let { seq },
            latestPostTs = latest?.ts,
            latestPostPubs = if (latest == null) 0 else pubs.count { it.mySeq >= seq },
        )
    }

    // ---- calls: group-call presence (0.4) ------------------------------------------------

    override suspend fun callProbeGroup(groupId: String): social.hop.data.model.LiveGroupCall? = io {
        val g = requireGroup(groupId)
        val m = requireMe()
        if (m !in g.members || g.left) throw HopException.Invalid("You're not in this group")
        liveGroupCalls[groupId]?.let { live -> live.copy(participants = live.participants.filter { it in g.members && it != m }) }
            ?.takeIf { it.participants.isNotEmpty() }
    }

    /** Test hook and demo: a call is running in [groupId] among [participants] (feed ids). */
    fun simulateGroupCallLive(groupId: String, session: String, participants: List<FeedId>, video: Boolean = false) {
        synchronized(lock) { liveGroupCalls[groupId] = social.hop.data.model.LiveGroupCall(session, video, participants) }
    }

    /** Test hook: the call in [groupId] is over. */
    fun simulateGroupCallOver(groupId: String) {
        synchronized(lock) { liveGroupCalls.remove(groupId) }
    }

    // karma ---- the core's rules over the demo network (FakeKarma) ------------------------

    private var lastMyKarma: Long? = null

    init {
        // Like the core, tell the app when my karma moves. Runs on [dispatcher] (the test's own in
        // tests), not the activity dispatcher: a watcher left on Dispatchers.Default outlives each
        // test and wakes view models after Dispatchers.Main was reset, failing a later test.
        scope.launch(dispatcher) {
            _events.collect { e ->
                if (e is HopEvent.TimelineChanged || e is HopEvent.NotificationsChanged || e is HopEvent.ProfilesChanged) {
                    val change = synchronized(lock) {
                        val m = me ?: return@synchronized null
                        val now = karmaLocked(m).total
                        val prev = lastMyKarma
                        lastMyKarma = now
                        if (prev != null && prev != now) social.hop.data.model.KarmaChanged(now, prev) else null
                    }
                    change?.let { _events.tryEmit(it) }
                }
            }
        }
    }

    override suspend fun karma(feed: FeedId): social.hop.data.model.Karma = io { karmaLocked(feed) }
    override suspend fun myPostLimit(): Int = io { karmaLocked(requireMe()).tier.postLimit }

    override suspend fun karmaMany(feeds: List<FeedId>): List<social.hop.data.model.KarmaBrief> = io {
        feeds.take(500).map { social.hop.data.model.KarmaBrief(it, karmaLocked(it).total) }
    }

    private fun karmaLocked(feed: FeedId): social.hop.data.model.Karma {
        if (feed !in users) return social.hop.data.model.Karma.empty(feed)
        val acts = ArrayList<FakeKarma.Act>()
        val shared = HashSet<MsgId>()
        for (p in posts) {
            if (p.author != feed || p.text == null) continue
            val kind = when {
                p.replyTo != null -> if (postsById[p.replyTo]?.author == feed) null else social.hop.data.model.KarmaKind.Reply
                p.quote != null -> if (postsById[p.quote]?.author == feed || !shared.add(p.quote)) null else social.hop.data.model.KarmaKind.Share
                p.images.isNotEmpty() || p.photo -> social.hop.data.model.KarmaKind.MediaPost
                else -> social.hop.data.model.KarmaKind.TextPost
            } ?: continue
            acts += FakeKarma.Act(kind, p.ts, p.id)
        }
        for (r in reposts) {
            if (r.by != feed || postsById[r.target]?.author == feed || !shared.add(r.target)) continue
            acts += FakeKarma.Act(social.hop.data.model.KarmaKind.Share, r.ts, "r" + r.target)
        }
        for (l in likes) {
            if (l.by != feed || postsById[l.target]?.author == feed) continue
            acts += FakeKarma.Act(social.hop.data.model.KarmaKind.Like, l.ts, "l" + l.target)
        }
        for (other in follows[feed].orEmpty()) {
            if (other != feed && follows[other]?.contains(feed) == true) {
                acts += FakeKarma.Act(social.hop.data.model.KarmaKind.Friend, baseTs - DAY, "f$other")
            }
        }
        for ((acceptor, via) in joinedVia) {
            if (via.first == feed && acceptor in follows[feed].orEmpty() && follows[acceptor]?.contains(feed) == true) {
                acts += FakeKarma.Act(social.hop.data.model.KarmaKind.InvitedFriend, via.second, "i$acceptor")
            }
        }
        val u = users.getValue(feed)
        if (!u.displayName.isNullOrBlank()) acts += FakeKarma.Act(social.hop.data.model.KarmaKind.Name, baseTs - DAY, "n")
        if (u.avatar != null) acts += FakeKarma.Act(social.hop.data.model.KarmaKind.ProfilePhoto, baseTs - DAY, "a")

        val mine = posts.filter { it.author == feed && it.text != null }.mapTo(HashSet()) { it.id }
        val received = ArrayList<FakeKarma.Received>()
        for (l in likes) if (l.target in mine && l.by != feed) {
            received += FakeKarma.Received(social.hop.data.model.KarmaKind.LikeReceived, l.ts, l.target, l.by)
        }
        for (p in posts) {
            if (p.author == feed || p.text == null) continue
            if (p.replyTo != null && p.replyTo in mine) {
                received += FakeKarma.Received(social.hop.data.model.KarmaKind.ReplyReceived, p.ts, p.replyTo, p.author)
            } else if (p.replyTo == null && p.quote != null && p.quote in mine) {
                received += FakeKarma.Received(social.hop.data.model.KarmaKind.ShareReceived, p.ts, p.quote, p.author)
            }
        }
        for (r in reposts) if (r.target in mine && r.by != feed) {
            received += FakeKarma.Received(social.hop.data.model.KarmaKind.ShareReceived, r.ts, r.target, r.by)
        }
        return FakeKarma.score(feed, acts, received, clock())
    }

    /**
     * profile (#97): who engaged with one post, and when. The same rule the core follows: one
     * person counts once, at their most recent touch, and a touch's weight halves every day.
     */
    private class Popularity {
        /** (who, when, weight, reposted rather than liked). */
        val by = mutableListOf<Quad>()

        data class Quad(val who: FeedId, var ts: Long, var weight: Double, val repost: Boolean)

        fun add(who: FeedId, ts: Long, weight: Double, repost: Boolean) {
            val e = by.firstOrNull { it.who == who && it.repost == repost }
            if (e == null) by.add(Quad(who, ts, weight, repost)) else { e.ts = maxOf(e.ts, ts); e.weight = maxOf(e.weight, weight) }
        }

        fun merge(other: Popularity) = other.by.forEach { add(it.who, it.ts, it.weight, it.repost) }

        fun score(now: Long): Double = by.groupBy { it.who }
            .map { (_, touches) -> touches.maxBy { it.ts } }
            .sumOf { it.weight * Math.pow(0.5, (now - it.ts).coerceAtLeast(0).toDouble() / HALF_LIFE_MS) }

        fun who(repost: Boolean): List<FeedId> = by.filter { it.repost == repost }.map { it.who }.distinct()
    }

    companion object {
        private const val MINUTE = 60_000L
        private const val DAY = 24 * 60 * MINUTE

        // profile (#97): the "Popular with your friends" rule, as the core has it.
        private const val HALF_LIFE_MS = 24.0 * 60 * 60 * 1000
        private const val ROTATE_MS = 15 * 60 * 1000L
        private const val FORGET_MS = 24 * 60 * 60 * 1000L
        private const val WIDER_WEIGHT = 0.5
        private const val TIER_STEP = 0.1155 // ln(2) / 6

        /** Scores within one step share a tier, and a tier is dealt by the running order. */
        private fun tier(score: Double): Long = if (score <= 0.0) Long.MIN_VALUE else Math.floor(Math.log(score) / TIER_STEP).toLong()

        /** A post's place in running order [bucket]: stable inside one, different in the next. */
        private fun rotationKey(id: MsgId, bucket: Long): Long {
            var h = -0x340d631b7bdddcdbL xor bucket
            for (c in id) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }
        const val FETCH_MS = 1_200L
        const val CALL_RING_MS = 900L
        const val CALL_ANSWER_MS = 2_400L
        const val CALL_CONNECT_MS = 600L
        const val CALL_RING_TIMEOUT_MS = 45_000L
        const val LOOPBACK_FRAMES = 10
        /** growth: how long the demo pub takes to pick up a new post. */
        const val FAKE_PUB_DELAY_MS = 4_000L
        /** As the core's `QUIET_MS`: a chat Jam with nothing in its room this long has ended. */
        const val JAM_QUIET_MS = 20 * MINUTE
    }
}
