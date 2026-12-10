package social.hop.ui.onboarding

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.InviteCodes
import social.hop.data.NotificationAsk
import social.hop.data.model.HopEvent
import social.hop.data.model.Limits
import social.hop.data.model.Profile
import social.hop.media.ImageCodec
import social.hop.service.SyncController
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.common.rememberImagePickers
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.HopMark
import social.hop.ui.components.PillButton
import social.hop.ui.settings.AvatarCrop
import social.hop.ui.settings.notificationsAllowed
import social.hop.ui.settings.requestBatteryExemption
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** Which way the friend step is showing: the three choices, my code, or the paste box. */
enum class FriendMode { Choose, ShowCode, Paste }

/** What the system says about the permissions onboarding offers. An interface so tests can answer. */
interface PermissionProbe {
    fun notificationsNeeded(): Boolean
    fun batteryNeeded(): Boolean

    companion object {
        /** Nothing to ask (unit and UI tests without a Context). */
        val None = object : PermissionProbe {
            override fun notificationsNeeded() = false
            override fun batteryNeeded() = false
        }
    }
}

class AndroidPermissionProbe(private val context: Context) : PermissionProbe {
    override fun notificationsNeeded() = NotificationAsk.needed(Build.VERSION.SDK_INT, notificationsAllowed(context))
    override fun batteryNeeded() = !SyncController.isIgnoringBatteryOptimizations(context)
}

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.Welcome,
    /** True when the last move was forward: transitions slide that way. */
    val forward: Boolean = true,
    val ctx: FlowContext = FlowContext(),
    val me: Profile? = null,
    val busy: Boolean = false,
    val error: String? = null,
    // Restore
    val words: String = "",
    // Profile
    val name: String = "",
    /** A cropped profile photo, encoded, saved when the profile step is done (with or without a name). */
    val photo: ByteArray? = null,
    /** A picked photo waiting to be cropped. */
    val cropping: Bitmap? = null,
    val encoding: Boolean = false,
    // First friend
    val friendMode: FriendMode = FriendMode.Choose,
    val invite: String = "",
    /** True when [invite] came from a link, a share or the clipboard rather than typing. */
    val invitePrefilled: Boolean = false,
    val inviteError: String? = null,
    val accepting: Boolean = false,
    val friend: Profile? = null,
    val myCode: String? = null,
    val myCodeError: String? = null,
    val done: Boolean = false,
) {
    val wordCount: Int get() = words.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    /** Me as I'll look once the profile step is saved. */
    val preview: Profile? get() = me?.let { m ->
        val withPhoto = if (photo != null) m.copy(avatarImage = photo) else m
        if (name.isNotBlank()) withPhoto.copy(displayName = name.trim()) else withPhoto
    }
}

