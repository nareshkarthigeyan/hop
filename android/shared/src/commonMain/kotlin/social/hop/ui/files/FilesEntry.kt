package social.hop.ui.files

import androidx.compose.runtime.Composable
import social.hop.data.model.ChatItem
import social.hop.ui.money.MoneyPeople

/** Reviewing an offer before accepting: the real type (from its first bytes), and warnings. */
@Composable
expect fun FileAcceptSheet(chat: String, card: String, item: ChatItem, people: MoneyPeople, onDismiss: () -> Unit)

/**
 * A file offer in the chat. Several sent together ([burst], two or more) draw as one card that
 * expands; the chat skips the rest of the burst.
 */
@Composable
expect fun FileOfferCardView(chat: String, item: ChatItem, people: MoneyPeople, burst: List<ChatItem>? = null)

/** What the Files screen and the chat info's Files tab show for [chat]. */
@Composable
expect fun FilesPanel(chat: String, items: List<ChatItem>, people: MoneyPeople? = null)

/** The Files screen for chat [chat]: full screen, from chat info, a file card or + → Send files. */
@Composable
expect fun FilesScreen(chat: String, items: List<ChatItem>, people: MoneyPeople, onBack: () -> Unit)

/** Sends files from the system picker (any type, several at once) to friend [chat]. */
@Composable
expect fun SendFilesLauncher(chat: String, onDone: () -> Unit)
