package social.hop.ui.settings

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.AccountWiper
import social.hop.data.AppDataWiper
import social.hop.data.HopBackend
import social.hop.data.model.BackupWords
import social.hop.ui.LocalNavigator
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/*
 * account: Settings → Account → Delete account. Three steps: what happens, the 24 backup words
 * (checked against this identity), and a typed "Delete". Then the core withdraws everything I
 * published, waits briefly for connected phones and pubs, and removes the identity; the app clears
 * its own files and restarts into onboarding.
 */

enum class DeleteStep { Explain, Words, Confirm, Deleting }

data class DeleteAccountState(
    val step: DeleteStep = DeleteStep.Explain,
    val words: String = "",
    val confirm: String = "",
    val checking: Boolean = false,
    val error: String? = null,
) {
    val wordCount: Int get() = BackupWords.count(words)
    val canCheckWords: Boolean get() = wordCount == BackupWords.COUNT && !checking
    val canDelete: Boolean get() = confirm.trim() == CONFIRM_WORD && step == DeleteStep.Confirm

    companion object {
        /** What the last step asks the person to type. */
        const val CONFIRM_WORD = "Delete"
    }
}

class DeleteAccountViewModel(
    private val backend: HopBackend,
    private val wiper: AccountWiper,
    /** How long the core waits for connected phones and pubs to take the deletions. */
    private val waitSecs: Int = WAIT_SECS,
) : ViewModel() {
    constructor(container: AppContainer) : this(
        container.backend,
        container.context?.let { AppDataWiper(it) } ?: AccountWiper { },
    )

    private val _state = MutableStateFlow(DeleteAccountState())
    val state: StateFlow<DeleteAccountState> = _state.asStateFlow()

    fun start() = _state.update { it.copy(step = DeleteStep.Words, error = null) }

    fun onWords(text: String) = _state.update { it.copy(words = text, error = null) }

    fun onConfirm(text: String) = _state.update { it.copy(confirm = text, error = null) }

    /** Checks the words against this identity; on a match moves to the final step. */
    fun checkWords() {
        val s = _state.value
        if (s.wordCount != BackupWords.COUNT) {
            _state.update { it.copy(error = "Enter all 24 words, in order.") }
            return
        }
        _state.update { it.copy(checking = true, error = null) }
        viewModelScope.launch {
            val ok = runCatching { backend.checkBackupWords(BackupWords.normalise(s.words)) }.getOrDefault(false)
            _state.update {
                if (ok) it.copy(checking = false, step = DeleteStep.Confirm, confirm = "")
                else it.copy(checking = false, error = "These aren't the backup words of this account. Check the order and spelling.")
            }
        }
    }

    /** One step back; false at the first step (the screen closes). */
    fun back(): Boolean {
        val s = _state.value
        val prev = when (s.step) {
            DeleteStep.Explain -> return false
            DeleteStep.Words -> DeleteStep.Explain
            DeleteStep.Confirm -> DeleteStep.Words
            DeleteStep.Deleting -> return true // can't stop now
        }
        _state.update { it.copy(step = prev, error = null, confirm = "") }
        return true
    }

    /** Deletes the account, then wipes the app and restarts it at onboarding. */
    fun delete() {
        val s = _state.value
        if (!s.canDelete) return
        _state.update { it.copy(step = DeleteStep.Deleting, error = null) }
        viewModelScope.launch {
            val result = runCatching { backend.deleteAccount(BackupWords.normalise(s.words), waitSecs) }
            result.onSuccess {
                _state.update { it.copy(words = "") }
                wiper.wipeAndRestart()
            }
            result.onFailure { e ->
                _state.update {
                    it.copy(step = DeleteStep.Confirm, error = e.message ?: "Your account wasn't deleted. Try again.")
                }
            }
        }
    }

    companion object {
        const val WAIT_SECS = 10
    }
}

