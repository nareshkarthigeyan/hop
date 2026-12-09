package social.hop.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.InviteCodes
import social.hop.data.model.Profile
import social.hop.ui.Routes
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopLoader
import social.hop.ui.components.HopMark
import social.hop.ui.components.PillButton
import social.hop.ui.invite.AcceptInviteForm
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

enum class OnboardingStep { Welcome, Restore, Reveal, MakeItYours, Guidelines, Invite }

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.Welcome,
    val me: Profile? = null,
    val restored: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val words: String = "",
    val invite: String = "",
    val inviteError: String? = null,
    val inviter: Profile? = null,
    /** True when the invite field was filled from a link, a share or the clipboard. */
    val invitePrefilled: Boolean = false,
    val done: Boolean = false,
    /** Where to go after Home once onboarding is done (e.g. the invite screen). */
    val then: String? = null,
) {
    val wordCount: Int get() = words.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
}

class OnboardingViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingState())
    val state = _state.asStateFlow()
    val isDemo = container.isDemo

    init {
        // An invite that arrived by link or share before (or during) onboarding.
        viewModelScope.launch {
            container.pendingInvite.collect { code ->
                if (code != null && _state.value.invite.isBlank()) {
                    _state.update { it.copy(invite = code, invitePrefilled = true, inviteError = null) }
                }
            }
        }
    }

    fun go(step: OnboardingStep) = _state.update { it.copy(step = step, error = null) }

    /** Networking starts as soon as there is an identity; it needs no connection to succeed. */
    private fun startNode() {
        container.scope.launch { runCatching { container.backend.start() } }
    }

    fun create() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { container.session.create() }
                .onSuccess { me ->
                    startNode()
                    _state.update { it.copy(busy = false, me = me, step = OnboardingStep.Reveal) }
                }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    /** Offers an invite the user copied (e.g. from a chat) without making them find the Paste button. */
    fun offerClipboard(text: String?) {
        val code = InviteCodes.find(text) ?: return
        if (_state.value.invite.isBlank()) _state.update { it.copy(invite = code, invitePrefilled = true, inviteError = null) }
    }

    fun onWords(text: String) = _state.update { it.copy(words = text, error = null) }

    fun restore() {
        val s = _state.value
        if (s.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { container.session.restore(s.words) }
                .onSuccess { me ->
                    startNode()
                    _state.update { it.copy(busy = false, me = me, restored = true, step = OnboardingStep.Reveal) }
                }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    fun onInvite(text: String) = _state.update { it.copy(invite = InviteCodes.find(text) ?: text, inviteError = null, invitePrefilled = false) }

    fun accept(code: String) {
        if (_state.value.busy || code.isBlank()) return
        val normalized = InviteCodes.normalize(code)
        _state.update { it.copy(busy = true, inviteError = null, invite = normalized) }
        viewModelScope.launch {
            runCatching { container.backend.acceptInvite(normalized) }
                .onSuccess { p ->
                    container.pendingInvite.value = null
                    container.toast(acceptedMessage(p))
                    _state.update { it.copy(busy = false, inviter = p) }
                    finish()
                }
                .onFailure { e -> _state.update { it.copy(busy = false, inviteError = e.friendly()) } }
        }
    }

    fun demoInvite(): String = "hop1.demo" + "abcdefghijklmnopqrstuvwxyz234567".take(40)

    fun finish(then: String? = null) {
        viewModelScope.launch {
            container.prefs.setOnboardingDone(true)
            runCatching { container.backend.start() }
            _state.update { it.copy(done = true, then = then) }
        }
    }
}

/** What to say after accepting: both follow each other only once the inviter's phone has answered. */
fun acceptedMessage(p: Profile): String =
    if (p.followsMe) "You and ${p.name} now follow each other"
    else "You follow ${p.name}. They'll follow you back as soon as your phones connect."


@Composable
fun OnboardingScreen() {
    val vm = hopViewModel { OnboardingViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    LaunchedEffect(state.done) {
        if (state.done) {
            nav.toMain()
            state.then?.let { nav.go(it) }
        }
    }

    Box(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
        AnimatedContent(
            targetState = state.step,
            transitionSpec = {
                (slideInHorizontally { it / 6 } + fadeIn(tween(220))) togetherWith (slideOutHorizontally { -it / 6 } + fadeOut(tween(160)))
            },
            label = "onboarding",
        ) { step ->
            when (step) {
                OnboardingStep.Welcome -> Welcome(state, onCreate = vm::create, onRestore = { vm.go(OnboardingStep.Restore) })
                OnboardingStep.Restore -> Restore(state, vm::onWords, vm::restore, onBack = { vm.go(OnboardingStep.Welcome) })
                // A new account picks a photo and name next; a restored one already has them.
                OnboardingStep.Reveal -> Reveal(state.me!!, restored = state.restored, onContinue = {
                    vm.go(if (state.restored) OnboardingStep.Guidelines else OnboardingStep.MakeItYours)
                })
                OnboardingStep.MakeItYours -> MakeItYours(onDone = { vm.go(OnboardingStep.Guidelines) })
                OnboardingStep.Guidelines -> Guidelines(
                    onDone = { if (state.restored) vm.finish() else vm.go(OnboardingStep.Invite) },
                    seed = state.me?.feed.orEmpty(),
                )
                OnboardingStep.Invite -> InviteStep(state, vm)
            }
        }
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit, bottom: @Composable ColumnScope.() -> Unit, centered: Boolean = false) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = if (centered) Alignment.Center else Alignment.TopStart) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.xl)) { content() }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.l)) { bottom() }
    }
}

