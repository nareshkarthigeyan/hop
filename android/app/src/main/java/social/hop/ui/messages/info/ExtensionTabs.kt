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
 * Splits (#95): bill splitting (balances, expenses, Settle up), from the money lane's
 * [social.hop.ui.money.SplitsPanel]. Always shown, so a chat can start splitting from here.
 */
object SplitsTab : ChatInfoTab {
    override val id = "splits"
    override val title = "Splits"
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = social.hop.ui.money.SplitsInfo.count(ctx.items)
    override fun LazyListScope.content(ctx: ChatInfoContext) {
        item("splits") { social.hop.ui.money.SplitsPanel(ctx.chat, ctx.items) }
    }
}
