package social.hop.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.DeviceInfo
import social.hop.data.DeviceKind
import social.hop.data.HopBackend
import social.hop.data.LinkHistory
import social.hop.data.PendingRequest
import social.hop.data.SessionChoice
import social.hop.data.model.HopEvent
import social.hop.platform.LocalPlatformContext
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopLoader
import social.hop.ui.components.PillButton
import social.hop.ui.invite.CameraDeniedNote
import social.hop.ui.invite.QrCode
import social.hop.ui.invite.openAppSettings
import social.hop.ui.invite.rememberInviteScanner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/**
 * multi-device (#126): Settings → Account → Devices. On the main device: the devices of the
 * account, "Link a device" (QR and code, then approve with matching digits, history and how
 * long it stays signed in), sign a device out, change its session, make it the main device.
 * On a linked device: this device's session, what waits for the main device, sign out.
 */
data class LinkAsk(val device: String, val name: String, val kind: Int, val digits: String)

/**
 * Which part of "Link a device" is on screen. Both directions end in the same approval, so
 * anything but [NONE] means a link is in flight and its sheet belongs on screen.
 */
enum class LinkStep { NONE, CHOOSE, SHOW, SCAN }

data class DevicesState(
    val linked: Boolean = false,
    val devices: List<DeviceInfo> = emptyList(),
    val pending: List<PendingRequest> = emptyList(),
    /** linked: ms until this device signs itself out. */
    val sessionLeftMs: Long? = null,
    /** main: which part of "Link a device" is on screen. */
    val step: LinkStep = LinkStep.NONE,
    /** main: the code on offer, while showing one. */
    val code: String? = null,
    /** main: the code read off the new device, while scanning one. */
    val scanned: String = "",
    val cameraDenied: Boolean = false,
    val ask: LinkAsk? = null,
    val history: Int = LinkHistory.DAYS_90,
    val session: SessionChoice = SessionChoice.FOREVER,
    val busy: Boolean = false,
    val error: String? = null,
)

class DevicesViewModel(private val backend: HopBackend, private val toast: (String) -> Unit = {}) : ViewModel() {
    constructor(container: AppContainer) : this(container.backend, container::toast)

    private val _state = MutableStateFlow(DevicesState())
    val state = _state.asStateFlow()