@Composable
private fun Welcome(state: OnboardingState, onCreate: () -> Unit, onRestore: () -> Unit) {
    val c = HopTheme.colors
    Page(
        content = {
            Spacer(Modifier.height(56.dp))
            HopMark(size = 40.dp)
            Spacer(Modifier.height(56.dp))
            WelcomeFigure()
            Spacer(Modifier.height(48.dp))
            Text("Social, without\nthe servers.", style = HopTheme.type.display.copy(fontSize = androidx.compose.ui.unit.TextUnit(34f, androidx.compose.ui.unit.TextUnitType.Sp), lineHeight = androidx.compose.ui.unit.TextUnit(40f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.text)
            Spacer(Modifier.height(Space.l))
            Text(
                "Your posts travel from your phone to your friends' phones, and on to theirs. Nothing sits in a data centre in between.",
                style = HopTheme.type.bodyLarge,
                color = c.secondary,
            )
            if (state.error != null) {
                Spacer(Modifier.height(Space.xl))
                Text(state.error, style = HopTheme.type.callout, color = c.danger)
            }
        },
        bottom = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.busy) HopLoader(Modifier.padding(bottom = 12.dp))
            }
            PillButton("Create my identity", onCreate, style = ButtonStyle.Accent, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("create-identity"))
            Spacer(Modifier.height(Space.s))
            PillButton("I have backup words", onRestore, style = ButtonStyle.Quiet, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("restore-identity"))
        },
    )
}

@Composable
private fun Restore(state: OnboardingState, onWords: (String) -> Unit, onRestore: () -> Unit, onBack: () -> Unit) {
    val c = HopTheme.colors
    Page(
        content = {
            Spacer(Modifier.height(48.dp))
            Text("Restore your identity", style = HopTheme.type.display, color = c.text)
            Spacer(Modifier.height(Space.s))
            Text("Enter your 24 backup words in order, separated by spaces. Your posts come back as friends' phones sync with yours.", style = HopTheme.type.callout, color = c.secondary)
            Spacer(Modifier.height(Space.xl))
            Box(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, if (state.error != null) c.danger else c.hairline, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                if (state.words.isEmpty()) Text("word word word …", style = HopTheme.type.body, color = c.tertiary)
                BasicTextField(
                    state.words, onWords,
                    textStyle = HopTheme.type.body.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).testTag("words-field"),
                )
            }
            Spacer(Modifier.height(Space.s))
            Text(
                "${state.wordCount} of 24",
                style = HopTheme.type.numeric,
                color = if (state.wordCount == 24) c.text else c.secondary,
                modifier = Modifier.align(Alignment.End),
            )
            if (state.error != null) {
                Spacer(Modifier.height(Space.s))
                Text(state.error, style = HopTheme.type.callout, color = c.danger)
            }
        },
        bottom = {
            PillButton("Restore", onRestore, style = ButtonStyle.Accent, enabled = state.wordCount == 24 && !state.busy, modifier = Modifier.fillMaxWidth().testTag("restore-button"))
            Spacer(Modifier.height(Space.s))
            PillButton("Back", onBack, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
        },
    )
}

