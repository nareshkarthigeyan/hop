package social.hop.ui.messages.info

import androidx.compose.foundation.lazy.LazyListScope

/**
 * Files (#94): documents and other attachments shared in the chat.
 *
 * money lane (#94): files sent phone to phone in this chat, with live transfers' progress.
 */
object FilesTab : ChatInfoTab {
    override val id = "files"
    override val title = "Files"
    // money lane (#94): direct file transfer, with its own empty state.
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = ctx.items.count { it.appCard == social.hop.data.MoneyKind.FILE_OFFER && !it.removed }
    override fun LazyListScope.content(ctx: ChatInfoContext) {
        item("files") { social.hop.ui.files.FilesPanel(ctx.chat, ctx.items, social.hop.ui.money.rememberMoneyPeople(ctx.chat, ctx.items)) }
    }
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