    init {
        refresh()
        viewModelScope.launch {
            backend.events.collect { e ->
                when (e) {
                    // Whichever way round the link started: a scan has no code of its own.
                    is HopEvent.DeviceLinkRequest -> if (_state.value.step != LinkStep.NONE) {
                        _state.update { it.copy(ask = LinkAsk(e.device, e.name, e.kind, e.confirmCode)) }
                    }
                    HopEvent.DevicesChanged, HopEvent.DeviceRequestsChanged, HopEvent.StatusChanged -> refresh()
                    else -> Unit
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val linked = runCatching { backend.isLinkedDevice() }.getOrDefault(false)
            val devices = runCatching { backend.devices() }.getOrDefault(emptyList())
            val pending = if (linked) runCatching { backend.pendingRequests() }.getOrDefault(emptyList()) else emptyList()
            val left = if (linked) runCatching { backend.sessionLeftMs() }.getOrNull() else null
            _state.update { it.copy(linked = linked, devices = devices, pending = pending, sessionLeftMs = left) }
        }
    }

    private fun run(what: suspend () -> Unit) {
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val r = runCatching { what() }
            _state.update { it.copy(busy = false, error = r.exceptionOrNull()?.friendly()) }
            refresh()
        }
    }

    /**
     * Offers both directions: scan the new device's code, or show one for it to read. Every
     * path to an approval sheet starts here, so a link starts from a blank sheet and keeps
     * only what we know about the account. The choices come back to the defaults [DevicesState]
     * declares, because a timer the user picked for a shared computer is not a timer they
     * picked for the next device they link.
     */
    fun startLink() = _state.update {
        DevicesState(
            linked = it.linked,
            devices = it.devices,
            pending = it.pending,
            sessionLeftMs = it.sessionLeftMs,
            step = LinkStep.CHOOSE,
        )
    }

    /** Shows a code for a new device to scan or type. */
    fun showCode() {
        _state.update { it.copy(step = LinkStep.SHOW, scanned = "", ask = null) }
        run {
            val code = backend.linkCode()
            _state.update { it.copy(code = code) }
        }
    }

    /** Reads the code a new device is showing. */
    fun startScan() = _state.update { it.copy(step = LinkStep.SCAN, code = null, ask = null, error = null) }

    fun onScanned(text: String) = _state.update { it.copy(scanned = text.trim(), error = null) }

    fun cameraDenied(denied: Boolean) = _state.update { it.copy(cameraDenied = denied) }

    /** Links the device whose code was scanned or pasted: its approval sheet follows. */
    fun linkScanned() {
        val code = _state.value.scanned
        if (code.isBlank() || _state.value.busy) return
        run { backend.linkScan(code) }
    }

    fun stopLink() {
        val ask = _state.value.ask
        _state.update { it.copy(step = LinkStep.NONE, code = null, scanned = "", cameraDenied = false, ask = null) }
        if (ask != null) viewModelScope.launch { runCatching { backend.linkDeny(ask.device) } }
    }

    fun setHistory(h: Int) = _state.update { it.copy(history = h) }
    fun setSession(s: SessionChoice) = _state.update { it.copy(session = s) }

    fun approve() {
        val s = _state.value
        val ask = s.ask ?: return
        run {
            backend.linkApprove(ask.device, s.history, s.session)
            _state.update { it.copy(step = LinkStep.NONE, code = null, scanned = "", ask = null) }
            toast("${ask.name} is linked.")
        }
    }

    fun deny() = stopLink()

    fun revoke(d: DeviceInfo) = run {
        backend.deviceRevoke(d.id)
        toast("${d.name} is signed out.")
    }

    fun changeSession(d: DeviceInfo, s: SessionChoice) = run { backend.deviceSession(d.id, s) }

    fun makeMain(d: DeviceInfo) = run { backend.handoverStart(d.id) }

    fun signOut() = run { backend.signOutDevice() }

    fun retry(r: PendingRequest) = run { backend.retryRequest(r.id) }
    fun discard(r: PendingRequest) = run { backend.discardRequest(r.id) }
}

/** "Expires in 3 days" and friends. */
internal fun timeLeft(ms: Long): String {
    val h = ms / 3_600_000
    return when {
        ms <= 0 -> "Signing out"
        h < 1 -> "Less than an hour left"
        h < 48 -> "$h hours left"
        else -> "${h / 24} days left"
    }
}

@Composable
fun DevicesScreen() {
    val vm = hopViewModel { DevicesViewModel(it) }
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    SettingsPage("Devices", "devices") {
        val now = System.currentTimeMillis()
        if (s.error != null) SettingsWarningCard("Something went wrong", s.error!!, Modifier.padding(horizontal = Space.page, vertical = Space.s))
        if (s.step != LinkStep.NONE) {
            LinkPanel(s, vm)
            return@SettingsPage
        }
        SettingsHeader(if (s.linked) "This account" else "Your devices", first = true)
        s.devices.forEach { d ->
            val detail = buildList {
                add(if (d.isMain) "Main device" else DeviceKind.label(d.kind))
                if (d.thisDevice) add("this device")
                d.session?.let { add(it.label) }
                d.endsMs?.let { add(timeLeft(it - now)) }
            }.joinToString(" · ")
            SettingsNavRow(d.name, detail, tag = "device-${d.id.take(8)}") { }
            if (!s.linked && !d.isMain) {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Sign out", { vm.revoke(d) }, style = ButtonStyle.Outline, small = true, enabled = !s.busy, modifier = Modifier.testTag("device-revoke"))
                    PillButton("Make main", { vm.makeMain(d) }, style = ButtonStyle.Outline, small = true, enabled = !s.busy, modifier = Modifier.testTag("device-make-main"))
                    val next = SessionChoice.OPTIONS[(SessionChoice.OPTIONS.indexOf(d.session).coerceAtLeast(0) + 1) % SessionChoice.OPTIONS.size]
                    PillButton(next.label, { vm.changeSession(d, next) }, style = ButtonStyle.Outline, small = true, enabled = !s.busy)
                }
            }
        }
        if (!s.linked) {
            val left = 4 - s.devices.count { !it.isMain }
            SettingsFootnote(
                if (left > 0) {
                    "Use your account on up to $left more device${if (left == 1) "" else "s"}: a computer, a tablet or another phone. This device keeps your account key."
                } else {
                    "You've linked 4 devices, the most there can be. Sign one out to link another."
                },
            )
            PillButton(
                "Link a device",
                vm::startLink,
                style = ButtonStyle.Accent,
                enabled = !s.busy && s.devices.count { !it.isMain } < 4,
                modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("link-device"),
            )
        } else {
            SettingsHeader("This device")
            SettingsFootnote(
                s.sessionLeftMs?.let { "Stays signed in: ${timeLeft(it)}." } ?: "Stays signed in until you sign out.",
            )
            if (s.pending.isNotEmpty()) {
                SettingsHeader("Waiting for your main device")
                s.pending.forEach { r ->
                    SettingsNavRow(r.summary, r.reason ?: if (r.failed) "Failed" else "Sends when your main device is online", tag = "pending-${r.id.take(6)}") {}
                    if (r.failed) {
                        Row(Modifier.padding(horizontal = Space.page), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            PillButton("Retry", { vm.retry(r) }, style = ButtonStyle.Outline, small = true)
                            PillButton("Discard", { vm.discard(r) }, style = ButtonStyle.Outline, small = true)
                        }
                    }
                }
            }
            SettingsDestructiveRow("Sign out of this device", "Erases Hop from this device. Your account stays on your main device.", tag = "device-sign-out") { vm.signOut() }
        }
    }
}

