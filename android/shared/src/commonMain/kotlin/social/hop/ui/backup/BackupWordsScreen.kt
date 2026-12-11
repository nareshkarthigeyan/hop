package social.hop.ui.backup

import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.Mascot
import android.app.Activity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.ui.LocalNavigator
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.settings.BackupWarning
import social.hop.ui.settings.WordGrid
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics
import kotlin.random.Random

/** Checking that the backup words were written down: three random positions, typed back. */
object BackupCheck {
    const val COUNT = 3

    /** [count] distinct 0-based positions out of [wordCount], in order (so they're asked top to bottom). */
    fun positions(wordCount: Int, random: Random, count: Int = COUNT): List<Int> {
        require(wordCount >= count) { "need at least $count words" }
        return (0 until wordCount).shuffled(random).take(count).sorted()
    }

    /** Spaces and capitals don't matter: a keyboard adds both. */
    fun normalize(word: String): String = word.trim().lowercase()

    /** Indexes into [positions] whose answer doesn't match the word there. */
    fun wrong(words: List<String>, positions: List<Int>, answers: List<String>): List<Int> =
        positions.indices.filter { i ->
            val want = words.getOrNull(positions[i])?.let(::normalize)
            want == null || normalize(answers.getOrElse(i) { "" }) != want
        }

    fun passes(words: List<String>, positions: List<Int>, answers: List<String>): Boolean =
        positions.isNotEmpty() && wrong(words, positions, answers).isEmpty()

    /** "word 7" for position 6. */
    fun label(position: Int): String = "Word ${position + 1}"
}

enum class BackupStage { Intro, Words, Check, Done }

data class BackupState(
    val stage: BackupStage = BackupStage.Intro,
    val words: List<String>? = null,
    /** My handle, to label the password-manager entry. */
    val handle: String = "",
    val revealed: Boolean = false,
    val positions: List<Int> = emptyList(),
    val answers: List<String> = emptyList(),
    /** Indexes into [positions] that were wrong at the last check. */
    val wrong: List<Int> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

class BackupViewModel(private val container: AppContainer, private val random: Random = Random.Default) : ViewModel() {
    private val _state = MutableStateFlow(BackupState())
    val state = _state.asStateFlow()

    fun showWords() {
        if (_state.value.words != null) {
            _state.update { it.copy(stage = BackupStage.Words) }
            return
        }
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            runCatching { container.backend.exportMnemonic() }
                .onSuccess { w ->
                    val handle = runCatching { container.backend.me().handle }.getOrDefault("")
                    _state.update { it.copy(loading = false, words = w.trim().split(Regex("\\s+")), handle = handle, stage = BackupStage.Words) }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.friendly()) } }
        }
    }

    fun reveal() = _state.update { it.copy(revealed = true) }

    /** "I've saved them": ask for three of them. */
    fun startCheck() {
        val words = _state.value.words ?: return
        val positions = BackupCheck.positions(words.size, random)
        _state.update { it.copy(stage = BackupStage.Check, positions = positions, answers = positions.map { "" }, wrong = emptyList()) }
    }

    fun onAnswer(i: Int, text: String) = _state.update { s ->
        s.copy(answers = s.answers.mapIndexed { k, a -> if (k == i) text.take(16) else a }, wrong = s.wrong - i)
    }

    /** Saved in a password manager, which confirmed it: that counts, no typing check needed. */
    fun savedToPasswordManager() = finish()

    /** Back to the list to look again; the same three positions are asked afterwards. */
    fun lookAgain() = _state.update { it.copy(stage = BackupStage.Words) }

    fun check(): Boolean {
        val s = _state.value
        val words = s.words ?: return false
        val wrong = BackupCheck.wrong(words, s.positions, s.answers)
        if (wrong.isNotEmpty()) {
            _state.update { it.copy(wrong = wrong) }
            return false
        }
        finish()
        return true
    }

    /** Done: the words leave memory, and the checklist ticks. */
    private fun finish() {
        _state.update { it.copy(stage = BackupStage.Done, words = null, answers = emptyList(), wrong = emptyList()) }
        viewModelScope.launch { runCatching { container.starter.setBackupChecked() } }
    }

    fun toast(message: String) = container.toast(message)
}

