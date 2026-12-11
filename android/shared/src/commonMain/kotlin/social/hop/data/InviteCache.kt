package social.hop.data

import social.hop.platform.PlatformContext
import social.hop.platform.keyValues
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One invite code reused for a while. Every createInvite() publishes a message
 * in your feed, and codes work any number of times, so sharing a post or opening
 * the invite screen shouldn't mint a new one each time. A code carries your
 * current addresses, so it's renewed after [MAX_AGE_MS].
 */
class InviteCache(context: PlatformContext?, private val backend: HopBackend, private val clock: () -> Long) {
    private val prefs = context?.keyValues("invite")
    private val mutex = Mutex()

    suspend fun code(): String = mutex.withLock {
        // Kept per identity: a reset or restore on this phone must not hand out the old key's invite.
        val me = backend.me().feed
        val saved = prefs?.getString(KEY_CODE, null)
        val at = prefs?.getLong(KEY_AT, 0L) ?: 0L
        if (saved != null && prefs?.getString(KEY_FEED, null) == me && clock() - at in 0 until MAX_AGE_MS) return saved
        backend.createInvite().also { fresh ->
            prefs?.edit()?.putString(KEY_CODE, fresh)?.putString(KEY_FEED, me)?.putLong(KEY_AT, clock())?.apply()
        }
    }

    /** [code], or null when the core can't make one right now. */
    suspend fun codeOrNull(): String? = runCatching { code() }.getOrNull()

    private companion object {
        const val KEY_CODE = "code"
        const val KEY_AT = "at"
        const val KEY_FEED = "feed"
        const val MAX_AGE_MS = 12 * 60 * 60_000L
    }
}