class OnboardingViewModel(
    private val container: AppContainer,
    private val probe: PermissionProbe = PermissionProbe.None,
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingState())
    val state = _state.asStateFlow()
    val isDemo = container.isDemo
    private var watchJob: Job? = null

    init {
        // An invite that arrived by link or share before (or during) onboarding. It is also kept
        // on disk, so a restart in the middle (say, while picking a photo) doesn't lose it.
        viewModelScope.launch {
            val saved = runCatching { container.starter.current().pendingInvite }.getOrNull()
            if (saved != null && container.pendingInvite.value == null) container.pendingInvite.value = saved
            container.pendingInvite.collect { code -> if (code != null) inviteArrived(code) }
        }
    }

    private fun inviteArrived(code: String) {
        val s = _state.value
        when (s.step) {
            OnboardingStep.Welcome, OnboardingStep.Restore, OnboardingStep.Profile -> {
                if (s.ctx.friendMade || s.invite == code) return
                _state.update { it.copy(invite = code, invitePrefilled = true, inviteError = null, ctx = it.ctx.copy(hasInvite = true)) }
                viewModelScope.launch { runCatching { container.starter.setPendingInvite(code) } }
                // The identity exists already (it arrived during the profile step): connect now.
                if (s.me != null) accept(code)
            }
            OnboardingStep.FirstFriend -> accept(code)
            // Later steps leave it pending: the invite screen opens with it after onboarding.
            else -> Unit
        }
    }

    private fun move(to: OnboardingStep?, forward: Boolean = true) {
        if (to == null) {
            finish()
            return
        }
        _state.update { it.copy(step = to, forward = forward, error = null) }
        if (to == OnboardingStep.FirstFriend) enterFirstFriend()
    }

    /** The next step, or the end. */
    fun advance() = move(OnboardingFlow.next(_state.value.step, _state.value.ctx))

    /** Back inside onboarding; false when there is nowhere to go back to. */
    fun back(): Boolean {
        val s = _state.value
        if (s.step == OnboardingStep.FirstFriend && s.friendMode != FriendMode.Choose) {
            _state.update { it.copy(friendMode = FriendMode.Choose, inviteError = null) }
            return true
        }
        val to = OnboardingFlow.back(s.step, s.ctx) ?: return false
        move(to, forward = false)
        return true
    }

    /** Whether the system Back button has somewhere to go inside onboarding. */
    fun canGoBack(s: OnboardingState): Boolean =
        (s.step == OnboardingStep.FirstFriend && s.friendMode != FriendMode.Choose) || OnboardingFlow.back(s.step, s.ctx) != null

    /** Networking starts as soon as there is an identity; it needs no connection to succeed. */
    private fun startNode() {
        container.scope.launch { runCatching { container.backend.start() } }
    }

    private suspend fun permissionContext(ctx: FlowContext): FlowContext {
        val flags = runCatching { container.starter.current() }.getOrNull()
        return ctx.copy(
            needsNotifications = probe.notificationsNeeded() && flags?.notificationsAsked != true,
            needsBattery = probe.batteryNeeded() && flags?.batteryAsked != true,
        )
    }

    fun create() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { container.session.create() }
                .onSuccess { me ->
                    startNode()
                    val ctx = permissionContext(_state.value.ctx.copy(restored = false))
                    _state.update { it.copy(busy = false, me = me, ctx = ctx) }
                    advance()
                    // From an invite: start connecting while the person picks a name.
                    if (ctx.hasInvite) accept(_state.value.invite)
                }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    fun openRestore() = move(OnboardingStep.Restore)

    fun onWords(text: String) = _state.update { it.copy(words = text, error = null) }

    fun restore() {
        val s = _state.value
        if (s.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { container.session.restore(s.words) }
                .onSuccess { me ->
                    startNode()
                    container.toast("Welcome back, ${me.name}")
                    val ctx = permissionContext(_state.value.ctx.copy(restored = true))
                    _state.update { it.copy(busy = false, me = me, ctx = ctx, words = "") }
                    advance()
                    if (ctx.hasInvite) accept(_state.value.invite)
                }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    // ---- Profile ----------------------------------------------------------------------------

    fun onName(v: String) = _state.update { it.copy(name = v.take(Limits.DISPLAY_NAME_MAX), error = null) }
    fun cropPhoto(bitmap: Bitmap) = _state.update { it.copy(cropping = bitmap) }
    fun cancelCrop() = _state.update { it.copy(cropping = null) }
    fun toast(msg: String) = container.toast(msg)

    fun usePhoto(rect: FloatArray) {
        val source = _state.value.cropping ?: return
        _state.update { it.copy(encoding = true) }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.Default) { ImageCodec.avatar(source, RectF(rect[0], rect[1], rect[2], rect[3])).bytes } }
                .onSuccess { bytes -> setPhoto(bytes) }
                .onFailure { e ->
                    _state.update { it.copy(encoding = false) }
                    container.toast(e.friendly())
                }
        }
    }

    /** An encoded photo for the profile step: shown at once, saved with the step. */
    fun setPhoto(bytes: ByteArray?) = _state.update { it.copy(photo = bytes, cropping = null, encoding = false) }

    /**
     * Saves the photo and the name independently, then moves on. The photo is kept whether
     * or not a name was typed; a blank name keeps the generated one.
     */
    fun saveProfile() {
        val s = _state.value
        if (s.busy || s.encoding) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching {
                s.photo?.let { container.backend.setAvatar(it) }
                s.name.trim().takeIf { it.isNotEmpty() }?.let { container.backend.setProfile(it, null) }
                container.backend.me()
            }.onSuccess { me ->
                _state.update { it.copy(busy = false, me = me, photo = null) }
                advance()
            }.onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    // ---- First friend -----------------------------------------------------------------------

    private fun enterFirstFriend() {
        watchForFriend()
        if (_state.value.myCode == null) loadMyCode()
    }

    fun setFriendMode(mode: FriendMode) {
        _state.update { it.copy(friendMode = mode, inviteError = null) }
        if (mode == FriendMode.ShowCode && _state.value.myCode == null) loadMyCode()
    }

    private fun loadMyCode() {
        viewModelScope.launch {
            runCatching { container.invites.code() }
                .onSuccess { code -> _state.update { it.copy(myCode = code, myCodeError = null) } }
                .onFailure { e -> _state.update { it.copy(myCodeError = e.friendly()) } }
        }
    }

    /** The text for Share invite. */
    fun shareMessage(code: String): String = InviteCodes.shareMessage(code, _state.value.me?.name)

    /** Offers an invite the person copied (e.g. from a chat) without making them find the Paste button. */
    fun offerClipboard(text: String?) {
        val code = InviteCodes.find(text) ?: return
        if (_state.value.invite.isBlank()) {
            _state.update { it.copy(invite = code, invitePrefilled = true, inviteError = null, friendMode = FriendMode.Paste) }
        }
    }

    fun onInvite(text: String) = _state.update { it.copy(invite = InviteCodes.find(text) ?: text, inviteError = null, invitePrefilled = false) }

    fun accept(code: String = _state.value.invite) {
        if (_state.value.accepting || code.isBlank()) return
        val normalized = InviteCodes.normalize(code)
        _state.update { it.copy(accepting = true, inviteError = null, invite = normalized) }
        viewModelScope.launch {
            runCatching { container.backend.acceptInvite(normalized) }
                .onSuccess { p ->
                    container.pendingInvite.value = null
                    runCatching { container.starter.setPendingInvite(null) }
                    friendMade(p)
                }
                .onFailure { e ->
                    // Back to the friend step, with the code and what went wrong, so they can try again.
                    _state.update {
                        it.copy(
                            accepting = false,
                            inviteError = e.friendly(),
                            friendMode = FriendMode.Paste,
                            ctx = it.ctx.copy(hasInvite = false),
                        )
                    }
                    container.pendingInvite.value = null
                    runCatching { container.starter.setPendingInvite(null) }
                    if (_state.value.step == OnboardingStep.FriendMade) move(OnboardingStep.FirstFriend, forward = false)
                }
        }
    }

    private fun friendMade(p: Profile) {
        _state.update { it.copy(accepting = false, friend = p, ctx = it.ctx.copy(friendMade = true)) }
        watchJob?.cancel()
        if (_state.value.step == OnboardingStep.FirstFriend) move(OnboardingStep.FriendMade)
    }

    /** While the friend step is up, someone accepting my invite (they follow me) counts as a friend made. */
    private fun watchForFriend() {
        if (watchJob?.isActive == true) return
        watchJob = viewModelScope.launch {
            val backend = container.backend
            val me = runCatching { backend.me().feed }.getOrNull() ?: return@launch
            val known = runCatching { (backend.followers(me) + backend.following(me)).map { it.feed }.toSet() }.getOrDefault(emptySet())
            backend.events
                .filter { it is HopEvent.ProfilesChanged || it is HopEvent.TimelineChanged || it is HopEvent.NotificationsChanged }
                .collect {
                    if (_state.value.step != OnboardingStep.FirstFriend || _state.value.accepting) return@collect
                    val fresh = runCatching { backend.followers(me) }.getOrDefault(emptyList())
                        .firstOrNull { it.feed !in known && !it.blocked }
                    if (fresh != null) friendMade(fresh)
                }
        }
    }

    fun demoInvite(): String = "hop1.demo" + "abcdefghijklmnopqrstuvwxyz234567".take(40)

    // ---- Permissions ------------------------------------------------------------------------

    /** Remembered before the system dialog shows, so it is never asked twice, even after a restart. */
    fun notificationsAsked(prompted: Boolean = false) {
        viewModelScope.launch { runCatching { container.starter.setNotificationsAsked(prompted) } }
    }

    fun batteryAsked() {
        viewModelScope.launch { runCatching { container.starter.setBatteryAsked() } }
    }

    /** Not now: still counts as asked (Home won't ask again); the checklist offers it later. */
    fun skipPermission() {
        when (_state.value.step) {
            OnboardingStep.Notifications -> notificationsAsked()
            OnboardingStep.Battery -> batteryAsked()
            else -> Unit
        }
        advance()
    }

    fun finish() {
        if (_state.value.done) return
        viewModelScope.launch {
            container.prefs.setOnboardingDone(true)
            runCatching { container.starter.setChecklistActive() }
            if (container.pendingInvite.value == null) runCatching { container.starter.setPendingInvite(null) }
            runCatching { container.backend.start() }
            _state.update { it.copy(done = true) }
        }
    }
}

