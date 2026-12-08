package social.hop.ui.settings

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.BuildConfig
import social.hop.data.AppSettings
import social.hop.data.SyncMode
import social.hop.data.model.HopEvent
import social.hop.data.model.NodeStatus
import social.hop.data.model.Profile
import social.hop.service.SyncController
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format
import java.io.File

/** One row of Settings → Pubs. [label]: "Default", "Auto" or "Added by you". */
data class PubRow(val feed: String, val name: String, val label: String, val connected: Boolean)

data class SettingsState(
    val pubs: List<PubRow> = emptyList(),
    val autoPubs: Boolean = true,
    val me: Profile? = null,
    val status: NodeStatus? = null,
    val words: List<String>? = null,
    val storageBytes: Long = 0,
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val _state = MutableStateFlow(SettingsState())
    val state = _state.asStateFlow()
    val settings = container.prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val isDemo = container.isDemo

    init {
        refresh()
        viewModelScope.launch {
            container.backend.events.filter { it is HopEvent.StatusChanged }.collect { refresh() }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val me = runCatching { container.backend.me() }.getOrNull()
            val status = runCatching { container.backend.status() }.getOrNull()
            val bytes = container.context?.let { ctx -> dirSize(File(ctx.filesDir, "hop")) + dirSize(ctx.getDatabasePath("x").parentFile) } ?: 0L
            _state.update { it.copy(me = me, status = status, storageBytes = bytes) }
            refreshPubs()
        }
    }

    private suspend fun refreshPubs() {
        val defaults = runCatching { container.defaultPubs.list() }.getOrDefault(emptyList())
        val infos = runCatching { container.backend.pubs() }.getOrDefault(emptyList())
        val rows = infos.map { i ->
            val d = defaults.firstOrNull { it.feed == i.feed }
            PubRow(
                feed = i.feed,
                name = i.name ?: d?.name ?: i.feed.take(12) + "…",
                label = when {
                    d != null -> "Default"
                    i.auto -> "Auto"
                    else -> "Added by you"
                },
                connected = i.connected,
            )
        }.sortedBy { listOf("Default", "Auto", "Added by you").indexOf(it.label) }
        val auto = runCatching { container.backend.autoPubsEnabled() }.getOrDefault(true)
        _state.update { it.copy(pubs = rows, autoPubs = auto) }
    }

    fun revealWords() {
        viewModelScope.launch {
            runCatching { container.backend.exportMnemonic() }
                .onSuccess { w -> _state.update { it.copy(words = w.split(" ")) } }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }

    fun hideWords() = _state.update { it.copy(words = null) }

    fun setMode(mode: SyncMode) = viewModelScope.launch { container.prefs.setSyncMode(mode) }

    fun addPub(text: String) = viewModelScope.launch {
        runCatching { container.defaultPubs.add(text) }
            .onSuccess { container.toast(it) }
            .onFailure { e -> container.toast(e.message ?: e.friendly()) }
        refreshPubs()
    }

    fun removePub(feed: String) = viewModelScope.launch {
        container.defaultPubs.remove(feed)
        container.toast("Pub removed")
        refreshPubs()
    }

    fun setAutoPubs(on: Boolean) = viewModelScope.launch {
        runCatching { container.backend.setAutoPubs(on) }.onFailure { e -> container.toast(e.friendly()) }
        _state.update { it.copy(autoPubs = on) }
        kotlinx.coroutines.delay(1500)
        refreshPubs()
    }

    fun toast(msg: String) = container.toast(msg)

    fun simulateCall() = viewModelScope.launch {
        container.toast("Maya will call in 5 seconds")
        kotlinx.coroutines.delay(5_000)
        (container.rawBackend as? social.hop.data.fake.FakeBackend)?.simulateIncomingCall("maya", video = true)
    }

    fun setDemo(on: Boolean, context: Context) = viewModelScope.launch {
        container.prefs.setDemoMode(on)
        container.prefs.setOnboardingDone(false)
        restartApp(context)
    }

    private fun dirSize(f: File?): Long = f?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
}

fun restartApp(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    context.startActivity(intent)
    Runtime.getRuntime().exit(0)
}

@Composable
fun SettingsScreen() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val c = HopTheme.colors
    var batteryOk by remember { mutableStateOf(SyncController.isIgnoringBatteryOptimizations(context)) }
    var notifOk by remember { mutableStateOf(notificationsAllowed(context)) }
    var fullScreenOk by remember { mutableStateOf(fullScreenCallsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        batteryOk = SyncController.isIgnoringBatteryOptimizations(context)
        notifOk = notificationsAllowed(context)
        fullScreenOk = fullScreenCallsAllowed(context)
        vm.refresh()
        onPauseOrDispose { }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifOk = it }

    // Backup words never appear in screenshots or the recents thumbnail.
    val showingWords = state.words != null
    DisposableEffect(showingWords) {
        val window = (context as? Activity)?.window
        if (showingWords) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        HopTopBar("Settings", onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            state.me?.let { me ->
                Row(Modifier.padding(Space.page), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(me, 56.dp)
                    Spacer(Modifier.width(Space.m))
                    Column {
                        Text(me.name, style = HopTheme.type.title, color = c.text)
                        Text("@${me.handle}", style = HopTheme.type.callout, color = c.secondary)
                    }
                }
            }

            Section("Your key")
            Text(
                "You are a key pair on this phone. There's no password and no account to recover: these 24 words are the only backup. Write them down and keep them somewhere safe.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page),
            )
            Spacer(Modifier.height(Space.m))
            val words = state.words
            if (words == null) {
                PillButton("Show backup words", vm::revealWords, style = ButtonStyle.Outline, leading = HopIcons.Key, modifier = Modifier.padding(horizontal = Space.page).testTag("show-words"))
            } else {
                WordGrid(words)
                Row(Modifier.padding(horizontal = Space.page, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PillButton("Hide", vm::hideWords, style = ButtonStyle.Ink, small = true)
                    PillButton("Copy", {
                        copyText(context, words.joinToString(" "), "Hop backup")
                        vm.toast("Copied. Clear your clipboard after you've saved them.")
                    }, style = ButtonStyle.Outline, small = true)
                }
            }

            FeedSettings() // feed: Appearance, bookmarks, drafts, muted words, blocked accounts

            Section("Sync")
            SyncMode.entries.forEach { mode ->
                ChoiceRow(mode.title, mode.detail, selected = settings.syncMode == mode, testTag = "mode-${mode.name}") { vm.setMode(mode) }
            }
            SettingRow(
                title = "Run in the background",
                detail = if (batteryOk) "Allowed. Android won't put Hop to sleep while it relays." else "Android may pause Hop to save battery. Allow it so friends' posts keep moving.",
                trailing = { if (batteryOk) StatusText("Allowed") else PillButton("Allow", { requestBatteryExemption(context) }, small = true, style = ButtonStyle.Outline) },
            )
            if (Build.VERSION.SDK_INT >= 33) {
                SettingRow(
                    title = "Notifications",
                    detail = "Messages, replies and mentions while Hop is closed.",
                    trailing = {
                        if (notifOk) StatusText("On") else PillButton("Turn on", { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }, small = true, style = ButtonStyle.Outline)
                    },
                )
            }

            if (Build.VERSION.SDK_INT >= 34) {
                SettingRow(
                    title = "Incoming calls",
                    detail = if (fullScreenOk) "Calls ring full screen, even when your phone is locked."
                    else "Let calls ring full screen when your phone is locked. Otherwise they show as a notification.",
                    trailing = {
                        if (fullScreenOk) StatusText("On") else PillButton("Allow", { openFullScreenIntentSettings(context) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("allow-full-screen"))
                    },
                )
            }

            // chat
            Section("Chats")
            social.hop.ui.messages.ChatPrivacySettings()
            social.hop.ui.components.LinkPreviewSetting() // links: belongs under Privacy & safety

            Section("Pubs")
            Text(
                "A pub is an always-on Hop peer anyone can run. It keeps your posts moving while your friends' phones sleep. Pubs see what your friends can see, nothing private.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page),
            )
            Spacer(Modifier.height(Space.s))
            if (state.pubs.isEmpty()) {
                Text("No pubs yet.", style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.padding(horizontal = Space.page, vertical = 8.dp))
            }
            state.pubs.forEach { pub ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 8.dp).testTag("pub-row"), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(if (pub.connected) c.accent else c.tertiary, CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pub.name, style = HopTheme.type.callout, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pub.label + if (pub.connected) " · connected" else "",
                            style = HopTheme.type.caption,
                            color = c.secondary,
                            modifier = Modifier.testTag("pub-label-${pub.label}"),
                        )
                    }
                    Text("Remove", style = HopTheme.type.label, color = c.danger, modifier = Modifier.clickable { vm.removePub(pub.feed) }.padding(8.dp))
                }
            }
            SettingRow(
                title = "Use community pubs automatically",
                detail = "Also use up to two extra pubs that other pubs list, picked by how reliably they answer. They make delivery more robust.",
                trailing = {
                    Switch(
                        checked = state.autoPubs,
                        onCheckedChange = vm::setAutoPubs,
                        colors = SwitchDefaults.colors(checkedTrackColor = c.accent),
                        modifier = Modifier.testTag("auto-pubs"),
                    )
                },
            )
            AddPubField(vm::addPub)

            Section("This node")
            val st = state.status
            StatRow("Status", if (st?.online == true) "Online" else "Offline", dot = if (st?.online == true) c.accent else c.tertiary)
            StatRow("Peers connected", st?.peers?.toString() ?: "–")
            StatRow("Feeds replicated", st?.feeds?.toString() ?: "–")
            StatRow("Messages stored", st?.messages?.toString() ?: "–")
            NavRow("How reachable am I", "Your pubs, peers and how far your posts travel", tag = "settings-network") { nav.go(social.hop.ui.GrowthRoutes.NETWORK) } // growth
            NavRow("Storage", "${Format.bytes(state.storageBytes)} on this phone. Images, cache limit", tag = "settings-storage") { nav.go(social.hop.ui.Routes.STORAGE) }
            social.hop.ui.call.CallSettings() // calls: full-screen call permission (Android 14+)
            st?.relayUrl?.let { StatRow("Relay", it.substringAfter("://").trimEnd('/', '.')) }
            st?.nodeId?.let { id ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { copyText(context, id, "Hop node id"); vm.toast("Node id copied") }
                        .padding(horizontal = Space.page, vertical = 12.dp),
                ) {
                    Text("Node id", style = HopTheme.type.callout, color = c.secondary)
                    Text(id, style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace), color = c.text, modifier = Modifier.padding(top = 4.dp))
                }
            }

            if (BuildConfig.DEMO_AVAILABLE) {
                Section("Developer")
                SettingRow(
                    title = "Demo network",
                    detail = "An in-memory network of sample friends. Debug builds only. Switching restarts Hop.",
                    trailing = {
                        Switch(
                            checked = vm.isDemo,
                            onCheckedChange = { vm.setDemo(it, context) },
                            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
                        )
                    },
                )
                if (vm.isDemo) {
                    SettingRow(
                        title = "Incoming call",
                        detail = "Have Maya call you in a few seconds. Lock the phone to see it ring.",
                        trailing = { PillButton("Ring me", { vm.simulateCall() }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("demo-ring")) },
                    )
                }
            }

            Section("Support Hop")
            Text(
                "Hop runs on people, not servers. If you'd like to help, star the repo, send a fix, or host a pub so the network stays fast for everyone.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page),
            )
            Spacer(Modifier.height(Space.s))
            NavRow("Hop on GitHub", "github.com/nareshkarthigeyan/hop", tag = "settings-github") { openLink(context, REPO_URL) }
            NavRow("Host a pub", "One command on any always-on computer", tag = "settings-run-pub") { openLink(context, RUN_A_PUB_URL) }

            Section("About")
            social.hop.ui.update.UpdateSettings()
            NavRow("How Hop works", "Signed posts, two hops, and being good to each other", tag = "settings-guidelines") { nav.go(social.hop.ui.Routes.GUIDELINES) }
            if (vm.isDemo) StatRow("Mode", "Demo network")
            Text(
                "Hop has no servers. Posts are signed on your phone and carried friend to friend. Set in Inter, licensed under the SIL Open Font License.",
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m),
            )
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(Space.l))
    Hairline()
    Text(
        title.uppercase(),
        style = HopTheme.type.caption.copy(fontWeight = FontWeight.SemiBold, letterSpacing = androidx.compose.ui.unit.TextUnit(0.06f, androidx.compose.ui.unit.TextUnitType.Em)),
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.m),
    )
}

