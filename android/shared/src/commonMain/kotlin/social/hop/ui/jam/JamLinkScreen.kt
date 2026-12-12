package social.hop.ui.jam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.JamInviteLinks
import social.hop.data.model.JamLinkPreview
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.CenteredLoader
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.components.ThinSpinner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** #130: where opening a Jam link stands. */
sealed interface JamLinkState {
    data object Loading : JamLinkState
    /** The link can't be read: [message] says why. */
    data class Invalid(val message: String) : JamLinkState
    /** Its sharer isn't a friend yet: ask before adding them and joining. */
    data class Ask(val preview: JamLinkPreview) : JamLinkState
    data class Joining(val preview: JamLinkPreview) : JamLinkState
    data class Failed(val preview: JamLinkPreview, val message: String) : JamLinkState
    /** In the Jam: it's open, and this screen goes. */
    data object Done : JamLinkState

    companion object {
        /** What a link does once read: open the Jam I'm in already, join a friend's at once, or ask first. */
        fun after(p: JamLinkPreview, inRoom: String?): JamLinkState = when {
            p.joined || inRoom == p.room -> Done
            p.friends -> Joining(p)
            else -> Ask(p)
        }
    }
}

class JamLinkViewModel(private val container: AppContainer, code: String) : ViewModel() {
    private val code = JamInviteLinks.parse(code) ?: code.trim()
    private val _state = MutableStateFlow<JamLinkState>(JamLinkState.Loading)
    val state = _state.asStateFlow()
    @Volatile private var gone = false

    init {
        viewModelScope.launch {
            runCatching { container.backend.jamLinkPreview(code) }
                .onSuccess { p ->
                    when (val next = JamLinkState.after(p, container.jam.jam.value?.room)) {
                        JamLinkState.Done -> {
                            container.jam.expanded.value = true
                            _state.value = next
                        }
                        is JamLinkState.Joining -> join(p)
                        else -> _state.value = next
                    }
                }
                .onFailure { e -> _state.value = JamLinkState.Invalid(e.friendly()) }
        }
    }

    /** "Add and join", or "Try again". */
    fun join() {
        when (val s = _state.value) {
            is JamLinkState.Ask -> join(s.preview)
            is JamLinkState.Failed -> join(s.preview)
            else -> Unit
        }
    }

    private fun join(p: JamLinkPreview) {
        _state.value = JamLinkState.Joining(p)
        // On the app's scope: it goes on, and opens the Jam, if this screen is closed first.
        container.scope.launch {
            runCatching { container.jam.joinLink(code) }
                .onSuccess { _state.value = JamLinkState.Done }
                .onFailure { e -> if (gone) container.jam.messages.tryEmit(e.friendly()) else _state.value = JamLinkState.Failed(p, e.friendly()) }
        }
    }

    override fun onCleared() {
        gone = true
    }
}

/** #130: a Jam link opened in Hop (`hop.nareshkarthigeyan.com/j#hopj1.…`). */
@Composable
fun JamLinkScreen(code: String) {
    val vm = hopViewModel(key = "joinJam-$code") { JamLinkViewModel(it, code) }
    val s by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    LaunchedEffect(s) { if (s == JamLinkState.Done) nav.back() }
    JamLinkContent(s, onJoin = vm::join, onClose = nav::back)
}

/** The screen's body for [s] (its own function so screenshots can draw it). */
@Composable
internal fun JamLinkContent(s: JamLinkState, onJoin: () -> Unit, onClose: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxSize().background(c.background).navigationBarsPadding().testTag("jam-link-screen")) {
        HopTopBar("Join a Jam", onBack = onClose)
        when (s) {
            JamLinkState.Loading, JamLinkState.Done -> CenteredLoader()
            is JamLinkState.Invalid -> Body {
                Title("This link doesn't work")
                Line(s.message, Modifier.testTag("jam-link-error"))
                Spacer(Modifier.height(Space.xl))
                PillButton("Close", onClose, Modifier.fillMaxWidth().testTag("jam-link-close"), style = ButtonStyle.Outline)
            }
            is JamLinkState.Ask -> Body {
                Faces(s.preview)
                Title("Add ${s.preview.from.name} and join their Jam")
                Spacer(Modifier.height(Space.xs))
                Text("“${s.preview.title}”", style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.testTag("jam-link-title"))
                Line("You'll be friends on Hop and join “${s.preview.title}”.")
                Spacer(Modifier.height(Space.xl))
                PillButton("Add and join", onJoin, Modifier.fillMaxWidth().testTag("jam-link-join"), style = ButtonStyle.Accent)
                Spacer(Modifier.height(Space.s))
                PillButton("Not now", onClose, Modifier.fillMaxWidth().testTag("jam-link-not-now"), style = ButtonStyle.Quiet)
            }
            is JamLinkState.Joining -> Body {
                Faces(s.preview)
                Title("Joining “${s.preview.title}”…")
                Spacer(Modifier.height(Space.m))
                Row(Modifier.testTag("jam-link-status"), verticalAlignment = Alignment.CenterVertically) {
                    ThinSpinner(16.dp, c.secondary)
                    Spacer(Modifier.width(Space.s))
                    Text("Asking ${s.preview.from.name}…", style = HopTheme.type.callout, color = c.secondary)
                }
                Line("It can take up to a minute.")
            }
            is JamLinkState.Failed -> Body {
                Faces(s.preview)
                Title("Couldn't join “${s.preview.title}”")
                Line(s.message, Modifier.testTag("jam-link-error"))
                Spacer(Modifier.height(Space.xl))
                PillButton("Try again", onJoin, Modifier.fillMaxWidth().testTag("jam-link-retry"), style = ButtonStyle.Outline)
                Spacer(Modifier.height(Space.s))
                PillButton("Close", onClose, Modifier.fillMaxWidth().testTag("jam-link-close"), style = ButtonStyle.Quiet)
            }
        }
    }
}

@Composable
private fun Body(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

/** The sharer, with the Jam mark at their shoulder. */
@Composable
private fun Faces(p: JamLinkPreview) {
    Box(Modifier.padding(bottom = Space.l)) {
        Avatar(p.from, 72.dp)
        Box(Modifier.align(Alignment.BottomEnd).background(HopTheme.colors.background, CircleShape).padding(3.dp)) { JamLogo(28.dp) }
    }
}

@Composable
private fun Title(text: String) {
    Text(text, style = HopTheme.type.title, color = HopTheme.colors.text, textAlign = TextAlign.Center)
}

@Composable
private fun Line(text: String, modifier: Modifier = Modifier) {
    Text(text, style = HopTheme.type.callout, color = HopTheme.colors.secondary, textAlign = TextAlign.Center, modifier = modifier.padding(top = Space.s))
}
