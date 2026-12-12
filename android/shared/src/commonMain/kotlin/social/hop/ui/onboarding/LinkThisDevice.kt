package social.hop.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.LinkRequest
import social.hop.platform.LocalPlatformContext
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopLoader
import social.hop.ui.components.PillButton
import social.hop.ui.invite.QrCode
import social.hop.ui.invite.rememberInviteScanner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * multi-device (#126): "I already use Hop on another device". This device shows a code and the
 * device that already has the account scans it, so a computer with no camera needs nothing
 * typed. The six digits appear when that device dials, and the app restarts as a linked device
 * once it is approved. "Paste a code instead" keeps the other direction, where this device is
 * given the code its main device shows.
 */
data class LinkThisState(
    /** The code from the other device, for the direction where this one is given a code. */
    val code: String = "",
    /** The code this device shows to be scanned. */
    val request: LinkRequest? = null,
    val digits: String? = null,
    /** A link attempt from a pasted code is in flight. */
    val waiting: Boolean = false,
    /** The pasted-code path is on screen, and this device has stopped showing its own code. */
    val pasting: Boolean = false,
    val error: String? = null,
    /** null while the saved consent is being read. */
    val needsConsent: Boolean? = null,
)

class LinkThisViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(LinkThisState())
    val state = _state.asStateFlow()

    private var showing: Job? = null

    /** The wait to be scanned was stopped on purpose, so its error is not news. */
    private var stopping = false

    init {
        // Linking makes this an account device: the same agreement as a new account or a restore.
        viewModelScope.launch {
            val needed = Consent.needed(container.prefs.current().consentVersion)
            _state.update { it.copy(needsConsent = needed) }
            if (!needed) showCode()
        }
    }

    fun agree() {
        viewModelScope.launch {
            container.prefs.setConsent(Consent.VERSION, container.clock())
            _state.update { it.copy(needsConsent = false) }
            showCode()
        }
    }

    /**
     * Shows the code for the other device to scan, and waits to be dialed.
     *
     * One wait per code, for the whole of its life: the endpoint the core listens on lives as
     * long as the call, so waiting in shorter calls would rebind it every time round and a scan
     * that landed in a rebind would fail. The loop is the code running out, which is the one
     * thing that makes the picture on screen unscannable, and asking for the code again is what
     * mints the replacement.
     */
    private fun showCode() {
        if (showing != null) return
        showing = viewModelScope.launch {
            while (true) {
                val request = runCatching { container.backend.linkRequestCode() }.getOrElse { e ->
                    _state.update { it.copy(error = e.friendly()) }
                    return@launch
                }
                _state.update { it.copy(request = request, error = null) }
                val linked = runCatching {
                    container.backend.linkAwaiting(
                        name = social.hop.platform.thisDeviceName().take(40),
                        kind = social.hop.platform.thisDeviceKind,
                        waitMs = request.expiresMs - container.clock(),
                        config = container.session.config(),
                        onDialed = { _, digits -> _state.update { it.copy(digits = digits) } },
                    )
                }
                if (linked.isSuccess) {
                    container.prefs.setOnboardingDone(true)
                    social.hop.data.DeviceEvents.restartApp(container)
                    return@launch
                }
                if (stopping) return@launch
                // The wait ends with the code it was showing, so a code that is out of time is
                // one to replace rather than a fault to report. Anything else is a fault.
                if (container.clock() < request.expiresMs) {
                    _state.update { it.copy(digits = null, error = linked.exceptionOrNull()?.friendly()) }
                    return@launch
                }
                _state.update { it.copy(digits = null) }
            }
        }
    }

    /**
     * The other direction: this device is given the code its main device shows. It stops showing
     * its own, so only one link attempt is ever in flight.
     */
    fun pasteInstead() {
        stopShowing()
        _state.update { it.copy(pasting = true, request = null, digits = null, error = null) }
    }

    /**
     * Stops waiting to be scanned, in the core and not only here: the wait blocks until the core
     * comes back from it, holding the lock that opens a node, so until it does there is no
     * pasted code to link with, no new account to make and no going back. On the app's own scope
     * because this is also what leaving the screen does, which is when this one is going away.
     */
    private fun stopShowing() {
        if (showing == null) return
        stopping = true
        showing = null
        container.scope.launch { runCatching { container.backend.linkCancel() } }
    }

    protected override fun onCleared() = stopShowing()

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
    val container = LocalAppContainer.current
    val context = LocalPlatformContext.current
    val scan = rememberInviteScanner(
        prompt = "Point at the code on your other device",
        onScanned = { vm.onCode(it) },
    )
    when (s.needsConsent) {
        null -> return
        true -> {
            ConsentScreen(onAgree = vm::agree, onBack = onBack)
            return
        }
        false -> Unit
    }
    // A computer has no camera to scan with: it shows its code, or the code is pasted into it.
    val desktop = social.hop.ui.LocalRootFrame.current == social.hop.ui.RootFrame.Desktop
    Column(
        Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState())
            .padding(Space.page).testTag("link-this-device"),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Text("Use your account here", style = HopTheme.type.title, color = c.text)
        if (!s.pasting) {
            Text(
                "On the device you already use, open Hop → Settings → Devices → Link a device → " +
                    "Scan a code, then point it at this code.",
                style = HopTheme.type.callout,
                color = c.secondary,
            )
            val request = s.request
            if (request == null) {
                HopLoader(width = 36.dp)
            } else {
                Box(Modifier.fillMaxWidth().padding(vertical = Space.s), contentAlignment = Alignment.Center) {
                    QrCode(request.qr, "The code this device shows, as a QR code", Modifier.size(220.dp).testTag("link-request-qr"))
                }
                SelectionContainer {
                    Text(
                        request.code,
                        style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                        color = c.secondary,
                        modifier = Modifier.testTag("link-request-code"),
                    )
                }
                PillButton(
                    "Copy the code",
                    {
                        copyText(context, request.code)
                        container.toast("Copied")
                    },
                    style = ButtonStyle.Outline,
                    small = true,
                    modifier = Modifier.testTag("link-request-copy"),
                )
            }
        }
        if (s.digits != null) {
            Text("Check that your other device shows", style = HopTheme.type.callout, color = c.secondary)
            Text(s.digits!!.chunked(3).joinToString(" "), style = HopTheme.type.title, color = c.text, modifier = Modifier.testTag("link-this-digits"))
            HopLoader(width = 36.dp)
            Text("Approve this device there to finish.", style = HopTheme.type.callout, color = c.secondary)
        } else if (!s.pasting) {
            Text(
                "Waiting to be scanned. The code works for ten minutes, then this device shows a new one.",
                style = HopTheme.type.caption,
                color = c.tertiary,
            )
        } else if (s.waiting) {
            HopLoader(width = 36.dp)
            Text("Approve this device on your other device.", style = HopTheme.type.callout, color = c.secondary)
        }
        s.error?.let { Text(it, style = HopTheme.type.callout, color = c.danger) }
        if (!s.pasting) {
            PillButton(
                "Paste a code instead",
                vm::pasteInstead,
                style = ButtonStyle.Quiet,
                modifier = Modifier.fillMaxWidth().testTag("link-paste-instead"),
            )
        } else {
            Text(
                if (desktop) {
                    "On the device you already use, open Settings → Devices → Link a device → Show a code, then copy the code it shows and paste it below."
                } else {
                    "On the device you already use, open Settings → Devices → Link a device → Show a code. Scan the code it shows, or paste it below."
                },
                style = HopTheme.type.callout,
                color = c.secondary,
            )
            if (!desktop) PillButton("Scan code", scan, style = ButtonStyle.Outline, enabled = !s.waiting, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = s.code,
                onValueChange = vm::onCode,
                label = { Text("Code") },
                singleLine = true,
                enabled = !s.waiting,
                modifier = Modifier.fillMaxWidth().testTag("link-code-input"),
            )
            PillButton("Link", vm::link, style = ButtonStyle.Accent, enabled = s.code.isNotEmpty() && !s.waiting, modifier = Modifier.fillMaxWidth().testTag("link-this-go"))
        }
        PillButton("Back", onBack, style = ButtonStyle.Quiet, enabled = !s.waiting, modifier = Modifier.fillMaxWidth())
    }
}
