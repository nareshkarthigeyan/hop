package social.hop.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.DeviceKind
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopLoader
import social.hop.ui.components.PillButton
import social.hop.ui.invite.rememberInviteScanner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * multi-device (#126): "I already use Hop on another device". The person scans (or pastes) the
 * code from Settings → Devices on their main device, checks the six digits match, and waits
 * for the main device to approve. Then the app restarts as a linked device.
 */
data class LinkThisState(
    val code: String = "",
    val digits: String? = null,
    val waiting: Boolean = false,
    val error: String? = null,
    /** null while the saved consent is being read. */
    val needsConsent: Boolean? = null,
)

class LinkThisViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(LinkThisState())
    val state = _state.asStateFlow()

    init {
        // Linking makes this an account device: the same agreement as a new account or a restore.
        viewModelScope.launch {
            val needed = Consent.needed(container.prefs.current().consentVersion)
            _state.update { it.copy(needsConsent = needed) }
        }
    }

    fun agree() {
        viewModelScope.launch {
            container.prefs.setConsent(Consent.VERSION, container.clock())
            _state.update { it.copy(needsConsent = false) }
        }
    }

    fun onCode(text: String) = _state.update { it.copy(code = text.trim(), digits = null, error = null) }

    /** Shows the digits, then waits for approval. */
    fun link() {
        val code = _state.value.code
        if (code.isEmpty() || _state.value.waiting) return
        _state.update { it.copy(waiting = true, error = null) }
        viewModelScope.launch {
            val r = runCatching {
                val preview = container.backend.linkPrepare(code)
                _state.update { it.copy(digits = preview.confirmCode) }
                val name = social.hop.platform.thisDeviceName().take(40)
                container.backend.linkThisDevice(code, name, social.hop.platform.thisDeviceKind, container.session.config())
                container.prefs.setOnboardingDone(true)
            }
            r.onSuccess { social.hop.data.DeviceEvents.restartApp(container) }
            r.onFailure { e -> _state.update { it.copy(waiting = false, error = e.friendly()) } }
        }
    }
}

@Composable
fun LinkThisDeviceScreen(onBack: () -> Unit) {
    val vm = hopViewModel { LinkThisViewModel(it) }
    val s by vm.state.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    val scan = rememberInviteScanner(onScanned = { vm.onCode(it) })
    when (s.needsConsent) {
        null -> return
        true -> {
            ConsentScreen(onAgree = vm::agree, onBack = onBack)
            return
        }
        false -> Unit
    }
    Column(
        Modifier.fillMaxSize().background(c.background).padding(Space.page).testTag("link-this-device"),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Text("Use your account here", style = HopTheme.type.title, color = c.text)
        Text(
            if (social.hop.ui.LocalRootFrame.current == social.hop.ui.RootFrame.Desktop) {
                "On the device you already use, open Settings → Devices → Link a device, then copy the code it shows and paste it below."
            } else {
                "On the device you already use, open Settings → Devices → Link a device. Scan the code it shows, or paste it below."
            },
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        // A computer has no camera to scan with: the code is pasted.
        val desktop = social.hop.ui.LocalRootFrame.current == social.hop.ui.RootFrame.Desktop
        if (!desktop) PillButton("Scan code", scan, style = ButtonStyle.Outline, enabled = !s.waiting, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = s.code,
            onValueChange = vm::onCode,
            label = { Text("Code") },
            singleLine = true,
            enabled = !s.waiting,
            modifier = Modifier.fillMaxWidth().testTag("link-code-input"),
        )
        s.digits?.let {
            Text("Check that your other device shows", style = HopTheme.type.callout, color = c.secondary)
            Text(it.chunked(3).joinToString(" "), style = HopTheme.type.title, color = c.text, modifier = Modifier.testTag("link-this-digits"))
        }
        if (s.waiting) {
            HopLoader(width = 36.dp)
            Text("Approve this device on your other device.", style = HopTheme.type.callout, color = c.secondary)
        }
        s.error?.let { Text(it, style = HopTheme.type.callout, color = c.danger) }
        PillButton("Link", vm::link, style = ButtonStyle.Accent, enabled = s.code.isNotEmpty() && !s.waiting, modifier = Modifier.fillMaxWidth().testTag("link-this-go"))
        PillButton("Back", onBack, style = ButtonStyle.Quiet, enabled = !s.waiting, modifier = Modifier.fillMaxWidth())
    }
}
