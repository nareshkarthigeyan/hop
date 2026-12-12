package social.hop.ui

import androidx.savedstate.read
import social.hop.platform.Uri
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NavHostController

object Routes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val NOTIFICATIONS = "notifications"
    const val MESSAGES = "messages"
    const val ME = "me"
    const val THREAD = "thread/{id}?key={key}"
    const val PROFILE = "profile/{feed}?key={key}"
    const val COMPOSE = "compose?replyTo={replyTo}&quote={quote}&draft={draft}" // feed: draft
    /** 0.6: [which] is "friends" (of feed), "requests" (to me) or "sent" (my pending requests). */
    const val FOLLOWS = "follows/{feed}/{which}"
    const val CHAT = "chat/{feed}"
    const val SEARCH = "search?q={q}"
    const val INVITE = "invite"
    const val SETTINGS = "settings"
    const val EDIT_PROFILE = "editProfile"
    const val NEW_PHOTO = "newPhoto"
    const val NEW_MESSAGE = "newMessage"
    const val GUIDELINES = "guidelines"
    /** Save your backup words: show them, then check three. */
    const val BACKUP_WORDS = "backupWords"
    const val STORAGE = "storage"
    const val NEW_GROUP = "newGroup"
    const val GROUP = "group/{id}"
    const val GROUP_INFO = "groupInfo/{id}"
    const val GROUP_ADD = "groupAdd/{id}"
    const val CALL = "call"
    // feed
    const val BOOKMARKS = "bookmarks"
    const val DRAFTS = "drafts"
    const val MUTED_WORDS = "mutedWords"
    const val BLOCKED = "blocked"
    const val MONEY = "money" // money lane (#95)

    val tabs = setOf(HOME, DISCOVER, NOTIFICATIONS, MESSAGES, ME)

    fun thread(id: String, key: String? = null) = "thread/${Uri.encode(id)}" + (key?.let { "?key=${Uri.encode(it)}" } ?: "")
    fun profile(feed: String, key: String? = null) = "profile/${Uri.encode(feed)}" + (key?.let { "?key=${Uri.encode(it)}" } ?: "")
    fun compose(replyTo: String? = null, quote: String? = null, draft: String? = null): String {
        val params = listOfNotNull(
            replyTo?.let { "replyTo=${Uri.encode(it)}" },
            quote?.let { "quote=${Uri.encode(it)}" },
            draft?.let { "draft=${Uri.encode(it)}" }, // feed
        )
        return "compose" + if (params.isEmpty()) "" else "?" + params.joinToString("&")
    }
    fun follows(feed: String, which: String) = "follows/${Uri.encode(feed)}/$which"
    fun friends(feed: String) = follows(feed, "friends")
    val friendRequests: String get() = follows("me", "requests")
    val requestsSent: String get() = follows("me", "sent")
    fun chat(feed: String) = "chat/${Uri.encode(feed)}"
    fun search(q: String) = "search?q=${Uri.encode(q)}"
    fun group(id: String) = "group/${Uri.encode(id)}"
    fun groupInfo(id: String) = "groupInfo/${Uri.encode(id)}"
    fun groupAdd(id: String) = "groupAdd/${Uri.encode(id)}"
    // profile (#68): a group's invite link (admins), and joining by a link.
    const val GROUP_INVITE = "groupInvite/{id}"
    fun groupInvite(id: String) = "groupInvite/${Uri.encode(id)}"
    const val JOIN_GROUP = "joinGroup?code={code}"
    fun joinGroup(code: String) = "joinGroup?code=${Uri.encode(code)}"
    // #130: a Jam link opened in Hop.
    const val JOIN_JAM = "joinJam?code={code}"
    fun joinJam(code: String) = "joinJam?code=${Uri.encode(code)}"

    // chat: pick a chat to send a post to.
    /** chat: forward message {id} of chat {chat} to other chats. */
    const val FORWARD = "forward/{chat}/{id}"
    fun forward(chat: String, id: String) = "forward/${Uri.encode(chat)}/${Uri.encode(id)}"
    /** chat: a private chat's info page (the person, then what's shared in the chat). */
    const val CHAT_INFO = "chatInfo/{feed}"
    fun chatInfo(feed: String) = "chatInfo/${Uri.encode(feed)}"
    const val SHARE_TO_CHAT = "shareToChat/{post}"
    fun shareToChat(post: String) = "shareToChat/${Uri.encode(post)}"

    // links: the sandboxed in-app browser for links in posts and chats.
    const val BROWSER = "browser?url={url}"
    fun browser(url: String) = "browser?url=${Uri.encode(url)}"
}

/** Typed navigation helpers over the NavController. */
class Navigator(val controller: NavHostController) {
    fun back() {
        controller.popBackStack()
    }

    fun go(route: String) = controller.navigate(route) { launchSingleTop = true }

    fun tab(route: String) {
        controller.navigate(route) {
            popUpTo(Routes.HOME) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    /** Opens a tab from outside the app (deep link, notification): a clean stack, nothing restored. */
    fun tabFresh(route: String) {
        controller.navigate(route) {
            popUpTo(Routes.HOME) { inclusive = route == Routes.HOME }
            launchSingleTop = true
        }
    }

    fun thread(id: String, key: String? = null) = go(Routes.thread(id, key))
    fun profile(feed: String, key: String? = null) = go(Routes.profile(feed, key))
    fun compose(replyTo: String? = null, quote: String? = null) = go(Routes.compose(replyTo, quote))
    fun follows(feed: String, which: String) = go(Routes.follows(feed, which))
    fun chat(feed: String) = go(Routes.chat(feed))
    fun search(q: String) = go(Routes.search(q))
    fun group(id: String) = go(Routes.group(id))
    fun browser(url: String) = controller.navigate(Routes.browser(url)) // links

    fun toMain() {
        controller.navigate(Routes.HOME) {
            popUpTo(0) { inclusive = true }
        }
    }

    fun toOnboarding() {
        controller.navigate(Routes.ONBOARDING) {
            popUpTo(0) { inclusive = true }
        }
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("No navigator") }

// ---- growth -----------------------------------------------------------------

/** Routes added in 0.4 for sharing into Hop and network health. Registered in HopRoot. */
object GrowthRoutes { // growth
    /** Content shared from another app: post it or send it in a chat. */
    const val SHARE = "share"

    /** "How reachable am I", from Settings. */
    const val NETWORK = "network"
}

/** A navigation argument (string) of a back stack entry's [arguments][androidx.navigation.NavBackStackEntry.arguments]. */
fun androidx.savedstate.SavedState?.str(key: String): String? = this?.read { getStringOrNull(key) }
