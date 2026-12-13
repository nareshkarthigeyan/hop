package social.hop.ui.onboarding

import social.hop.platform.DeviceWords
import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.EaseInCubic
import androidx.compose.animation.core.EaseOutCubic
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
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
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.ui.theme.ThemeLook
import social.hop.ui.theme.ThemeMode
import social.hop.ui.mascot.Mascot
import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotProgress
import social.hop.ui.mascot.PlayfulButton
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset

/** Which way the friend step is showing: the three choices, my code, or the paste box. */
enum class FriendMode { Choose, ShowCode, Paste }

/** What the system says about the permissions onboarding offers. An interface so tests can answer. */
interface PermissionProbe {
    fun notificationsNeeded(): Boolean
    fun batteryNeeded(): Boolean

    /** Continue in Jam can't see other apps' players yet: notification access is off. */
    fun jamNeeded(): Boolean

    /** Android may block notification access as a "restricted setting" for this install. */
    fun jamRestricted(): Boolean

    companion object {
        /** Nothing to ask (unit and UI tests without a Context). */
        val None = object : PermissionProbe {
            override fun notificationsNeeded() = false
            override fun batteryNeeded() = false
            override fun jamNeeded() = false
            override fun jamRestricted() = false
        }
    }
}

class AndroidPermissionProbe(private val context: social.hop.platform.PlatformContext) : PermissionProbe {
    override fun notificationsNeeded() = NotificationAsk.needed(social.hop.platform.sdkInt, notificationsAllowed(context))
    override fun batteryNeeded() = !social.hop.platform.ignoringBatteryOptimizations(context)
    override fun jamNeeded() = social.hop.platform.nowPlayingAccessNeeded(context)
    override fun jamRestricted() = social.hop.platform.nowPlayingAccessRestricted(context)
}

/**
 * Android 13 and later grey out notification access for apps installed from an APK file
 * ("restricted setting") until the person allows it in App info. Apps from the Play Store
 * are never restricted; other stores may be, so they get the note too.
 */
object RestrictedSettings {
    const val SINCE_SDK = 33
    private const val PLAY_STORE = "com.android.vending"

    fun likely(sdk: Int, installer: String?): Boolean = sdk >= SINCE_SDK && installer != PLAY_STORE
}

