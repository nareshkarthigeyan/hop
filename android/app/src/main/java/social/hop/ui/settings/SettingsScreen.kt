package social.hop.ui.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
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
import social.hop.ui.LocalNavigator
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.friendly
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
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

/** The top-level Settings screen: who you are, a search box, and the categories. */
@Composable
fun SettingsScreen() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val container = LocalAppContainer.current
    val local by container.feedLocal.state.collectAsStateWithLifecycle()
    val update by container.updates.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors
    var query by rememberSaveable { mutableStateOf("") }
    val gates = rememberSettingsGates(vm.isDemo)
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }

    Column(Modifier.fillMaxSize().background(c.background).testTag("settings")) {
        HopTopBar("Settings", onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            SettingsSearchField(query, { query = it })
            // Updates first: the thing people most often come to Settings for.
            // While searching it stays only for a query about updates.
            if (query.isBlank() || aboutUpdates(query)) {
                social.hop.ui.update.UpdateSettings()
                SettingsGroupGap()
            }
            if (query.isNotBlank()) {
                val results = SettingsIndex.search(query, gates)
                if (results.isEmpty() && !aboutUpdates(query)) {
                    SettingsFootnote("No settings match \"${query.trim()}\".", Modifier.padding(vertical = Space.m).testTag("settings-no-results"))
                }
                results.forEach { e ->
                    SettingsNavRow(e.title, e.breadcrumb, tag = "settings-result-${e.id}") { nav.go(SettingsIndex.routeOf(e)) }
                }
                return@Column
            }

            state.me?.let { me ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, ripple()) { nav.go(SettingsRoutes.section(SettingsSection.Account)) }
                        .padding(horizontal = Space.page, vertical = Space.m)
                        .testTag("settings-profile"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(me, 52.dp)
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text(me.name, style = HopTheme.type.title, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("@${me.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(HopIcons.Chevron, null, Modifier.size(18.dp), tint = c.tertiary)
                }
                SettingsGroupGap()
            }

            SettingsIndex.groups.forEachIndexed { i, group ->
                if (i > 0) SettingsGroupGap()
                group.forEach { section ->
                    SettingsNavRow(
                        section.title,
                        section.summary,
                        tag = "settings-section-${section.key}",
                        icon = section.icon,
                    ) { nav.go(SettingsRoutes.section(section)) }
                }
                if (i == 1) {
                    // Bookmarks and Drafts are lists, not settings: they open straight away.
                    SettingsGroupGap()
                    SettingsNavRow("Bookmarks", count(local.bookmarks.size, "post", "Posts you bookmark"), tag = "settings-bookmarks", icon = HopIcons.Bookmark) { nav.go(social.hop.ui.Routes.BOOKMARKS) }
                    SettingsNavRow("Drafts", count(local.drafts.size, "draft", "Posts you left unsent"), tag = "settings-drafts", icon = HopIcons.Pen) { nav.go(social.hop.ui.Routes.DRAFTS) }
                    SettingsNavRow("Money", "Bills you split, and who owes whom", tag = "settings-money", icon = HopIcons.Storage) { nav.go(social.hop.ui.Routes.MONEY) } // money lane (#95)
                    SettingsNavRow("Jam library", "Saved videos, playlists and what your Jams played", tag = "settings-music", icon = HopIcons.Note) { nav.go(social.hop.ui.jam.MusicRoutes.LIBRARY) } // jam (#125)
                }
            }
            Text(
                "Hop ${update.current}" + if (vm.isDemo) " · demo network" else "",
                style = HopTheme.type.caption,
                color = c.tertiary,
                modifier = Modifier.padding(horizontal = Space.page, vertical = Space.l),
            )
        }
    }
}

private val UPDATE_WORDS = listOf("update", "version", "upgrade", "release")

/** True when a settings search is looking for the update row ("upd", "version"). */
internal fun aboutUpdates(query: String): Boolean {
    val q = query.trim().lowercase()
    return q.isNotEmpty() && UPDATE_WORDS.any { it.startsWith(q) || q.startsWith(it) }
}

/** Which gated rows this phone shows (see [SettingsGate]). */
@Composable
internal fun rememberSettingsGates(isDemo: Boolean): Set<SettingsGate> = remember(isDemo) {
    buildSet {
        if (Build.VERSION.SDK_INT >= 33) add(SettingsGate.Api33)
        if (Build.VERSION.SDK_INT >= 34) add(SettingsGate.Api34)
        if (BuildConfig.DEMO_AVAILABLE) add(SettingsGate.DemoBuild)
        if (isDemo) add(SettingsGate.DemoOn)
        if (social.hop.Edition.jamBackgroundPlay) add(SettingsGate.JamBackground)
    }
}

internal val SettingsSection.icon: ImageVector
    get() = when (this) {
        SettingsSection.Account -> HopIcons.Key
        SettingsSection.Privacy -> HopIcons.Lock
        SettingsSection.Notifications -> HopIcons.Bell
        SettingsSection.Appearance -> HopIcons.Palette
        SettingsSection.Network -> HopIcons.Storage
        SettingsSection.About -> HopIcons.Info
        SettingsSection.Advanced -> HopIcons.Settings
    }

@Composable
private fun SettingsSearchField(value: String, onValue: (String) -> Unit) {
    val c = HopTheme.colors
    val focus = LocalFocusManager.current
    Row(
        Modifier
            .padding(horizontal = Space.page, vertical = Space.s)
            .fillMaxWidth()
            .height(40.dp)
            .background(c.raised, CircleShape)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Search, null, Modifier.size(18.dp), tint = c.secondary)
        Spacer(Modifier.width(Space.s))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("Search settings", style = HopTheme.type.callout, color = c.tertiary)
            BasicTextField(
                value = value,
                onValueChange = onValue,
                singleLine = true,
                textStyle = HopTheme.type.callout.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().testTag("settings-search"),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                HopIcons.Close, "Clear",
                Modifier.size(18.dp).clickable(remember { MutableInteractionSource() }, null) { onValue("") },
                tint = c.secondary,
            )
        }
    }
}

internal const val REPO_URL = "https://github.com/nareshkarthigeyan/hop"
internal const val RUN_A_PUB_URL = "https://github.com/nareshkarthigeyan/hop/blob/main/docs/RUN_A_PUB.md"
// About & support links.
internal const val SUPPORT_URL = "https://github.com/nareshkarthigeyan/hop/issues"
internal const val WEBSITE_URL = "https://hop.nareshkarthigeyan.com"
internal const val PRIVACY_URL = "https://hop.nareshkarthigeyan.com/privacy"
internal const val LICENCE_URL = "https://github.com/nareshkarthigeyan/hop/blob/main/LICENSE"

internal fun openLink(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

internal fun fullScreenCallsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 34 || context.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() != false

internal fun openFullScreenIntentSettings(context: Context) {
    if (Build.VERSION.SDK_INT < 34) return
    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } }
}

internal fun notificationsAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@SuppressLint("BatteryLife")
internal fun requestBatteryExemption(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(direct) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }
}
