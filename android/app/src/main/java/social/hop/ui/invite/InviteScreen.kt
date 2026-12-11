package social.hop.ui.invite

import social.hop.ui.mascot.Mascot
import social.hop.ui.mascot.MascotEyes
import social.hop.ui.mascot.MascotHead
import social.hop.ui.mascot.MascotMouth
import social.hop.ui.mascot.drawMascotHead
import social.hop.ui.mascot.MascotPose
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.zxing.client.android.Intents
import social.hop.util.rememberHaptics
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.InviteCodes
import social.hop.data.model.Profile
import social.hop.ui.onboarding.acceptedMessage
import social.hop.ui.LocalNavigator
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.shareText
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

data class InviteState(
    val code: String? = null,
    val error: String? = null,
    val input: String = "",
    val accepting: Boolean = false,
    val accepted: Profile? = null,
    val acceptError: String? = null,
    val myName: String? = null,
)

class InviteViewModel(private val container: AppContainer, createOwn: Boolean = true) : ViewModel() {
    private val _state = MutableStateFlow(InviteState())
    val state = _state.asStateFlow()

    init {
        // An invite that arrived from a link or a share: pre-fill it.
        container.pendingInvite.value?.let { code -> _state.update { it.copy(input = code) } }
        if (createOwn) {
            viewModelScope.launch {
                runCatching { container.invites.code() }
                    .onSuccess { c ->
                        val name = runCatching { container.backend.me().name }.getOrNull()
                        _state.update { it.copy(code = c, myName = name) }
                    }
                    .onFailure { e -> _state.update { it.copy(error = e.friendly()) } }
            }
        }
    }

    fun onInput(text: String) = _state.update { it.copy(input = InviteCodes.find(text) ?: text, acceptError = null) }

    fun accept(code: String = _state.value.input) {
        if (code.isBlank() || _state.value.accepting) return
        val normalized = InviteCodes.normalize(code)
        _state.update { it.copy(input = normalized, accepting = true, acceptError = null) }
        viewModelScope.launch {
            runCatching { container.backend.acceptInvite(normalized) }
                .onSuccess { p ->
                    container.pendingInvite.value = null
                    _state.update { it.copy(accepting = false, accepted = p, input = "") }
                    container.toast(acceptedMessage(p))
                }
                .onFailure { e -> _state.update { it.copy(accepting = false, acceptError = e.friendly()) } }
        }
    }

    fun consumeAccepted() = _state.update { it.copy(accepted = null) }
}

@Composable
fun InviteScreen() {
    val vm = hopViewModel { InviteViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val container = social.hop.ui.common.LocalAppContainer.current
    val c = HopTheme.colors

    LaunchedEffect(state.accepted) {
        state.accepted?.let { p ->
            vm.consumeAccepted()
            nav.back()
            nav.profile(p.feed)
        }
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("Invite", onBack = nav::back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.xl).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(Space.l))
            Mascot(MascotPose.Hugging, width = 180.dp, height = 112.dp)
            Spacer(Modifier.height(Space.s))
            Text("Bring a friend in", style = HopTheme.type.display, color = c.text, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.s))
            Text(
                "Hop has no sign-up server. Your friend installs Hop and scans this code, or you send them the invite. Your phones connect directly and you become friends.",
                style = HopTheme.type.callout,
                color = c.secondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xl))
            Box(
                Modifier
                    .fillMaxWidth(0.78f)
                    .aspectRatio(1f)
                    .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                val code = state.code
                when {
                    code != null -> QrCode(InviteQr.content(code), Modifier.fillMaxSize().testTag("invite-qr")) // growth: the link, so camera apps open Hop
                    state.error != null -> Text(state.error!!, style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
                    else -> HopLoader()
                }
            }
            state.code?.let { code ->
                Spacer(Modifier.height(Space.l))
                Text(
                    code,
                    style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                    color = c.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("invite-code"),
                )
                Spacer(Modifier.height(Space.l))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Copy", { copyText(context, InviteCodes.webLink(code), "Hop invite"); container.toast("Invite link copied. Send it to a friend.") }, style = ButtonStyle.Outline, leading = HopIcons.Copy, modifier = Modifier.weight(1f).testTag("invite-copy"))
                    PillButton("Share", { shareText(context, InviteCodes.shareMessage(code, state.myName)) }, style = ButtonStyle.Ink, leading = HopIcons.Share, modifier = Modifier.weight(1f).testTag("invite-share"))
                }
            }
            Spacer(Modifier.height(Space.xxl))
            Hairline()
            Spacer(Modifier.height(Space.xl))
            Text("Have an invite?", style = HopTheme.type.title, color = c.text, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(Space.m))
            AcceptInviteForm(
                input = state.input,
                onInput = vm::onInput,
                onAccept = vm::accept,
                accepting = state.accepting,
                error = state.acceptError,
            )
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

