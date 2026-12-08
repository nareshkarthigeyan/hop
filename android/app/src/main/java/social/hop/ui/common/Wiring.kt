package social.hop.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import social.hop.data.model.Post
import social.hop.ui.LocalNavigator
import social.hop.ui.components.PostActions

/** The standard wiring of post rows to navigation, the share sheet and a ViewModel. */
@Composable
fun rememberPostActions(vm: PostListViewModel): PostActions {
    val nav = LocalNavigator.current
    val context = LocalContext.current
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
            share = { sharePost(context, it) },
            delete = vm::delete,
            copy = {
                copyText(context, it.text.orEmpty())
                container.toast("Copied")
            },
            mention = { nav.search("@$it") },
            sendInChat = { nav.go(social.hop.ui.Routes.shareToChat(it.id)) },
        )
    }
}

fun sharePost(context: Context, post: Post) {
    val text = buildString {
        append(post.text ?: "")
        append("\n\n— ${post.author.name} (@${post.author.handle}) on Hop")
    }
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun shareText(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun copyText(context: Context, text: String, label: String = "Hop") {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}