/** What to say after accepting from the invite screen: friends once the inviter's phone has answered. */
fun acceptedMessage(p: Profile): String =
    if (p.followsMe) "You and ${p.name} are now friends"
    else "You and ${p.name} are friends as soon as your phones connect"

@Composable
fun OnboardingScreen() {
    val vm = hopViewModel { OnboardingViewModel(it, it.context?.let(::AndroidPermissionProbe) ?: PermissionProbe.None) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(state.done) { if (state.done) nav.toMain() }
    BackHandler(enabled = state.cropping == null && vm.canGoBack(state)) { vm.back() }

    Box(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            StepDots(OnboardingFlow.progress(state.step, state.ctx))
            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    val forward = state.forward
                    if (reduced) {
                        fadeIn(tween(150)) togetherWith fadeOut(tween(100))
                    } else {
                        (slideInHorizontally(tween(320)) { w -> if (forward) w / 5 else -w / 5 } + fadeIn(tween(240, delayMillis = 60))) togetherWith
                            (slideOutHorizontally(tween(260)) { w -> if (forward) -w / 6 else w / 6 } + fadeOut(tween(160)))
                    }
                },
                label = "onboarding",
                modifier = Modifier.weight(1f),
            ) { step ->
                when (step) {
                    OnboardingStep.Welcome -> Welcome(state, onCreate = vm::create, onRestore = vm::openRestore)
                    OnboardingStep.Restore -> Restore(state, vm::onWords, vm::restore, onBack = { vm.back() })
                    OnboardingStep.Profile -> ProfileStep(state, vm)
                    OnboardingStep.FirstFriend -> FirstFriendStep(state, vm)
                    OnboardingStep.FriendMade -> FriendMadeStep(state, onContinue = vm::advance)
                    OnboardingStep.Notifications -> NotificationsStep(vm)
                    OnboardingStep.Battery -> BatteryStep(vm)
                    OnboardingStep.Guidelines -> Page(
                        content = {
                            Spacer(Modifier.height(Space.l))
                            GuidelinesCard(onDone = vm::advance, onMore = { nav.go(Routes.GUIDELINES) })
                        },
                        bottom = {
                            PillButton("Sounds good", vm::advance, style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("guidelines-done"))
                        },
                    )
                }
            }
        }
        state.cropping?.let { bmp ->
            BackHandler(onBack = vm::cancelCrop)
            Box(Modifier.fillMaxSize().background(c.background)) {
                AvatarCrop(bmp, working = state.encoding, onCancel = vm::cancelCrop, onUse = vm::usePhoto)
            }
        }
    }
}