/** Paste or scan an invite code, then connect. Shared with onboarding. */
@Composable
fun AcceptInviteForm(
    input: String,
    onInput: (String) -> Unit,
    onAccept: (String) -> Unit,
    accepting: Boolean,
    error: String?,
    modifier: Modifier = Modifier,
) {
    val c = HopTheme.colors
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val haptics = rememberHaptics()
    // growth: camera permission is asked for here, so a refusal gets an explanation and a way out.
    var cameraDenied by remember { mutableStateOf(false) }
    val scan = rememberInviteScanner(
        onScanned = { scanned ->
            // Not a Hop code: still try it, so the core explains what's wrong with it.
            val code = InviteCodes.find(scanned)
            if (code == null) haptics.reject() else haptics.tick()
            onInput(code ?: scanned)
            onAccept(code ?: scanned)
        },
        onCameraDenied = { cameraDenied = it },
    )
    Column(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .border(1.dp, if (error != null) c.danger else c.hairline, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            if (input.isEmpty()) Text("hop1.…", style = HopTheme.type.body.copy(fontFamily = FontFamily.Monospace), color = c.tertiary)
            BasicTextField(
                value = input,
                onValueChange = onInput,
                textStyle = HopTheme.type.body.copy(fontFamily = FontFamily.Monospace, color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                maxLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("invite-input"),
            )
        }
        if (error != null) {
            Text(error, style = HopTheme.type.caption, color = c.danger, modifier = Modifier.padding(top = 6.dp).testTag("invite-error"))
        }
        if (cameraDenied) {
            CameraDeniedNote(onOpenSettings = { openAppSettings(context) })
        }
        Spacer(Modifier.height(Space.m))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
            PillButton("Scan", scan, style = ButtonStyle.Outline, leading = HopIcons.Scan, small = true, modifier = Modifier.testTag("invite-scan"))
            PillButton("Paste", {
                clipboard.getText()?.text?.let { onInput(InviteCodes.find(it) ?: it.trim()) }
            }, style = ButtonStyle.Outline, leading = HopIcons.Paste, small = true)
            Spacer(Modifier.weight(1f))
            if (accepting) HopLoader(width = 36.dp)
            PillButton("Connect", { onAccept(input) }, style = ButtonStyle.Accent, enabled = input.isNotBlank() && !accepting, small = true, modifier = Modifier.testTag("invite-connect"))
        }
    }
}

/**
 * The invite QR scanner with its camera permission: returns what to call to scan.
 * [onScanned] gets the raw text; [onCameraDenied] reports whether the camera was refused.
 */
@Composable
fun rememberInviteScanner(onScanned: (String) -> Unit, onCameraDenied: (Boolean) -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val scanned by androidx.compose.runtime.rememberUpdatedState(onScanned)
    val denied by androidx.compose.runtime.rememberUpdatedState(onCameraDenied)
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        if (result.contents == null && result.originalIntent?.hasExtra(Intents.Scan.MISSING_CAMERA_PERMISSION) == true) {
            denied(true)
        }
        result.contents?.let { scanned(it) }
    }
    fun launchScan() = scan.launch(
        ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Point at a friend's Hop invite code")
            .setBeepEnabled(false)
            .setOrientationLocked(true),
    )
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied(!granted)
        if (granted) launchScan()
    }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScan()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }
}

