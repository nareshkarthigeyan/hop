package social.hop.ui.messages.info

import androidx.compose.foundation.lazy.LazyListScope

/**
 * Files (#94): documents and other attachments shared in the chat.
 *
 * Hidden until it has content. The files lane fills in [count] (files among `ctx.items`) and
 * [content] (one row per file); nothing else on the info page needs to change.
 */
object FilesTab : ChatInfoTab {
    override val id = "files"
    override val title = "Files"
    override val alwaysShown = false
    override fun count(ctx: ChatInfoContext) = 0
    override fun LazyListScope.content(ctx: ChatInfoContext) {}
}

/**
 * Splits (#95): bill splitting (balances, expenses, Settle up).
 *
 * Hidden until it has content. The splits lane fills in [count] and [content].
 */
object SplitsTab : ChatInfoTab {
    override val id = "splits"
    override val title = "Splits"
    override val alwaysShown = false
    override fun count(ctx: ChatInfoContext) = 0
    override fun LazyListScope.content(ctx: ChatInfoContext) {}
}
