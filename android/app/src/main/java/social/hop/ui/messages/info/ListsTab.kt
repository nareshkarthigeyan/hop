package social.hop.ui.messages.info

import androidx.compose.foundation.lazy.LazyListScope

/** Lists and countdowns shared in the chat (#103). */
object ListsTab : ChatInfoTab {
    override val id = "lists"
    override val title = "Lists"
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = 0

    override fun LazyListScope.content(ctx: ChatInfoContext) {
        item("lists-empty") { InfoEmpty("No lists yet", "Shopping lists, packing lists and countdowns made in this chat show up here.") }
    }
}