/** A QR code drawn with soft modules and rounded finder patterns, the Hop mark in the centre. */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val matrix = remember(text) { InviteQr.encode(text) }
    // QR codes must stay dark-on-light to scan reliably, so the plate is always paper.
    val ink = social.hop.ui.theme.Fixed.QrInk
    val paper = social.hop.ui.theme.Fixed.QrPaper
    Box(modifier.semantics { contentDescription = "Invite QR code" }, contentAlignment = Alignment.Center) {
        Canvas(
            Modifier
                .fillMaxSize()
                .background(paper, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            val n = matrix.width
            val cell = size.minDimension / n
            val logoCells = (n * 0.22f).toInt().let { if (it % 2 == n % 2) it else it + 1 }
            val logoStart = (n - logoCells) / 2
            fun inFinder(x: Int, y: Int) = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
            fun inLogo(x: Int, y: Int) = x in logoStart until logoStart + logoCells && y in logoStart until logoStart + logoCells
            for (y in 0 until n) for (x in 0 until n) {
                if (!matrix[x, y] || inFinder(x, y) || inLogo(x, y)) continue
                drawCircle(ink, cell * 0.43f, Offset((x + 0.5f) * cell, (y + 0.5f) * cell))
            }
            for ((fx, fy) in listOf(0 to 0, n - 7 to 0, 0 to n - 7)) {
                val o = Offset(fx * cell, fy * cell)
                drawRoundRect(ink, o + Offset(cell * 0.5f, cell * 0.5f), Size(cell * 6f, cell * 6f), CornerRadius(cell * 1.8f), style = Stroke(cell))
                drawRoundRect(ink, o + Offset(cell * 2f, cell * 2f), Size(cell * 3f, cell * 3f), CornerRadius(cell * 0.9f))
            }
        }
        QrMark(Modifier.size(44.dp))
    }
}

/**
 * The centre of the invite QR: the app icon's two friends, simplified, on a paper disc so
 * the code around it keeps its contrast. It sits on modules cleared for it (about 5% of
 * the code, well inside level H error correction); InviteQrScanTest decodes the result.
 */
@Composable
private fun QrMark(modifier: Modifier) {
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val outer = size.minDimension / 2
        drawCircle(social.hop.ui.theme.Fixed.QrPaper, outer, c)
        val disc = outer * 0.86f
        drawCircle(social.hop.ui.theme.Fixed.QrMarkDisc, disc, c)
        // As in the icon: heads 1.5 r apart, outer edges at 86% of the disc.
        val r = disc * 0.86f / 1.75f
        val left = Offset(c.x - 0.75f * r, c.y)
        val right = Offset(c.x + 0.75f * r, c.y)
        val ink = 0xFF141414
        drawMascotHead(left, r, MascotHead(0xFFF7F3EC, ink, MascotEyes.Dots, MascotMouth.Smile, lookX = -0.12f), simple = true)
        drawCircle(Color(ink), r * 1.12f, right)
        drawMascotHead(right, r, MascotHead(0xFFFF5B2E, ink, MascotEyes.Dots, MascotMouth.Smile, lookX = 0.06f), simple = true)
    }
}

// ---- growth: camera permission ----------------------------------------------

@Composable
internal fun CameraDeniedNote(onOpenSettings: () -> Unit) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = Space.s).testTag("invite-camera-denied")) {
        Text(
            "Hop needs the camera to scan a code. You can paste the invite instead, or allow the camera in Settings.",
            style = HopTheme.type.caption,
            color = c.secondary,
        )
        Text(
            "Open Settings",
            style = HopTheme.type.label,
            color = c.text,
            modifier = Modifier.clickable(onClick = onOpenSettings).padding(vertical = Space.xs),
        )
    }
}

internal fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