/**
 * Everything "Link a device" shows: the choice of direction, then the code this device offers
 * or the one it reads off the new device, then the one approval sheet both directions end in.
 */
@Composable
private fun LinkPanel(s: DevicesState, vm: DevicesViewModel) {
    if (s.ask != null) {
        ApprovalSheet(s.ask, s, vm)
        return
    }
    // A computer has no camera: it can still be given the code the new device shows.
    val desktop = social.hop.ui.LocalRootFrame.current == social.hop.ui.RootFrame.Desktop
    val haptics = rememberHaptics()
    val scan = rememberInviteScanner(
        prompt = "Point at the code on the new device",
        onScanned = { text ->
            haptics.tick()
            vm.onScanned(text)
            vm.linkScanned()
        },
        onCameraDenied = vm::cameraDenied,
    )
    when (s.step) {
        LinkStep.CHOOSE -> {
            SettingsHeader("Link a device", first = true)
            SettingsFootnote(
                "On the new device, open Hop and choose \"I already use Hop on another device\". " +
                    "It shows a code for you to scan. If it can't show one, show it a code instead.",
            )
            Column(Modifier.padding(Space.page), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Scan a code", { vm.startScan(); if (!desktop) scan() }, style = ButtonStyle.Accent, enabled = !s.busy, modifier = Modifier.fillMaxWidth().testTag("link-scan"))
                PillButton("Show a code", vm::showCode, style = ButtonStyle.Outline, enabled = !s.busy, modifier = Modifier.fillMaxWidth().testTag("link-show-code"))
                PillButton("Cancel", vm::stopLink, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
            }
        }
        LinkStep.SCAN -> ScanPanel(s, vm, desktop, scan)
        else -> ShowCodePanel(s, vm)
    }
}

/** Reading the code the new device shows: the camera, or the code pasted in. */
@Composable
private fun ScanPanel(s: DevicesState, vm: DevicesViewModel, desktop: Boolean, scan: () -> Unit) {
    val context = LocalPlatformContext.current
    SettingsHeader("Scan a code", first = true)
    SettingsFootnote(
        if (desktop) {
            "Copy the code from the new device and paste it here. Codes work for 10 minutes."
        } else {
            "Point your camera at the code on the new device, or paste the code here. Codes work for 10 minutes."
        },
    )
    Column(Modifier.padding(Space.page), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        if (!desktop) PillButton("Open the camera", scan, style = ButtonStyle.Outline, enabled = !s.busy, modifier = Modifier.fillMaxWidth())
        if (s.cameraDenied) CameraDeniedNote(onOpenSettings = { openAppSettings(context) })
        OutlinedTextField(
            value = s.scanned,
            onValueChange = vm::onScanned,
            label = { Text("Code") },
            singleLine = true,
            enabled = !s.busy,
            modifier = Modifier.fillMaxWidth().testTag("link-scan-input"),
        )
        if (s.busy) HopLoader(width = 36.dp)
        PillButton("Link this device", vm::linkScanned, style = ButtonStyle.Accent, enabled = s.scanned.isNotBlank() && !s.busy, modifier = Modifier.fillMaxWidth().testTag("link-scan-go"))
        PillButton("Cancel", vm::stopLink, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
    }
}

/** The code this device offers, for a new device that would rather read than be read. */
@Composable
private fun ShowCodePanel(s: DevicesState, vm: DevicesViewModel) {
    val c = HopTheme.colors
    SettingsHeader("Show a code", first = true)
    SettingsFootnote("On the new device, open Hop, choose \"I already use Hop\", then \"Paste a code instead\", and scan this code or type it in. It works for 10 minutes.")
    if (s.code == null) {
        // No code and nothing in flight means minting it failed: the card above says why.
        if (s.busy) Box(Modifier.fillMaxWidth().padding(Space.l), contentAlignment = Alignment.Center) { HopLoader(width = 36.dp) }
    } else {
        Box(Modifier.fillMaxWidth().padding(Space.l), contentAlignment = Alignment.Center) {
            QrCode(s.code, "This account's link code, as a QR code", Modifier.size(220.dp).testTag("link-qr"))
        }
        SelectionContainer {
            Text(
                s.code,
                style = HopTheme.type.callout.copy(fontFamily = FontFamily.Monospace),
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page).testTag("link-code"),
            )
        }
    }
    PillButton("Cancel", vm::stopLink, style = ButtonStyle.Outline, modifier = Modifier.padding(Space.page))
}

/** The digits, the history, how long it stays signed in: one sheet, whichever way round. */
@Composable
private fun ApprovalSheet(ask: LinkAsk, s: DevicesState, vm: DevicesViewModel) {
    val c = HopTheme.colors
    SettingsHeader("Approve ${ask.name}?", first = true)
    SettingsFootnote("Check that the new device shows these digits. If they differ, decline.")
    Text(
        ask.digits.chunked(3).joinToString(" "),
        style = HopTheme.type.title,
        color = c.text,
        modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m).testTag("link-digits"),
    )
    SettingsHeader("Chat history")
    listOf(LinkHistory.DAYS_90 to "Last 3 months", LinkHistory.ALL to "Everything", LinkHistory.NONE to "None").forEach { (h, label) ->
        SettingsChoiceRow(label, null, s.history == h, tag = "link-history-$h") { vm.setHistory(h) }
    }
    SettingsHeader("Stay signed in")
    SessionChoice.OPTIONS.forEach { o ->
        SettingsChoiceRow(o.label, if (o.signOutOnClose) "Signs out whenever Hop closes on it" else null, s.session == o, tag = "link-session-${o.label}") { vm.setSession(o) }
    }
    Column(Modifier.padding(Space.page), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        PillButton("Approve", vm::approve, style = ButtonStyle.Accent, enabled = !s.busy, modifier = Modifier.fillMaxWidth().testTag("link-approve"))
        PillButton("Decline", vm::deny, style = ButtonStyle.Outline, enabled = !s.busy, modifier = Modifier.fillMaxWidth().testTag("link-decline"))
    }
}
