package social.hop.ui.common

import social.hop.platform.PlatformContext
import social.hop.platform.shareText as platformShareText
import social.hop.platform.copyText as platformCopyText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import social.hop.platform.LocalPlatformContext
import social.hop.data.model.Post
import social.hop.ui.LocalNavigator
import social.hop.ui.components.PostActions

/** The standard wiring of post rows to navigation, the share sheet and a ViewModel. */
@Composable
fun rememberPostActions(vm: PostListViewModel): PostActions {
    val nav = LocalNavigator.current
    val context = LocalPlatformContext.current
    val container = LocalAppContainer.current
    val keyScope = social.hop.ui.components.LocalSharedKeyScope.current
    return remember(vm, nav, keyScope) {
        PostActions(
            // Same key as the row's avatar (PostRow), so it flies into the thread.
            open = { nav.thread(it.id, "avatar-$keyScope-${it.rowKey}") },
            openProfile = { p, key -> nav.profile(p.feed, key) },
            reply = { nav.compose(replyTo = it.id) },
            like = vm::toggleLike,
            repost = vm::toggleRepost,
            quote = { nav.compose(quote = it.id) },
            share = { container.sharing.value = it },
            delete = vm::delete,
            copy = {
                copyText(context, it.text.orEmpty())
                container.toast("Copied")
            },
            mention = { nav.search("@$it") },
            sendInChat = { nav.go(social.hop.ui.Routes.shareToChat(it.id)) },
            block = { container.blocking.value = it.author },
        )
    }
}

fun shareText(context: PlatformContext, text: String) = context.platformShareText(text)

fun copyText(context: PlatformContext, text: String, label: String = "Hop") = context.platformCopyText(text, label)
