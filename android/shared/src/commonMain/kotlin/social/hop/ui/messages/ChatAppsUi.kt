package social.hop.ui.messages

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import social.hop.AppContainer
import social.hop.data.model.ChatItem
import social.hop.ui.components.LocalNow
import social.hop.ui.theme.HopTheme
import social.hop.util.Format

/**
 * chat lane: sending cards and app records from the UI. Each send also tells open views of that
 * chat to reload ([changed]), so my own tick or move shows at once.
 */
object ChatApps {
    private val _changed = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** Chat ids where I just sent a card or a record. */
    val changed: SharedFlow<String> = _changed.asSharedFlow()

    suspend fun start(container: AppContainer, chat: String, kind: Int, text: String, data: String): ChatItem {
        val item = container.backend.chatCardSend(chat, kind, text, data)
        _changed.tryEmit(chat)
        return item
    }

    suspend fun send(container: AppContainer, chat: String, target: String, kind: Int, data: String) {
        container.backend.chatAppSend(chat, target, kind, data)
        _changed.tryEmit(chat)
    }

    /** Something else I did in [chat] (removed a card): reload it. */
    fun touched(chat: String) {
        _changed.tryEmit(chat)
    }

    /** My name as others see it in a card's text for older apps. */
    suspend fun myName(container: AppContainer): String = runCatching { container.backend.me().name }.getOrDefault("Someone")
}

/**
 * A card in the chat, placed like a message (mine on the right) with the author's name in a group
 * and the time under it. A long press opens the usual message menu.
 */
@Composable
internal fun CardRow(m: ChatItem, showAuthor: Boolean, onLongPress: (Rect) -> Unit, content: @Composable () -> Unit) {
    val c = HopTheme.colors
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalAlignment = if (m.fromMe) Alignment.End else Alignment.Start,
    ) {
        if (showAuthor) Text(m.author.name, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(start = 12.dp, bottom = 2.dp))
        Box(
            Modifier
                .onGloballyPositioned { bounds = Rect(it.positionOnScreen(), it.size.toSize()) }
                .pointerInput(m.id) { detectTapGestures(onLongPress = { onLongPress(bounds) }) },
        ) { content() }
        if (m.reactions.isNotEmpty()) {
            val counts = m.reactions.groupingBy { it.emoji }.eachCount()
            Text(
                counts.entries.joinToString("  ") { (e, n) -> if (n > 1) "$e $n" else e },
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("card-reactions"),
            )
        }
        Text(Format.chat(m.ts, LocalNow.current), style = HopTheme.meta(HopTheme.type.caption), color = c.tertiary, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
    }
}