/**
 * The progress dots, shared by every step after Welcome: the current one stretches into a
 * short bar. They sit outside the step transition, so they glide rather than slide away.
 */
@Composable
private fun StepDots(progress: Pair<Int, Int>?) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
        if (progress == null) return@Box
        val (index, count) = progress
        Row(
            Modifier.semantics(mergeDescendants = true) { contentDescription = "Step ${index + 1} of $count" }.testTag("onboarding-dots"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(count) { i ->
                val width by animateDpAsState(if (i == index) 18.dp else 6.dp, tween(if (reduced) 0 else 280), label = "dot")
                Box(Modifier.size(width = width, height = 6.dp).background(if (i <= index) c.text else c.hairline, CircleShape))
            }
        }
    }
}

@Composable
internal fun Page(content: @Composable ColumnScope.() -> Unit, bottom: @Composable ColumnScope.() -> Unit, centered: Boolean = false) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = if (centered) Alignment.Center else Alignment.TopStart) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.xl)) { content() }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl, vertical = Space.l)) { bottom() }
    }
}

@Composable
internal fun StepTitle(title: String, body: String?, modifier: Modifier = Modifier, center: Boolean = false) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth(), horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(
            title,
            style = HopTheme.type.display,
            color = c.text,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.semantics { heading() },
        )
        if (body != null) {
            Spacer(Modifier.height(Space.s))
            Text(body, style = HopTheme.type.bodyLarge, color = c.secondary, textAlign = if (center) TextAlign.Center else TextAlign.Start)
        }
    }
}