data class OnboardingState(
    val step: OnboardingStep = OnboardingStep.Welcome,
    /** True when the last move was forward: transitions slide that way. */
    val forward: Boolean = true,
    val ctx: FlowContext = FlowContext(),
    val me: Profile? = null,
    val busy: Boolean = false,
    val error: String? = null,
    // Theme tour
    /** The theme the tour is showing: an index into [HopPalette.entries]. */
    val tourPage: Int = 0,
    /** Light or dark for the tour's themes that have both; System follows the phone. */
    val tourMode: ThemeMode = ThemeMode.System,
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
            OnboardingStep.Welcome, OnboardingStep.ThemeTour, OnboardingStep.ThemePick, OnboardingStep.Consent,
            OnboardingStep.Restore, OnboardingStep.Profile -> {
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

    /** Screenshot tests (OnboardingShots): show a step with made-up state. */
    @androidx.annotation.VisibleForTesting
    internal fun showForTest(state: OnboardingState, tour: TourPlay? = null) {
        _state.value = state
        tourForTest = tour
    }

    /** Screenshot tests: the tour held still at this frame. */
    internal var tourForTest: TourPlay? = null
        private set

    private fun move(to: OnboardingStep?, forward: Boolean = true) {
        if (to == null) {
            finish()
            return
        }
        val from = _state.value
        // The tour always plays from the start, Back from the pick included.
        _state.update { it.copy(step = to, forward = forward, error = null, tourPage = if (to == OnboardingStep.ThemeTour) 0 else it.tourPage) }
        // Light or dark chosen in the tour carries into the pick (saved there, as each pick tap is).
        if (from.step == OnboardingStep.ThemeTour && to == OnboardingStep.ThemePick && from.tourMode != ThemeMode.System) pickMode(from.tourMode)
        showTourTheme()
        when (to) {
            OnboardingStep.Profile -> if (_state.value.me == null) create()
            OnboardingStep.FirstFriend -> enterFirstFriend()
            else -> Unit
        }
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
            needsJam = probe.jamNeeded(),
        )
    }

    /** Makes the key; Profile shows it being made, then the person behind it. Also "Try again". */
    fun create() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            runCatching { container.session.create() }
                .onSuccess { me ->
                    startNode()
                    val ctx = permissionContext(_state.value.ctx)
                    _state.update { it.copy(busy = false, me = me, ctx = ctx) }
                    // From an invite: start connecting while the person picks a name.
                    if (ctx.hasInvite) accept(_state.value.invite)
                }
                .onFailure { e -> _state.update { it.copy(busy = false, error = e.friendly()) } }
        }
    }

    /** "Get started": a theme, then the agreement (if this phone hasn't agreed), then the account. */
    fun getStarted() = start(restoring = false)

    /** "I have backup words": a theme, then the agreement (if needed), then the words. */
    fun openRestore() = start(restoring = true)

    private fun start(restoring: Boolean) {
        if (_state.value.busy) return
        viewModelScope.launch {
            val needsConsent = Consent.needed(container.prefs.current().consentVersion)
            // Known now, so the progress dots count every step from the theme on.
            val ctx = permissionContext(_state.value.ctx.copy(restoring = restoring, needsConsent = needsConsent))
            // A second tap while the first was reading the agreement: already on our way.
            if (_state.value.step != OnboardingStep.Welcome) return@launch
            _state.update { it.copy(ctx = ctx) }
            advance()
        }
    }

    /** "I understand and agree": record it with the version and time, then carry on. */
    fun agree() {
        viewModelScope.launch {
            container.prefs.setConsent(Consent.VERSION, container.clock())
            val to = OnboardingFlow.next(OnboardingStep.Consent, _state.value.ctx)
            // Agreed: Back from the words goes to the theme, not to the agreement again.
            _state.update { it.copy(ctx = it.ctx.copy(needsConsent = false)) }
            move(to)
        }
    }

    // ---- Theme ------------------------------------------------------------------------------

    /** The tour reached [page]: the whole app wears that theme for now. */
    fun onTourPage(page: Int) {
        if (_state.value.step != OnboardingStep.ThemeTour) return
        _state.update { it.copy(tourPage = page.coerceIn(HopPalette.entries.indices)) }
        showTourTheme()
    }

    /**
     * Choose a theme, or the tour played to its end: on to the pick, once. The tour stays on
     * screen while the pick slides over it, so a second tap (or its end) must not skip the pick.
     */
    fun leaveTour() {
        if (_state.value.step == OnboardingStep.ThemeTour) advance()
    }

    /** Light or dark for the tour, without choosing anything yet. */
    fun onTourMode(mode: ThemeMode) {
        _state.update { it.copy(tourMode = mode) }
        showTourTheme()
    }

    /** The saved theme: what the pick shows as chosen (Hop and System on a new phone). */
    val savedTheme = container.feedLocal.state

    /** The choice itself, saved where Settings → Appearance keeps it. */
    fun pickPalette(palette: HopPalette) = container.feedLocal.setPalette(palette)

    fun pickMode(mode: ThemeMode) = container.feedLocal.setThemeMode(mode)

    /** The tour's theme while the tour is up; the saved one everywhere else. */
    private fun showTourTheme() {
        val s = _state.value
        container.themePreview.value = if (s.step == OnboardingStep.ThemeTour && !s.done) ThemeLook(HopPalette.entries[s.tourPage], s.tourMode) else null
    }

    override fun onCleared() {
        container.themePreview.value = null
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
                    container.toast("Welcome back, ${me.name}")
                    val ctx = permissionContext(_state.value.ctx)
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
            runCatching { withContext(Dispatchers.Default) { ImageCodec.avatar(source, androidx.compose.ui.geometry.Rect(rect[0], rect[1], rect[2], rect[3])).bytes } }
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

    /** Continue in Jam: on, as in Settings; the person grants notification access on Android's page. */
    fun turnOnJam() {
        viewModelScope.launch { runCatching { container.prefs.setJamContinue(true) } }
    }

    /** Whether Android may call notification access a restricted setting here. */
    val jamRestricted: Boolean get() = probe.jamRestricted()

    /** Back from Android's page: with access granted, on to the next step. */
    fun jamChecked() {
        if (_state.value.step == OnboardingStep.Jam && !probe.jamNeeded()) advance()
    }

    fun finish() {
        if (_state.value.done) return
        viewModelScope.launch {
            container.prefs.setOnboardingDone(true)
            runCatching { container.starter.setChecklistActive() }
            if (container.pendingInvite.value == null) runCatching { container.starter.setPendingInvite(null) }
            runCatching { container.backend.start() }
            _state.update { it.copy(done = true) }
            showTourTheme()
        }
    }
}