/** `settingsDeleteAccount`. */
@Composable
fun DeleteAccountScreen() {
    val vm = hopViewModel { DeleteAccountViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val c = HopTheme.colors

    BackHandler { if (!vm.back()) nav.back() }

    // The words never appear in screenshots or the recents thumbnail.
    val typingWords = state.step == DeleteStep.Words
    DisposableEffect(typingWords) {
        val window = (context as? Activity)?.window
        if (typingWords && window != null) {
            social.hop.ui.common.PhotoShield.acquire(window)
            onDispose { social.hop.ui.common.PhotoShield.release(window) }
        } else {
            onDispose { }
        }
    }

    SettingsPage("Delete account", "delete-account") {
        when (state.step) {
            DeleteStep.Explain -> {
                SettingsHeader("What happens", first = true)
                SettingsFootnote(
                    "Hop has no server holding your account. Your account is a key on this phone, and your posts live on " +
                        "your friends' phones and the pubs you use. Deleting it does this:",
                )
                Bullets(
                    listOf(
                        "Every post, reply, quote and repost of yours is deleted, and your likes are taken back.",
                        "Your name, bio and photo are cleared.",
                        "You leave every friendship, so you are no one's friend any more.",
                        "Hop sends all of this to the phones and pubs it can reach, for a few seconds.",
                        "Then your key, your messages and everything else Hop keeps on this phone are erased, and Hop starts over.",
                    ),
                )
                SettingsWarningCard(
                    title = "Some copies may remain",
                    body = "Phones and pubs that are offline now get the deletions when they next sync with someone who has them. " +
                        "Ones that never sync again, and anything people saved or screenshotted, keep what they already have. " +
                        "Private and group messages you sent stay on the recipients' phones. This can't be undone: " +
                        "your backup words won't bring the account back.",
                    icon = HopIcons.Warning,
                    modifier = Modifier.testTag("delete-honest"),
                )
                Buttons {
                    PillButton("Continue", vm::start, style = ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().testTag("delete-continue"))
                    PillButton("Cancel", nav::back, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
                }
            }
            DeleteStep.Words -> {
                SettingsHeader("Your backup words", first = true)
                SettingsFootnote("Enter your 24 backup words to show this is your account. They are checked on this phone only.")
                Box(
                    Modifier
                        .padding(horizontal = Space.page, vertical = Space.s)
                        .fillMaxWidth()
                        .border(1.dp, if (state.error != null) c.danger else c.hairline, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                ) {
                    if (state.words.isEmpty()) Text("word word word …", style = HopTheme.type.body, color = c.tertiary)
                    BasicTextField(
                        state.words, vm::onWords,
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).semantics { contentDescription = "Backup words" }.testTag("delete-words-field"),
                    )
                }
                Text(
                    "${state.wordCount} of 24",
                    style = HopTheme.type.numeric,
                    color = if (state.wordCount == 24) c.text else c.secondary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Space.page),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                )
                state.error?.let { Error(it) }
                val activity = androidx.activity.compose.LocalActivity.current
                if (social.hop.ui.backup.WordsVault.available && activity != null) {
                    val scope = rememberCoroutineScope()
                    PillButton(
                        "Use my password manager",
                        { scope.launch { social.hop.ui.backup.WordsVault.load(activity)?.let(vm::onWords) } },
                        style = ButtonStyle.Outline,
                        small = true,
                        leading = HopIcons.Key,
                        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("delete-password-manager"),
                    )
                }
                Buttons {
                    if (state.checking) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { HopLoader() }
                    PillButton("Next", vm::checkWords, style = ButtonStyle.Ink, enabled = state.canCheckWords, modifier = Modifier.fillMaxWidth().testTag("delete-check-words"))
                    PillButton("Back", { vm.back() }, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
                }
            }
            DeleteStep.Confirm, DeleteStep.Deleting -> {
                val deleting = state.step == DeleteStep.Deleting
                SettingsHeader("Last step", first = true)
                SettingsFootnote("Type ${DeleteAccountState.CONFIRM_WORD} to delete your account from Hop. This can't be undone.")
                Box(
                    Modifier
                        .padding(horizontal = Space.page, vertical = Space.s)
                        .fillMaxWidth()
                        .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    if (state.confirm.isEmpty()) Text(DeleteAccountState.CONFIRM_WORD, style = HopTheme.type.body, color = c.tertiary)
                    BasicTextField(
                        state.confirm, vm::onConfirm,
                        enabled = !deleting,
                        singleLine = true,
                        textStyle = HopTheme.type.body.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Type Delete to confirm" }.testTag("delete-confirm-field"),
                    )
                }
                state.error?.let { Error(it) }
                if (deleting) {
                    SettingsFootnote("Deleting your posts and telling the phones and pubs Hop can reach. This takes a few seconds.")
                }
                Buttons {
                    if (deleting) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { HopLoader() }
                    PillButton(
                        "Delete my account",
                        vm::delete,
                        style = ButtonStyle.Accent,
                        enabled = state.canDelete && !deleting,
                        modifier = Modifier.fillMaxWidth().testTag("delete-account-button"),
                    )
                    if (!deleting) PillButton("Back", { vm.back() }, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun Bullets(items: List<String>) {
    val c = HopTheme.colors
    Column(Modifier.padding(horizontal = Space.page, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        items.forEach { t ->
            Row {
                Text("·", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(end = Space.s))
                Text(t, style = HopTheme.type.callout, color = c.text)
            }
        }
    }
}

@Composable
private fun Error(text: String) {
    Text(
        text,
        style = HopTheme.type.callout,
        color = HopTheme.colors.danger,
        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.xs).testTag("delete-error"),
    )
}

@Composable
private fun Buttons(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Space.page).padding(top = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        content()
    }
    Spacer(Modifier.height(Space.s))
}