@Composable
private fun Welcome(state: OnboardingState, onCreate: () -> Unit, onRestore: () -> Unit) {
    val c = HopTheme.colors
    Page(
        content = {
            Spacer(Modifier.height(Space.l))
            HopMark(size = 40.dp, modifier = Modifier.semantics { contentDescription = "Hop" })
            Spacer(Modifier.height(48.dp))
            WelcomeFigure()
            Spacer(Modifier.height(48.dp))
            Text(
                "Your friends, phone to phone. No servers, no ads.",
                style = HopTheme.type.display.copy(fontSize = 30.sp, lineHeight = 36.sp),
                color = c.text,
                modifier = Modifier.semantics { heading() }.testTag("welcome-line"),
            )
            if (state.ctx.hasInvite) {
                Spacer(Modifier.height(Space.l))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("invite-found")) {
                    Box(Modifier.size(7.dp).background(c.accent, CircleShape))
                    Spacer(Modifier.width(Space.s))
                    Text("You have an invite. It's accepted as soon as you start.", style = HopTheme.type.callout, color = c.text)
                }
            }
            if (state.error != null) {
                Spacer(Modifier.height(Space.xl))
                Text(state.error, style = HopTheme.type.callout, color = c.danger)
            }
        },
        bottom = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.busy) HopLoader(Modifier.padding(bottom = 12.dp))
            }
            PillButton("Get started", onCreate, style = ButtonStyle.Accent, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("create-identity"))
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
            Spacer(Modifier.height(Space.l))
            StepTitle("Restore your identity", "Enter your 24 backup words in order, separated by spaces. Your posts come back as friends' phones sync with yours.")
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
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).semantics { contentDescription = "Backup words" }.testTag("words-field"),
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
            // Words saved in a password manager fill in with one tap.
            val activity = androidx.activity.compose.LocalActivity.current
            if (social.hop.ui.backup.WordsVault.available && activity != null) {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                Spacer(Modifier.height(Space.m))
                PillButton(
                    "Use my password manager",
                    { scope.launch { social.hop.ui.backup.WordsVault.load(activity)?.let(onWords) } },
                    style = ButtonStyle.Outline,
                    small = true,
                    leading = HopIcons.Key,
                    enabled = !state.busy,
                    modifier = Modifier.testTag("restore-password-manager"),
                )
            }
        },
        bottom = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state.busy) HopLoader(Modifier.padding(bottom = 12.dp))
            }
            PillButton("Restore", onRestore, style = ButtonStyle.Accent, enabled = state.wordCount == 24 && !state.busy, modifier = Modifier.fillMaxWidth().testTag("restore-button"))
            Spacer(Modifier.height(Space.s))
            PillButton("Back", onBack, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth())
        },
    )
}

/**
 * Name and photo on one screen, both optional. The key-drawn avatar assembles itself the
 * first time; a blank name keeps the generated one. Either can change later in Edit profile.
 */
@Composable
private fun ProfileStep(state: OnboardingState, vm: OnboardingViewModel) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val me = state.preview ?: return
    val assemble = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(me.feed) { if (!reduced) assemble.animateTo(1f, tween(1300, easing = FastOutSlowInEasing)) }
    val pickers = rememberImagePickers(maxEdge = 1024, onImages = { it.firstOrNull()?.let(vm::cropPhoto) }, onError = vm::toast)
    val hasPhoto = me.avatarImage != null
    Page(
        content = {
            Spacer(Modifier.height(Space.s))
            StepTitle("Make it yours", "A name and a photo friends will recognise. Both are optional.", center = true)
            Spacer(Modifier.height(Space.xl))
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    Avatar(
                        me, 112.dp,
                        assemble = assemble.value,
                        contentDescription = if (hasPhoto) "Your profile photo. Tap to change it" else "Add a profile photo",
                        modifier = Modifier
                            .clickable(role = Role.Button) { pickers.pick(1) }
                            .testTag("onboard-avatar"),
                    )
                    Box(
                        Modifier
                            .size(34.dp)
                            .background(c.background, CircleShape)
                            .padding(3.dp)
                            .background(c.text, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Camera, null, Modifier.size(17.dp), tint = c.background) }
                }
                Spacer(Modifier.height(Space.m))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton(if (hasPhoto) "Change photo" else "Choose photo", { pickers.pick(1) }, small = true, style = ButtonStyle.Outline, leading = HopIcons.Photo, modifier = Modifier.testTag("onboard-choose-photo"))
                    PillButton("Take photo", pickers.takePhoto, small = true, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.testTag("onboard-take-photo"))
                }
                if (state.encoding) {
                    Spacer(Modifier.height(Space.s))
                    HopLoader(width = 36.dp)
                }
            }
            Spacer(Modifier.height(Space.xl))
            Text("Your name", style = HopTheme.type.label, color = c.secondary)
            Spacer(Modifier.height(Space.xs))
            Box(
                Modifier.fillMaxWidth().border(1.dp, c.hairline, RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (state.name.isEmpty()) Text(me.generatedName, style = HopTheme.type.bodyLarge, color = c.tertiary)
                BasicTextField(
                    state.name, vm::onName,
                    singleLine = true,
                    textStyle = HopTheme.type.bodyLarge.copy(color = c.text),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Your name" }.testTag("onboard-name"),
                )
            }
            Spacer(Modifier.height(Space.s))
            Row {
                Text("Leave it blank to be ", style = HopTheme.type.caption, color = c.tertiary)
                Text(me.generatedName, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.testTag("reveal-name"))
                Text(" · @${me.handle}", style = HopTheme.type.caption, color = c.tertiary)
            }
            if (state.error != null) {
                Spacer(Modifier.height(Space.m))
                Text(state.error, style = HopTheme.type.callout, color = c.danger)
            }
        },
        bottom = {
            PillButton(
                "Continue",
                vm::saveProfile,
                style = ButtonStyle.Accent,
                enabled = !state.busy && !state.encoding,
                modifier = Modifier.fillMaxWidth().testTag("onboard-profile-continue"),
            )
        },
    )
}