/** What to say after accepting from the invite screen: friends once the inviter's phone has answered. */
fun acceptedMessage(p: Profile): String =
    if (p.followsMe) "You and ${p.name} are now friends"
    else "You and ${p.name} are friends as soon as your phones connect"

@Composable
fun OnboardingScreen() {
    val vm = hopViewModel { c -> OnboardingViewModel(c, c.context?.let { AndroidPermissionProbe(it) } ?: PermissionProbe.None) }
    OnboardingContent(vm)
}

/** The whole flow for [vm]; split from [OnboardingScreen] so screenshot tests can hand in a view model. */
@Composable
internal fun OnboardingContent(vm: OnboardingViewModel) {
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
                    val tourToPick = initialState == OnboardingStep.ThemeTour && targetState == OnboardingStep.ThemePick
                    val pickToTour = initialState == OnboardingStep.ThemePick && targetState == OnboardingStep.ThemeTour
                    if (reduced) {
                        fadeIn(tween(150)) togetherWith fadeOut(tween(100))
                    } else if (tourToPick) {
                        // The pick slides up over the tour, which stays put underneath.
                        slideInVertically(tween(PICK_SLIDE, easing = EaseOutCubic)) { h -> h } togetherWith
                            fadeOut(tween(1, delayMillis = PICK_SLIDE))
                    } else if (pickToTour) {
                        // And slides back down off the tour, which starts again underneath.
                        (fadeIn(tween(1)) togetherWith slideOutVertically(tween(PICK_SLIDE, easing = EaseInCubic)) { h -> h })
                            .apply { targetContentZIndex = -1f }
                    } else {
                        // Springs: the new step bounds in a little, the old one slips away.
                        val slide = spring<IntOffset>(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
                        (slideInHorizontally(slide) { w -> if (forward) w / 4 else -w / 4 } + fadeIn(tween(220, delayMillis = 40))) togetherWith
                            (slideOutHorizontally(slide) { w -> if (forward) -w / 6 else w / 6 } + fadeOut(tween(140)))
                    }
                },
                label = "onboarding",
                modifier = Modifier.weight(1f),
            ) { step ->
                when (step) {
                    OnboardingStep.Welcome -> {
                        // multi-device (#126): "I already use Hop on another device".
                        var linking by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                        if (linking) {
                            BackHandler { linking = false }
                            LinkThisDeviceScreen(onBack = { linking = false })
                        } else {
                            Welcome(state, onCreate = vm::getStarted, onRestore = vm::openRestore, onLink = { linking = true })
                        }
                    }
                    OnboardingStep.ThemeTour -> ThemeTourStep(state, vm)
                    OnboardingStep.ThemePick -> ThemePickStep(vm)
                    OnboardingStep.Consent -> ConsentScreen(onAgree = vm::agree, onBack = { vm.back() })
                    OnboardingStep.Restore -> {
                        // Words restored while the account is still in use elsewhere split it: link instead.
                        var linking by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                        if (linking) {
                            BackHandler { linking = false }
                            LinkThisDeviceScreen(onBack = { linking = false })
                        } else {
                            Restore(state, vm::onWords, vm::restore, onBack = { vm.back() }, onLink = { linking = true })
                        }
                    }
                    OnboardingStep.Profile -> ProfileStep(state, vm)
                    OnboardingStep.FirstFriend -> FirstFriendStep(state, vm)
                    OnboardingStep.FriendMade -> FriendMadeStep(state, onContinue = vm::advance)
                    OnboardingStep.Notifications -> NotificationsStep(vm)
                    OnboardingStep.Battery -> BatteryStep(vm)
                    OnboardingStep.Jam -> JamStep(vm)
                    OnboardingStep.Guidelines -> Page(
                        content = {
                            // The last step: everyone's in, so the friends celebrate.
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Mascot(MascotPose.Celebrating, width = 220.dp, height = 132.dp, count = 3)
                            }
                            GuidelinesCard(onDone = vm::advance, onMore = { nav.go(Routes.GUIDELINES) })
                        },
                        bottom = {
                            PlayfulButton("Sounds good", vm::advance, modifier = Modifier.testTag("guidelines-done"))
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

/** The pick sliding up over the theme tour, and back down. */
private const val PICK_SLIDE = 350

/**
 * Progress, shared by every step after Welcome: a row of little mascot heads that fill
 * in as you go. It sits outside the step transition, so it stays put while steps slide.
 */
@Composable
private fun StepDots(progress: Pair<Int, Int>?) {
    Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
        if (progress == null) return@Box
        val (index, count) = progress
        MascotProgress(index, count, Modifier.testTag("onboarding-dots"))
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
private fun Welcome(state: OnboardingState, onCreate: () -> Unit, onRestore: () -> Unit, onLink: () -> Unit = {}) {
    val c = HopTheme.colors
    Page(
        centered = true,
        content = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Two friends sharing headphones.
                Mascot(MascotPose.Headphones, width = 300.dp, height = 220.dp, modifier = Modifier.testTag("welcome-mascot"))
                Spacer(Modifier.height(Space.xl))
                Text(
                    "Hop is a social network that runs on your friends' phones.",
                    style = HopTheme.type.display,
                    color = c.text,
                    textAlign = TextAlign.Center,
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
            }
        },
        bottom = {
            PillButton("Get started", onCreate, style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("create-identity"))
            Spacer(Modifier.height(Space.s))
            PillButton("I have backup words", onRestore, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("restore-identity"))
            Spacer(Modifier.height(Space.s))
            PillButton("I already use Hop on another device", onLink, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("link-this-device-open"))
        },
    )
}

@Composable
private fun Restore(state: OnboardingState, onWords: (String) -> Unit, onRestore: () -> Unit, onBack: () -> Unit, onLink: () -> Unit) {
    val c = HopTheme.colors
    Page(
        content = {
            Spacer(Modifier.height(Space.l))
            StepTitle("Restore your identity", "Enter your 24 backup words in order, separated by spaces. Your posts come back as friends' phones sync with yours.")
            Spacer(Modifier.height(Space.m))
            // The same words on two devices at once split the account: posts from one stop reaching friends.
            Column(
                Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(16.dp)).padding(16.dp).testTag("restore-link-instead"),
            ) {
                Text("Still using Hop on another device?", style = HopTheme.type.label, color = c.text)
                Text(
                    "Link ${DeviceWords.thisDevice} to it instead. Backup words are for when that device is gone: using them on both splits your account, and posts from one stop reaching friends.",
                    style = HopTheme.type.callout, color = c.secondary,
                )
                Text(
                    "Link instead",
                    style = HopTheme.type.label,
                    color = c.accentText,
                    modifier = Modifier.padding(top = Space.xs).clickable(onClick = onLink).padding(vertical = Space.xs).testTag("restore-link-open"),
                )
            }
            Spacer(Modifier.height(Space.l))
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
            val activity = social.hop.platform.LocalPlatformActivity.current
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
    val me = state.preview
    Crossfade(me == null, animationSpec = tween(if (HopTheme.reducedMotion) 0 else 300), label = "making-key") { making ->
        if (making || me == null) MakingKey(state.error, onRetry = vm::create) else ProfileForm(state, me, vm)
    }
}

/** While the key is made (well under a second), the friends look around for it. */
@Composable
private fun MakingKey(error: String?, onRetry: () -> Unit) {
    val c = HopTheme.colors
    Page(
        centered = true,
        content = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Mascot(if (error == null) MascotPose.LookingAround else MascotPose.Worried, width = 240.dp, height = 168.dp)
                Spacer(Modifier.height(Space.l))
                if (error == null) {
                    Text("Making your key. It stays on this phone.", style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(Space.m))
                    HopLoader(Modifier.testTag("making-key-progress"))
                } else {
                    Text(error, style = HopTheme.type.callout, color = c.danger, textAlign = TextAlign.Center)
                }
            }
        },
        bottom = {
            if (error != null) PillButton("Try again", onRetry, style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("making-key-retry"))
        },
    )
}

@Composable
private fun ProfileForm(state: OnboardingState, me: Profile, vm: OnboardingViewModel) {
    val c = HopTheme.colors
    val reduced = HopTheme.reducedMotion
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
                    // Their own mascot waves hello (not over a photo: the mascot never sits on photos).
                    if (!hasPhoto) AvatarWave(me, Modifier.align(Alignment.TopEnd).offset(x = 30.dp, y = (-14).dp))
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
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton(if (hasPhoto) "Change photo" else "Choose photo", { pickers.pick(1) }, small = true, style = ButtonStyle.Outline, leading = HopIcons.Photo, modifier = Modifier.weight(1f).testTag("onboard-choose-photo"))
                    PillButton("Take photo", pickers.takePhoto, small = true, style = ButtonStyle.Outline, leading = HopIcons.Camera, modifier = Modifier.weight(1f).testTag("onboard-take-photo"))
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
                Text(" · @${me.handle}", style = HopTheme.meta(HopTheme.type.caption), color = c.tertiary)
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
    val launcher = social.hop.platform.rememberPermissionRequest() { vm.advance() }
    PermissionStep(
        tag = "perm-notifications",
        pose = MascotPose.Sleeping,
        title = "Turn on notifications",
        reason = "Otherwise Hop stays quiet, even when friends message or call.",
        onAllow = {
            vm.notificationsAsked(prompted = true)
            if (social.hop.platform.sdkInt >= NotificationAsk.RUNTIME_SDK) launcher.launch(social.hop.platform.Permissions.POST_NOTIFICATIONS) else vm.advance()
        },
        onNotNow = vm::skipPermission,
    )
}

@Composable
private fun BatteryStep(vm: OnboardingViewModel) {
    val context = LocalPlatformContext.current
    PermissionStep(
        tag = "perm-battery",
        pose = MascotPose.Headphones,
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

/**
 * Jam: watch and listen together, and the optional Continue in Jam. Android shares what other
 * apps play only with notification access, so this explains it before opening Android's page.
 * Installs from an APK file on Android 13+ may find the switch greyed out ("restricted
 * setting"): they get the way round it, and a button to App info.
 */
@Composable
private fun JamStep(vm: OnboardingViewModel) {
    val context = LocalPlatformContext.current
    val restricted = remember { vm.jamRestricted }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        vm.jamChecked()
        onPauseOrDispose { }
    }
    PermissionStep(
        tag = "perm-jam",
        pose = MascotPose.Headphones,
        count = 3,
        title = "Watch and listen together",
        reason = "When a video or song plays in another app, Hop can offer to carry on with it in a Jam with friends. " +
            "Android calls this notification access. Hop never reads your notifications.",
        allow = "Turn on",
        note = if (!restricted) null else {
            {
                RestrictedNote(onOpen = { social.hop.ui.invite.openAppSettings(context) })
            }
        },
        onAllow = {
            vm.turnOnJam()
            social.hop.platform.openNowPlayingAccess(context)
        },
        onNotNow = vm::skipPermission,
    )
}

/** Android 13+, installed from an APK file: how to get past "Restricted setting". */
@Composable
private fun RestrictedNote(onOpen: () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
            .padding(Space.m)
            .testTag("jam-restricted-note"),
    ) {
        Text(
            "Android may call this a restricted setting. Then open App info, tap the three dots at the top, " +
                "choose Allow restricted settings, and tap Turn on again.",
            style = HopTheme.type.callout,
            color = c.secondary,
        )
        Spacer(Modifier.height(Space.s))
        PillButton("Open App info", onOpen, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("jam-app-info"))
    }
}

/** One permission, one reason, two buttons; the mascot shows what it's for. */
@Composable
private fun PermissionStep(
    tag: String,
    pose: MascotPose,
    title: String,
    reason: String,
    onAllow: () -> Unit,
    onNotNow: () -> Unit,
    count: Int = 2,
    allow: String = "Allow",
    note: (@Composable () -> Unit)? = null,
) {
    Page(
        centered = true,
        content = {
            Column(Modifier.fillMaxWidth().testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
                Mascot(pose, width = 240.dp, height = 168.dp, count = count)
                Spacer(Modifier.height(Space.l))
                StepTitle(title, reason, center = true)
                if (note != null) {
                    Spacer(Modifier.height(Space.l))
                    note()
                }
            }
        },
        bottom = {
            PillButton(allow, onAllow, style = ButtonStyle.Accent, modifier = Modifier.fillMaxWidth().testTag("perm-allow"))
            Spacer(Modifier.height(Space.s))
            PillButton("Not now", onNotNow, style = ButtonStyle.Quiet, modifier = Modifier.fillMaxWidth().testTag("perm-not-now"))
        },
    )
}

/**
 * A hand waving beside the avatar on the profile step, in the colour of the person's own
 * mascot head: hello from you. Still under reduced motion.
 */
@Composable
private fun AvatarWave(me: Profile, modifier: Modifier = Modifier) {
    val head = remember(me.feed) { social.hop.ui.avatar.MascotAvatarSpec.from(me.avatarSeed) }
    val ink = HopTheme.colors.text
    val page = HopTheme.colors.background
    val reduced = HopTheme.reducedMotion
    val swing = if (reduced) {
        0f
    } else {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "wave")
        val v by t.animateFloat(
            -1f, 1f,
            androidx.compose.animation.core.infiniteRepeatable(tween(450, easing = FastOutSlowInEasing), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "swing",
        )
        v
    }
    androidx.compose.foundation.Canvas(modifier.size(40.dp).graphicsLayer { rotationZ = 16f * swing; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f) }) {
        val r = 9.dp.toPx()
        val c = androidx.compose.ui.geometry.Offset(size.width * 0.42f, size.height * 0.58f)
        drawCircle(page, r + 2.dp.toPx(), c)
        drawCircle(androidx.compose.ui.graphics.Color(head.head), r, c)
        for (k in 1..2) {
            val d = r + 3.dp.toPx() + k * 4.dp.toPx()
            drawArc(
                ink.copy(alpha = 0.4f), -80f, 60f, false,
                androidx.compose.ui.geometry.Offset(c.x - d, c.y - d), androidx.compose.ui.geometry.Size(2 * d, 2 * d),
                style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }
    }
}
