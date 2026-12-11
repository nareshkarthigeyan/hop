package social.hop.ui.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.NotificationAsk
import social.hop.data.StarterFlags
import social.hop.data.model.HopEvent
import social.hop.data.model.Profile
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.settings.notificationsAllowed
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

// ---- Rules (unit-tested) -------------------------------------------------------------------

/** The Home starter checklist, in order. */
enum class StarterItem(val title: String, val tag: String) {
    AddFriend("Add a friend", "starter-friend"),
    FirstPost("Make your first post", "starter-post"),
    Photo("Set a profile photo", "starter-photo"),
    Notifications("Turn on notifications", "starter-notifications"),
    Backup("Save your backup words", "starter-backup"),
}

/** What the checklist observes: real state, so items tick themselves however they got done. */
data class StarterFacts(
    /** People I follow (friends and requests I sent). */
    val following: Int,
    val posts: Int,
    val hasPhoto: Boolean,
    val notificationsOn: Boolean,
    val backupChecked: Boolean,
) {
    companion object {
        fun of(me: Profile, notificationsOn: Boolean, flags: StarterFlags) = StarterFacts(
            following = me.followingCount,
            posts = me.postsCount,
            hasPhoto = me.avatarImage != null,
            notificationsOn = notificationsOn,
            backupChecked = flags.backupChecked,
        )
    }
}

object StarterRules {
    fun done(item: StarterItem, f: StarterFacts): Boolean = when (item) {
        StarterItem.AddFriend -> f.following > 0
        StarterItem.FirstPost -> f.posts > 0
        StarterItem.Photo -> f.hasPhoto
        StarterItem.Notifications -> f.notificationsOn
        StarterItem.Backup -> f.backupChecked
    }

    fun doneCount(f: StarterFacts): Int = StarterItem.entries.count { done(it, f) }
    fun progress(f: StarterFacts): Float = doneCount(f).toFloat() / StarterItem.entries.size
    fun allDone(f: StarterFacts): Boolean = doneCount(f) == StarterItem.entries.size

    /** The checklist: after onboarding on this phone, until closed. */
    fun showChecklist(flags: StarterFlags): Boolean = flags.checklistActive && !flags.checklistDismissed

    /**
     * The stand-alone backup card: for everyone whose words aren't checked yet and who isn't
     * already seeing the checklist (which has the same item), until closed.
     */
    fun showBackupCard(flags: StarterFlags): Boolean =
        !flags.backupChecked && !flags.backupCardDismissed && !showChecklist(flags)
}

/** Things that will earn karma once it exists. One map, so wiring it later is one change. */
enum class KarmaAction { NewFriend, ProfilePhoto, Name, FirstPost }

object Karma {
    /** Karma isn't in this version yet: hints stay hidden until it is. */
    const val ENABLED = false

    val POINTS: Map<KarmaAction, Int> = mapOf(
        KarmaAction.NewFriend to 10,
        KarmaAction.ProfilePhoto to 5,
        KarmaAction.Name to 5,
        KarmaAction.FirstPost to 3,
    )

    fun action(item: StarterItem): KarmaAction? = when (item) {
        StarterItem.AddFriend -> KarmaAction.NewFriend
        StarterItem.Photo -> KarmaAction.ProfilePhoto
        StarterItem.FirstPost -> KarmaAction.FirstPost
        else -> null
    }

    /** "+10 karma" beside a checklist item, or null. */
    fun hint(item: StarterItem, enabled: Boolean = ENABLED): String? =
        if (!enabled) null else action(item)?.let { POINTS[it] }?.let { "+$it karma" }
}

// ---- ViewModel -------------------------------------------------------------------------------

data class StarterUi(
    val flags: StarterFlags = StarterFlags(),
    /** Null until my profile has loaded: nothing shows before then, so nothing flickers. */
    val facts: StarterFacts? = null,
)

class StarterViewModel(private val container: AppContainer) : ViewModel() {
    private val me = MutableStateFlow<Profile?>(null)
    private val notificationsOn = MutableStateFlow(
        container.context?.let { notificationsAllowed(it) } ?: true,
    )

    val state: StateFlow<StarterUi> = combine(container.starter.flags, me, notificationsOn) { flags, m, on ->
        StarterUi(flags, m?.let { StarterFacts.of(it, on, flags) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, StarterUi())

    init {
        refresh()
        viewModelScope.launch {
            container.backend.events
                .filter { it is HopEvent.ProfilesChanged || it is HopEvent.TimelineChanged }
                .collect { refresh() }
        }
    }

    fun refresh() {
        viewModelScope.launch { runCatching { container.backend.me() }.onSuccess { me.value = it } }
    }

    fun setNotificationsOn(on: Boolean) {
        notificationsOn.value = on
    }

    fun notificationsAsked() = viewModelScope.launch { runCatching { container.starter.setNotificationsAsked(prompted = true) } }
    fun dismissChecklist() = viewModelScope.launch { container.starter.dismissChecklist() }
    fun dismissBackupCard() = viewModelScope.launch { container.starter.dismissBackupCard() }
}

// ---- UI ----------------------------------------------------------------------------------------

/** The top of Home's Friends list: the starter checklist, or the backup card, or nothing. */
@Composable
fun StarterArea(vm: StarterViewModel) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val nav = LocalNavigator.current
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        vm.setNotificationsOn(notificationsAllowed(context))
        onPauseOrDispose { }
    }
    val facts = ui.facts ?: return
    val checklist = StarterRules.showChecklist(ui.flags)
    AnimatedVisibility(visible = checklist, exit = shrinkVertically() + fadeOut()) {
        StarterCard(facts, ui.flags, vm)
    }
    AnimatedVisibility(visible = !checklist && StarterRules.showBackupCard(ui.flags), exit = shrinkVertically() + fadeOut()) {
        BackupCard(onStart = { nav.go(Routes.BACKUP_WORDS) }, onDismiss = { vm.dismissBackupCard() })
    }
}

