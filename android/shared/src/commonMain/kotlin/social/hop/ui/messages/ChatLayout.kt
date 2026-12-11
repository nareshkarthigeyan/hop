package social.hop.ui.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.theme.HopTheme

/**
 * The frame of a chat screen: the top bar, then everything else.
 *
 * The top bar is laid out on its own and drawn last, over an opaque background, and only the part
 * below it makes room for the keyboard. Before, the whole screen padded for the keyboard, so when
 * the keyboard, the Jam mini-player docked above it, a reply strip or tag suggestions left less
 * height than the fixed rows needed, the column overflowed and was centred: the top bar slid up
 * under the status bar (hidden, or with the status bar see-through over it). Now the body shrinks
 * and clips instead, and nothing in it can draw over the top bar.
 */
@Composable
internal fun ChatScaffold(
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    body: @Composable ColumnScope.() -> Unit,
) {
    val c = HopTheme.colors
    Column(modifier.fillMaxSize().background(c.background)) {
        Box(Modifier.zIndex(1f).background(c.background).testTag("chat-top-bar")) { header() }
        Column(Modifier.weight(1f).fillMaxWidth().clipToBounds().imePadding(), content = body)
    }
}

/** The top bar's ⋯: search this chat, and its wallpaper. */
@Composable
internal fun ChatMoreButton(chat: String, onSearch: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var wallpaper by remember { mutableStateOf(false) }
    Box {
        HopIconButton(HopIcons.More, "More", { open = true }, modifier = Modifier.testTag("chat-more"))
        HopMenu(open, { open = false }) {
            HopMenuItem("Search this chat", HopIcons.Search) { open = false; onSearch() }
            HopMenuItem("Wallpaper", HopIcons.Palette) { open = false; wallpaper = true }
        }
    }
    if (wallpaper) WallpaperSheet(chat) { wallpaper = false }
}