/** Your avatar assembles from its pieces while your generated name types itself in. */
@Composable
private fun Reveal(me: Profile, restored: Boolean, onContinue: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val assemble = remember { Animatable(if (reduced) 1f else 0f) }
    var typed by remember { mutableIntStateOf(if (reduced) me.generatedName.length else 0) }
    val rest = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(me.feed) {
        if (reduced) return@LaunchedEffect
        launch { assemble.animateTo(1f, tween(1300, easing = FastOutSlowInEasing)) }
        delay(350)
        for (i in 1..me.generatedName.length) {
            typed = i
            delay(55)
        }
        rest.animateTo(1f, tween(400))
    }
    Page(
        content = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(me, 128.dp, assemble = assemble.value, modifier = Modifier.testTag("reveal-avatar"))
                Spacer(Modifier.height(Space.xl))
                Text(
                    me.generatedName.take(typed) + if (typed < me.generatedName.length) " |" else "",
                    style = HopTheme.type.display,
                    color = c.text,
                    modifier = Modifier.testTag("reveal-name"),
                )
                Spacer(Modifier.height(Space.xs))
                Text("@${me.handle}", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.graphicsLayer { alpha = rest.value })
                Spacer(Modifier.height(Space.xxl))
                Text(
                    if (restored) "Welcome back. Your identity is this key, and it's on this phone again."
                    else "This is you: a key that lives only on this phone. No email, no password, no account to lose to anyone else.",
                    style = HopTheme.type.bodyLarge,
                    color = c.secondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer { alpha = rest.value; translationY = (1f - rest.value) * 12f },
                )
            }
        },
        bottom = {
            PillButton("Continue", onContinue, style = ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = 0.4f + 0.6f * rest.value }.testTag("reveal-continue"))
        },
        centered = true,
    )
}

@Composable
private fun InviteStep(state: OnboardingState, vm: OnboardingViewModel) {
    val c = HopTheme.colors
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { vm.offerClipboard(runCatching { clipboard.getText()?.text }.getOrNull()) }
    Page(
        content = {
            Spacer(Modifier.height(48.dp))
            Text("Connect with a friend", style = HopTheme.type.display, color = c.text)
            Spacer(Modifier.height(Space.s))
            Text(
                "Got an invite from a friend? Paste it or scan their QR code. You'll follow each other, and their friends become your network.",
                style = HopTheme.type.callout,
                color = c.secondary,
            )
            if (state.invitePrefilled) {
                Spacer(Modifier.height(Space.m))
                Text("Found the invite you were sent. Tap Connect.", style = HopTheme.type.callout, color = c.accentText, modifier = Modifier.testTag("invite-found"))
            }
            Spacer(Modifier.height(Space.xl))
            AcceptInviteForm(
                input = state.invite,
                onInput = vm::onInvite,
                onAccept = vm::accept,
                accepting = state.busy,
                error = state.inviteError,
            )
            if (vm.isDemo) {
                Spacer(Modifier.height(Space.l))
                Text(
                    "Demo network: use a sample invite",
                    style = HopTheme.type.label,
                    color = c.accentText,
                    modifier = Modifier
                        .testTag("demo-invite")
                        .clickable(remember { MutableInteractionSource() }, null) { vm.onInvite(vm.demoInvite()) }
                        .padding(vertical = 8.dp),
                )
            }
        },
        bottom = {
            Text(
                "First of your friends here? Invite them instead. It works even before anyone else is online.",
                style = HopTheme.type.caption,
                color = c.secondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = Space.s),
            )
            PillButton("Invite a friend", { vm.finish(then = Routes.INVITE) }, style = ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().testTag("invite-instead"))
            Spacer(Modifier.height(Space.s))
            PillButton("Skip for now", { vm.finish() }, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("skip-invite"))
        },
    )
}



/**
 * Three phones, two hops. A persimmon dot travels from you to a friend and on to
 * theirs, which is the whole idea of Hop in one loop.
 */