@Composable
private fun WordGrid(words: List<String>) {
    val c = HopTheme.colors
    Column(
        Modifier
            .padding(horizontal = Space.page)
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
            .padding(Space.l)
            .testTag("word-grid"),
    ) {
        words.chunked(3).forEachIndexed { row, chunk ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                chunk.forEachIndexed { col, w ->
                    Row(Modifier.weight(1f)) {
                        Text("${row * 3 + col + 1}".padStart(2, ' '), style = HopTheme.type.numeric, color = c.tertiary, modifier = Modifier.width(22.dp))
                        Text(w, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(title: String, detail: String, selected: Boolean, testTag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .padding(horizontal = Space.page, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 2.dp)
                .size(20.dp)
                .border(if (selected) 6.dp else 1.5.dp, if (selected) c.accent else c.tertiary, CircleShape),
        )
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(detail, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun NavRow(title: String, detail: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
            .padding(horizontal = Space.page, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(detail, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(Space.m))
        Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
    }
}

@Composable
private fun SettingRow(title: String, detail: String, trailing: @Composable () -> Unit) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            Text(detail, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(Space.m))
        trailing()
    }
}

@Composable
private fun StatusText(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(HopIcons.Check, null, Modifier.size(16.dp), tint = HopTheme.colors.text)
        Spacer(Modifier.width(4.dp))
        Text(text, style = HopTheme.type.label, color = HopTheme.colors.text)
    }
}

@Composable
private fun StatRow(label: String, value: String, dot: androidx.compose.ui.graphics.Color? = null) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.weight(1f))
        if (dot != null) {
            Box(Modifier.size(7.dp).background(dot, CircleShape))
            Spacer(Modifier.width(6.dp))
        }
        Text(value, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AddPubField(onAdd: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 11.dp)) {
            if (text.isEmpty()) Text("Add pub: invite (hop1.…) or node id (@…)", style = HopTheme.type.callout, color = c.tertiary)
            BasicTextField(text, { text = it }, singleLine = true, textStyle = HopTheme.type.callout.copy(color = c.text, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth().testTag("add-pub-field"))
        }
        Spacer(Modifier.width(Space.s))
        PillButton("Add", { onAdd(text); text = "" }, small = true, enabled = text.isNotBlank(), modifier = Modifier.testTag("add-pub"))
    }
}

internal const val REPO_URL = "https://github.com/nareshkarthigeyan/hop"
internal const val RUN_A_PUB_URL = "https://github.com/nareshkarthigeyan/hop/blob/main/docs/RUN_A_PUB.md"

private fun openLink(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun fullScreenCallsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 34 || context.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() != false

private fun openFullScreenIntentSettings(context: Context) {
    if (Build.VERSION.SDK_INT < 34) return
    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } }
}

private fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@SuppressLint("BatteryLife")
private fun requestBatteryExemption(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(direct) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
