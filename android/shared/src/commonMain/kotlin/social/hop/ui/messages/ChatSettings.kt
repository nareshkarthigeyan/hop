package social.hop.ui.messages

import social.hop.platform.DeviceWords
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** The "Seen" read-receipts setting (kept by the core; on by default from 0.4.1). */
class ChatSettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val _seen = MutableStateFlow(true)
    val seen = _seen.asStateFlow()

    init {
        viewModelScope.launch { _seen.value = runCatching { container.backend.readReceipts() }.getOrDefault(false) }
    }

    fun setSeen(on: Boolean) {
        _seen.value = on
        viewModelScope.launch {
            runCatching { container.backend.setReadReceipts(on) }.onFailure { e ->
                _seen.value = !on
                container.toast(e.friendly())
            }
        }
    }
}

/** Rows for Settings → Chats. */
@Composable
fun ChatPrivacySettings() {
    val vm = hopViewModel { ChatSettingsViewModel(it) }
    val seen by vm.seen.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    val prefs = social.hop.ui.common.LocalAppContainer.current.chatPrefs
    val typing by prefs.typing.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Read receipts", style = HopTheme.type.headline, color = c.text)
            Text(
                "Show \"Seen\" when you've opened a private chat, and see it from others who turn it on too. With it off, you see one tick when a pub has your message and two when their phone does.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(Space.m))
        Switch(
            checked = seen,
            onCheckedChange = vm::setSeen,
            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
            modifier = Modifier.testTag("read-receipts"),
        )
    }
    // chat: "typing…", sent only to people connected right now and never stored. Mutual like receipts.
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Send typing indicator", style = HopTheme.type.headline, color = c.text)
            Text(
                "Show \"typing…\" to the people in a chat while you write, and see it from them. Off: you send none and see none.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(Space.m))
        Switch(
            checked = typing,
            onCheckedChange = prefs::setTyping,
            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
            modifier = Modifier.testTag("typing-indicator"),
        )
    }
}

/** Settings → Appearance: the wallpaper for chats that don't have their own. */
@Composable
fun ChatWallpaperSettings() {
    val prefs = social.hop.ui.common.LocalAppContainer.current.chatPrefs
    val default by prefs.defaultWallpaper.collectAsStateWithLifecycle()
    social.hop.ui.settings.SettingsHeader("Chat wallpaper")
    WallpaperSwatches(
        ChatWallpaper.of(default).id,
        onPick = { prefs.setDefaultWallpaper(it.orEmpty()) },
        withDefault = false,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s).testTag("chat-wallpaper-default"),
    )
    social.hop.ui.settings.SettingsFootnote("For every chat without its own. Pick one for a single chat from its ⋯ menu. Only on ${DeviceWords.thisDevice}.", Modifier.padding(top = Space.s))
}