/** Save your backup words: why, the words, then a three-word check before it counts as done. */
@Composable
fun BackupWordsScreen() {
    val vm = hopViewModel { BackupViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion

    // The words never appear in screenshots or the recents thumbnail while they're loaded.
    val secret = state.words != null
    DisposableEffect(secret) {
        val window = (context as? Activity)?.window
        if (secret && window != null) {
            social.hop.ui.common.PhotoShield.acquire(window)
            onDispose { social.hop.ui.common.PhotoShield.release(window) }
        } else {
            onDispose { }
        }
    }

    Column(Modifier.fillMaxSize().background(c.background).imePadding().testTag("backup-screen")) {
        HopTopBar("Backup words", onBack = {
            if (state.stage == BackupStage.Check) vm.lookAgain() else nav.back()
        })
        AnimatedContent(
            targetState = state.stage,
            transitionSpec = { fadeIn(tween(if (reduced) 0 else 220)) togetherWith fadeOut(tween(if (reduced) 0 else 120)) },
            label = "backup",
            modifier = Modifier.weight(1f),
        ) { stage ->
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Spacer(Modifier.height(Space.l))
                    when (stage) {
                        BackupStage.Intro -> {
                            // Worried until the words are somewhere safe.
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Mascot(MascotPose.Worried, width = 200.dp, height = 120.dp)
                            }
                            Title("Save your backup words", "24 words are the only way back into your account if you lose this phone. There's no password and no one to reset it.")
                            Spacer(Modifier.height(Space.l))
                            BackupWarning()
                            Spacer(Modifier.height(Space.l))
                            Text("Save them to your password manager, copy them somewhere safe, or write them down. It takes a minute.", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(horizontal = Space.page))
                            state.error?.let {
                                Spacer(Modifier.height(Space.m))
                                Text(it, style = HopTheme.type.callout, color = c.danger, modifier = Modifier.padding(horizontal = Space.page))
                            }
                        }
                        BackupStage.Words -> {
                            Title("Save them somewhere safe", "Your password manager is easiest. Keep them out of screenshots and shared notes.")
                            Spacer(Modifier.height(Space.m))
                            WordGrid(state.words.orEmpty(), state.revealed, onReveal = vm::reveal)
                            if (state.revealed) {
                                val scope = rememberCoroutineScope()
                                val activity = androidx.activity.compose.LocalActivity.current
                                Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                    if (WordsVault.available && activity != null) {
                                        PillButton(
                                            "Save to password manager",
                                            {
                                                scope.launch {
                                                    when (WordsVault.save(activity, state.handle, state.words.orEmpty())) {
                                                        WordsVault.Outcome.Saved -> { haptics.tick(); vm.savedToPasswordManager() }
                                                        WordsVault.Outcome.Cancelled -> Unit
                                                        WordsVault.Outcome.Failed -> vm.toast("Couldn't reach a password manager. Copy them instead.")
                                                    }
                                                }
                                            },
                                            style = ButtonStyle.Outline,
                                            small = true,
                                            leading = HopIcons.Key,
                                            modifier = Modifier.weight(1f).testTag("backup-save-manager"),
                                        )
                                    }
                                    PillButton(
                                        "Copy",
                                        {
                                            WordsVault.copy(context, state.words.orEmpty())
                                            vm.toast("Copied. Paste them somewhere private; the clipboard clears in a minute.")
                                        },
                                        style = ButtonStyle.Outline,
                                        small = true,
                                        modifier = Modifier.weight(1f).testTag("backup-copy"),
                                    )
                                }
                            }
                        }
                        BackupStage.Check -> {
                            Title("Check three words", "Type these words from where you saved them, to be sure it's right.")
                            Spacer(Modifier.height(Space.l))
                            state.positions.forEachIndexed { i, pos ->
                                WordField(
                                    modifier = Modifier.padding(horizontal = Space.page),
                                    label = BackupCheck.label(pos),
                                    value = state.answers.getOrElse(i) { "" },
                                    wrong = i in state.wrong,
                                    last = i == state.positions.lastIndex,
                                    onValue = { vm.onAnswer(i, it) },
                                    fieldTag = "backup-check-$i",
                                )
                                Spacer(Modifier.height(Space.m))
                            }
                            if (state.wrong.isNotEmpty()) {
                                Text(
                                    state.wrong.joinToString(prefix = "That doesn't match ", separator = " or ", postfix = ". Check your list and try again.") {
                                        BackupCheck.label(state.positions[it]).lowercase()
                                    },
                                    style = HopTheme.type.callout,
                                    color = c.danger,
                                    modifier = Modifier.padding(horizontal = Space.page).semantics { liveRegion = LiveRegionMode.Polite }.testTag("backup-error"),
                                )
                            }
                        }
                        BackupStage.Done -> {
                            Column(Modifier.fillMaxWidth().padding(top = Space.xxl, start = Space.page, end = Space.page), horizontalAlignment = Alignment.CenterHorizontally) {
                                Mascot(MascotPose.Celebrating, width = 240.dp, height = 160.dp, count = 3)
                                Spacer(Modifier.height(Space.l))
                                Title("Your backup is saved", "Keep them safe and private. You can see the words again in Settings → Account.", center = true)
                            }
                        }
                    }
                    Spacer(Modifier.height(Space.xl))
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.l).navigationBarsPadding()) {
                    when (stage) {
                        BackupStage.Intro -> {
                            if (state.loading) Box(Modifier.fillMaxWidth().padding(bottom = Space.m), contentAlignment = Alignment.Center) { HopLoader() }
                            PillButton("Show my words", vm::showWords, style = ButtonStyle.Ink, leading = HopIcons.Key, enabled = !state.loading, modifier = Modifier.fillMaxWidth().testTag("backup-show"))
                        }
                        BackupStage.Words -> PillButton(
                            "I've saved them",
                            vm::startCheck,
                            style = ButtonStyle.Accent,
                            enabled = state.revealed,
                            modifier = Modifier.fillMaxWidth().testTag("backup-next"),
                        )
                        BackupStage.Check -> {
                            PillButton(
                                "Check",
                                { if (vm.check()) haptics.tick() else haptics.reject() },
                                style = ButtonStyle.Accent,
                                enabled = state.answers.all { it.isNotBlank() },
                                modifier = Modifier.fillMaxWidth().testTag("backup-verify"),
                            )
                            Spacer(Modifier.height(Space.s))
                            PillButton("Show the words again", vm::lookAgain, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
                        }
                        BackupStage.Done -> PillButton("Done", nav::back, style = ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().testTag("backup-done"))
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(title: String, body: String, center: Boolean = false) {
    val c = HopTheme.colors
    val align = if (center) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page), horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(title, style = HopTheme.type.display, color = c.text, textAlign = align, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(Space.s))
        Text(body, style = HopTheme.type.bodyLarge, color = c.secondary, textAlign = align)
    }
}

@Composable
private fun WordField(label: String, value: String, wrong: Boolean, last: Boolean, onValue: (String) -> Unit, fieldTag: String, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .border(1.dp, if (wrong) c.danger else c.hairline, RoundedCornerShape(14.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = HopTheme.type.numeric, color = c.secondary, modifier = Modifier.width(72.dp))
        BasicTextField(
            value, onValue,
            singleLine = true,
            textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = if (last) ImeAction.Done else ImeAction.Next,
            ),
            modifier = Modifier.weight(1f).semantics { contentDescription = label }.testTag(fieldTag),
        )
    }
}