// ---- Permissions ---------------------------------------------------------------------------

@Composable
private fun NotificationsStep(vm: OnboardingViewModel) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.advance() }
    PermissionStep(
        tag = "perm-notifications",
        icon = HopIcons.Bell,
        title = "Turn on notifications",
        reason = "So you hear when friends message or call.",
        onAllow = {
            vm.notificationsAsked(prompted = true)
            if (Build.VERSION.SDK_INT >= NotificationAsk.RUNTIME_SDK) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.advance()
        },
        onNotNow = vm::skipPermission,
    )
}

@Composable
private fun BatteryStep(vm: OnboardingViewModel) {
    val context = LocalContext.current
    PermissionStep(
        tag = "perm-battery",
        icon = HopIcons.Shield,
        title = "Let Hop run in the background",
        reason = "So messages arrive while Hop is closed. Hop has no server to wake it.",
        onAllow = {
            vm.batteryAsked()
            requestBatteryExemption(context)
            vm.advance()
        },
        onNotNow = vm::skipPermission,
    )
}

/** One permission, one reason, two buttons. */
@Composable
private fun PermissionStep(tag: String, icon: ImageVector, title: String, reason: String, onAllow: () -> Unit, onNotNow: () -> Unit) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
    val ring = if (reduced) {
        1f
    } else {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "perm")
        val v by t.animateFloat(
            0f, 1f,
            androidx.compose.animation.core.infiniteRepeatable(tween(2400, easing = androidx.compose.animation.core.LinearEasing)),
            label = "ring",
        )
        v
    }
    Page(
        centered = true,
        content = {
            Column(Modifier.fillMaxWidth().testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                    // A slow ripple outward from the icon; under reduced motion it simply rests.
                    Box(
                        Modifier
                            .size(132.dp)
                            .graphicsLayer {
                                val s = 0.7f + 0.3f * ring
                                scaleX = s
                                scaleY = s
                                alpha = if (reduced) 0.5f else 1f - ring
                            }
                            .border(1.dp, c.hairline, CircleShape),
                    )
                    Box(Modifier.size(84.dp).background(c.raised, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(icon, null, Modifier.size(34.dp), tint = c.text)
                    }
                    Box(Modifier.align(Alignment.TopEnd).padding(top = 30.dp, end = 30.dp).size(9.dp).background(c.accent, CircleShape))
                }
                Spacer(Modifier.height(Space.xl))
                StepTitle(title, reason, center = true)
            }
        },
        bottom = {
            PillButton("Allow", onAllow, style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("perm-allow"))
            Spacer(Modifier.height(Space.s))
            PillButton("Not now", onNotNow, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("perm-not-now"))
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
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier.fillMaxWidth().height(figureHeight).semantics { contentDescription = "Posts travel from your phone to a friend's, and on to theirs" },
    ) {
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