@Composable
private fun WelcomeFigure(modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val seeds = remember {
        listOf("you", "friend", "theirs").map {
            java.security.MessageDigest.getInstance("SHA-256").digest("hop-welcome:$it".toByteArray())
        }
    }
    val t = if (reduced) {
        1f
    } else {
        val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "welcome")
        val v by transition.animateFloat(
            0f, 1f,
            androidx.compose.animation.core.infiniteRepeatable(tween(3200, easing = androidx.compose.animation.core.LinearEasing)),
            label = "t",
        )
        v
    }
    val av = 52.dp
    val figureHeight = 128.dp
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth().height(figureHeight)) {
        val lefts = listOf(0.dp, (maxWidth - av) / 2, maxWidth - av)
        val top = figureHeight - av
        androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
            val a = av.toPx()
            val y = top.toPx() - 8.dp.toPx()
            val xs = lefts.map { it.toPx() + a / 2f }
            val lift = 44.dp.toPx()
            val dash = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 1.5.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx())),
            )
            for (i in 0 until 2) {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(xs[i], y)
                    quadraticTo((xs[i] + xs[i + 1]) / 2f, y - 2 * lift, xs[i + 1], y)
                }
                drawPath(path, c.tertiary, style = dash)
            }
            // 0..0.38 first hop, 0.38..0.5 rest, 0.5..0.88 second hop, then rest on the far phone.
            fun ease(x: Float) = FastOutSlowInEasing.transform(x.coerceIn(0f, 1f))
            val (seg, s) = when {
                t < 0.38f -> 0 to ease(t / 0.38f)
                t < 0.5f -> 0 to 1f
                t < 0.88f -> 1 to ease((t - 0.5f) / 0.38f)
                else -> 1 to 1f
            }
            val x0 = xs[seg]
            val x1 = xs[seg + 1]
            val mx = (x0 + x1) / 2f
            val my = y - 2 * lift
            val u = 1f - s
            val px = u * u * x0 + 2 * u * s * mx + s * s * x1
            val py = u * u * y + 2 * u * s * my + s * s * y
            drawCircle(c.accent, 5.dp.toPx(), androidx.compose.ui.geometry.Offset(px, py))
        }
        lefts.forEachIndexed { i, x ->
            Avatar(seeds[i], av, Modifier.padding(start = x, top = top))
        }
    }
}

/**
 * After the reveal, for a new account: a photo and a name, both optional. The generated name and the
 * key-drawn avatar stay if they're skipped; either can be changed later in Edit profile.
 */
@Composable
private fun MakeItYours(onDone: () -> Unit) {
    val vm = hopViewModel { social.hop.ui.settings.EditProfileViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    val pickers = social.hop.ui.common.rememberImagePickers(maxEdge = 1024, onImages = { it.firstOrNull()?.let(vm::cropPhoto) }, onError = vm::toast)
    state.cropping?.let { bmp ->
        androidx.activity.compose.BackHandler(onBack = vm::cancelCrop)
        social.hop.ui.settings.AvatarCrop(bmp, working = state.encoding, onCancel = vm::cancelCrop, onUse = vm::usePhoto)
        return
    }
    val me = state.me
    Page(
        content = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(Space.xxl))
                Text("Make it yours", style = HopTheme.type.display, color = c.text, modifier = Modifier.testTag("make-it-yours"))
                Spacer(Modifier.height(Space.s))
                Text(
                    "Add a photo and the name friends know you by. Both are optional, and you can change them any time.",
                    style = HopTheme.type.bodyLarge, color = c.secondary, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Space.xl))
                if (me != null) {
                    Avatar(me, 112.dp, modifier = Modifier.clickable { pickers.pick(1) }.testTag("onboard-avatar"))
                    Spacer(Modifier.height(Space.m))
                    androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Space.s)) {
                        PillButton("Choose photo", { pickers.pick(1) }, small = true, style = ButtonStyle.Outline, leading = social.hop.ui.components.HopIcons.Photo, modifier = Modifier.testTag("onboard-choose-photo"))
                        PillButton("Take photo", pickers.takePhoto, small = true, style = ButtonStyle.Outline, leading = social.hop.ui.components.HopIcons.Camera)
                    }
                    Spacer(Modifier.height(Space.xl))
                    Box(
                        Modifier.fillMaxWidth().border(1.dp, c.hairline, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        if (state.name.isEmpty()) Text(me.generatedName, style = HopTheme.type.bodyLarge, color = c.tertiary)
                        BasicTextField(
                            state.name, vm::onName,
                            singleLine = true,
                            textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                            modifier = Modifier.fillMaxWidth().testTag("onboard-name"),
                        )
                    }
                    Spacer(Modifier.height(Space.s))
                    Text("Your handle stays @${me.handle}: it comes from your key.", style = HopTheme.type.caption, color = c.tertiary)
                }
            }
        },
        bottom = {
            val named = state.name.isNotBlank()
            PillButton(
                if (named) "Continue" else "Skip for now",
                { if (named) vm.save(announce = false) else onDone() },
                style = ButtonStyle.Ink,
                enabled = !state.saving && !state.encoding,
                modifier = Modifier.fillMaxWidth().testTag("onboard-profile-continue"),
            )
        },
    )
}