@Composable
private fun StarterCard(facts: StarterFacts, flags: StarterFlags, vm: StarterViewModel) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.setNotificationsOn(granted)
        if (!granted) openNotificationSettings(context)
    }
    val done = StarterRules.doneCount(facts)
    val total = StarterItem.entries.size
    val all = StarterRules.allDone(facts)

    fun open(item: StarterItem) = when (item) {
        StarterItem.AddFriend -> nav.go(Routes.INVITE)
        StarterItem.FirstPost -> nav.compose()
        StarterItem.Photo -> nav.go(Routes.EDIT_PROFILE)
        StarterItem.Backup -> nav.go(Routes.BACKUP_WORDS)
        StarterItem.Notifications -> {
            val activity = context as? Activity
            val rationale = Build.VERSION.SDK_INT >= NotificationAsk.RUNTIME_SDK && activity != null &&
                activity.shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)
            val canAsk = activity != null && NotificationAsk.canShowDialog(Build.VERSION.SDK_INT, flags.notificationsPrompted, rationale)
            if (canAsk) {
                vm.notificationsAsked()
                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else {
                // Asked before and turned down for good: only Settings can turn them on now.
                openNotificationSettings(context)
            }
        }
    }

    Column(
        Modifier
            .padding(horizontal = Space.page, vertical = Space.m)
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(18.dp))
            .padding(vertical = Space.s)
            .testTag("starter-card"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = Space.l, end = Space.xs, top = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProgressRing(done.toFloat() / total, Modifier.size(30.dp))
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                Text(if (all) "You're all set" else "Get started with Hop", style = HopTheme.type.title, color = c.text)
                Text("$done of $total done", style = HopTheme.type.numeric, color = c.secondary, modifier = Modifier.testTag("starter-progress"))
            }
            HopIconButton(HopIcons.Close, "Hide getting started", { vm.dismissChecklist() }, modifier = Modifier.testTag("starter-dismiss"))
        }
        Spacer(Modifier.height(Space.xs))
        StarterItem.entries.forEach { item ->
            ChecklistRow(item, StarterRules.done(item, facts)) { open(item) }
        }
        if (all) {
            PillButton(
                "Done",
                { vm.dismissChecklist() },
                style = ButtonStyle.Ink,
                small = true,
                modifier = Modifier.padding(start = Space.l, top = Space.s, bottom = Space.xs).testTag("starter-done"),
            )
        }
    }
}

@Composable
private fun ChecklistRow(item: StarterItem, done: Boolean, onClick: () -> Unit) {
    val c = HopTheme.colors
    val fill by animateColorAsState(if (done) c.text else c.background, tween(if (HopTheme.reducedMotion) 0 else 240), label = "check")
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), enabled = !done, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = if (done) "Done" else "Not done" }
            .padding(horizontal = Space.l, vertical = 11.dp)
            .testTag(item.tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .background(fill, CircleShape)
                .border(1.5.dp, if (done) c.text else c.tertiary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(HopIcons.Check, null, Modifier.size(14.dp), tint = c.background)
        }
        Spacer(Modifier.width(Space.m))
        Text(
            item.title,
            style = HopTheme.type.callout,
            color = if (done) c.tertiary else c.text,
            modifier = Modifier.weight(1f),
        )
        Karma.hint(item)?.let { hint ->
            Text(hint, style = HopTheme.type.numeric, color = c.secondary, modifier = Modifier.padding(start = Space.s))
        }
        if (!done) Icon(HopIcons.Chevron, null, Modifier.padding(start = Space.s).size(14.dp), tint = c.tertiary)
    }
}

/** A thin ring that fills as items are done: a hairline track and an accent arc. */
@Composable
private fun ProgressRing(fraction: Float, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    val shown by animateFloatAsState(fraction, tween(if (HopTheme.reducedMotion) 0 else 600), label = "ring")
    Canvas(modifier.semantics { contentDescription = "${(fraction * 100).toInt()} percent done" }) {
        val w = 2.5.dp.toPx()
        val inset = w / 2f
        val arcSize = Size(size.width - w, size.height - w)
        drawArc(c.hairline, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(w))
        if (shown > 0f) drawArc(c.accent, -90f, 360f * shown, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** "Save your backup words", for anyone not seeing the checklist. */
@Composable
private fun BackupCard(onStart: () -> Unit, onDismiss: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .padding(horizontal = Space.page, vertical = Space.m)
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(18.dp))
            .padding(Space.l)
            .testTag("backup-card"),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(36.dp).border(1.dp, c.hairline, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HopIcons.Key, null, Modifier.size(18.dp), tint = c.text)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text("Save your backup words", style = HopTheme.type.label, color = c.text, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(2.dp))
            Text("They're the only way back into your account if you lose this phone.", style = HopTheme.type.callout, color = c.secondary)
            Spacer(Modifier.height(Space.m))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Save now", onStart, style = ButtonStyle.Ink, small = true, modifier = Modifier.weight(1f).testTag("backup-card-start"))
                PillButton("Not now", onDismiss, style = ButtonStyle.Quiet, small = true, modifier = Modifier.weight(1f).testTag("backup-card-dismiss"))
            }
        }
    }
}

private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
