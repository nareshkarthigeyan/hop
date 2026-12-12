package social.hop.ui.settings

import social.hop.platform.DeviceWords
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import social.hop.HopBuild
import social.hop.data.SyncMode
import social.hop.ui.LocalNavigator
import social.hop.ui.Routes
import social.hop.ui.avatar.Avatar
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.copyText
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

/** `settings/{section}`: one category of Settings. An unknown key shows the top-level list. */
@Composable
fun SettingsSectionScreen(key: String?) {
    when (SettingsSection.fromKey(key)) {
        SettingsSection.Account -> AccountSettings()
        SettingsSection.Devices -> DevicesScreen()
        SettingsSection.Privacy -> PrivacySettings()
        SettingsSection.Notifications -> NotificationSettings()
        SettingsSection.Appearance -> SettingsPage("Appearance", "settings-appearance") { AppearanceSettings() }
        SettingsSection.Jam -> JamSettings()
        SettingsSection.Network -> NetworkSettings()
        SettingsSection.About -> AboutSettings()
        SettingsSection.Advanced -> AdvancedSettings()
        null -> SettingsScreen()
    }
}

// ---- Jam --------------------------------------------------------------------

/** Who sees my Jams, offering to Jam what I'm playing, and background play. */
@Composable
private fun JamSettings() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    SettingsPage("Jam", "settings-jam") {
        SettingsHeader("Your Jams", first = true)
        val jamContainer = LocalAppContainer.current
        val jamPrefsScope = rememberCoroutineScope()
        SettingsSwitchRow(
            "Show my Jams to friends",
            "When you start a Jam of your own, your friends see what's playing on Home, your profile and your chat, and can join if you let them. Only friends can see it.",
            checked = settings.jamShowFriends,
            tag = "jam-show-friends",
        ) { v -> jamPrefsScope.launch { jamContainer.prefs.setJamShowFriends(v) } }
        social.hop.ui.jam.ContinueJamSetting() // jam (#116)
        if (social.hop.Edition.jamBackgroundPlay) {
            val container = jamContainer
            val jamScope = jamPrefsScope
            SettingsSwitchRow(
                "Keep playing in the background",
                "A Jam goes on with Hop in the background or the screen locked, with its controls in the notification and on the lock screen. Off: it pauses on ${DeviceWords.thisDevice} when Hop is hidden, unless it's in a picture-in-picture window.",
                checked = settings.jamBackground,
                tag = "jam-background",
            ) { v -> jamScope.launch { container.prefs.setJamBackground(v) } }
        }

        SettingsHeader("Music")
        SettingsNavRow("Music", "Saved songs, playlists and what your Jams played", tag = "settings-jam-music", icon = HopIcons.Note) { nav.go(social.hop.ui.jam.MusicRoutes.LIBRARY) }
    }
}

// ---- Account ----------------------------------------------------------------

@Composable
private fun AccountSettings() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalPlatformContext.current
    val c = HopTheme.colors

    // Backup words never appear in screenshots or the recents thumbnail.
    val showingWords = state.words != null
    social.hop.ui.common.KeepOffScreenshots(showingWords)

    SettingsPage("Account", "settings-account") {
        SettingsHeader("Profile", first = true)
        state.me?.let { me ->
            Row(Modifier.padding(horizontal = Space.page, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                Avatar(me, 56.dp)
                Spacer(Modifier.width(Space.m))
                Column {
                    Text(me.name, style = HopTheme.type.title, color = c.text)
                    Text("@${me.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary)
                }
            }
        }
        SettingsNavRow("Edit profile", "Name, photo, bio, privacy and layout", tag = "settings-edit-profile") { nav.go(Routes.EDIT_PROFILE) }

        // multi-device (#126): a linked device has no account key, so no backup words and no
        // deleting the account here; both are on the main device.
        val backend = social.hop.ui.common.LocalAppContainer.current.backend
        val linked by androidx.compose.runtime.produceState(false, backend) { value = runCatching { backend.isLinkedDevice() }.getOrDefault(false) }
        if (linked) {
            SettingsFootnote(
                "${DeviceWords.thisDeviceCap} is linked to your account on your main device. Backup words and deleting the account are there.",
                Modifier.padding(top = Space.m).testTag("linked-account-note"),
            )
        } else {
        SettingsHeader("Backup words")
        SettingsFootnote("You are a key pair on ${DeviceWords.thisDevice}. There's no password and no account to recover: these 24 words are the only backup.")
        BackupWarning()
        val words = state.words
        if (words == null) {
            PillButton(
                "Show backup words",
                vm::revealWords,
                style = ButtonStyle.Outline,
                leading = HopIcons.Key,
                modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s).testTag("show-words"),
            )
        } else {
            var revealed by remember(words) { mutableStateOf(false) }
            WordGrid(words, revealed) { revealed = true }
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Hide", vm::hideWords, style = ButtonStyle.Ink, small = true, modifier = Modifier.weight(1f))
                PillButton(
                    "Copy",
                    {
                        social.hop.ui.backup.WordsVault.copy(context, words)
                        vm.toast("Copied. Paste them somewhere private; the clipboard clears in a minute.")
                    },
                    style = ButtonStyle.Outline,
                    small = true,
                    enabled = revealed,
                    modifier = Modifier.weight(1f),
                )
                val activity = social.hop.platform.LocalPlatformActivity.current
                if (social.hop.ui.backup.WordsVault.available && activity != null) {
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    PillButton(
                        "Save to password manager",
                        {
                            scope.launch {
                                val handle = state.me?.handle.orEmpty()
                                when (social.hop.ui.backup.WordsVault.save(activity, handle, words)) {
                                    social.hop.ui.backup.WordsVault.Outcome.Saved -> vm.toast("Saved to your password manager.")
                                    social.hop.ui.backup.WordsVault.Outcome.Cancelled -> Unit
                                    else -> vm.toast("Couldn't reach a password manager. Copy them instead.")
                                }
                            }
                        },
                        style = ButtonStyle.Outline,
                        small = true,
                        enabled = revealed,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        }
        SettingsFootnote("Your node id and other technical details are in Advanced.", Modifier.padding(top = Space.m))

        // multi-device (#126)
        SettingsHeader("Devices")
        SettingsNavRow("Devices", "Use Hop on a computer, tablet or another phone", tag = "settings-devices") { nav.go(SettingsRoutes.DEVICES) }
        // A linked computer signs out in Devices (the main device is told).
        if (social.hop.Edition.store == social.hop.Edition.STORE_DESKTOP && !linked) ThisComputer()

        // account: delete account.
        if (!linked) {
            SettingsHeader("Delete account")
            SettingsDestructiveRow(
                "Delete account",
                "Deletes your posts, removes all your friends and erases Hop from ${DeviceWords.thisDevice}",
                tag = "settings-delete-account",
            ) { nav.go(SettingsRoutes.DELETE_ACCOUNT) }
        }
    }
}

/** Shown before and beside the backup words, wherever they can be seen or copied. */
@Composable
internal fun BackupWarning() {
    SettingsWarningCard(
        title = "These words are your account",
        body = "Anyone with them can post, message and call as you, forever. Hop can't reset or recover them. " +
            "Keep them in your password manager or somewhere offline. Never share them, not even with Hop.",
        modifier = Modifier.testTag("backup-warning"),
    )
}

/** The 24 words, masked and blurred until tapped. */
@Composable
internal fun WordGrid(words: List<String>, revealed: Boolean, onReveal: () -> Unit) {
    val c = HopTheme.colors
    Box(
        Modifier
            .padding(horizontal = Space.page, vertical = Space.s)
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(14.dp))
            .then(
                if (revealed) Modifier
                else Modifier
                    .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button, onClick = onReveal)
                    .semantics { contentDescription = "Tap to reveal your backup words" },
            )
            .testTag("word-grid"),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.fillMaxWidth().padding(Space.l).then(if (revealed) Modifier else Modifier.blur(8.dp))) {
            words.chunked(3).forEachIndexed { row, chunk ->
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    chunk.forEachIndexed { col, w ->
                        Row(Modifier.weight(1f)) {
                            Text("${row * 3 + col + 1}".padStart(2, ' '), style = HopTheme.type.numeric, color = c.tertiary, modifier = Modifier.width(22.dp))
                            // Masked as well as blurred: blur needs Android 12, the mask works everywhere.
                            Text(if (revealed) w else "••••••", style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text)
                        }
                    }
                }
            }
        }
        if (!revealed) {
            Row(
                Modifier.background(c.background, CircleShape).border(1.dp, c.hairline, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HopIcons.Lock, null, Modifier.size(16.dp), tint = c.text)
                Spacer(Modifier.width(Space.xs))
                Text("Tap to reveal", style = HopTheme.type.label, color = c.text)
            }
        }
    }
}

// ---- Privacy & safety -------------------------------------------------------

@Composable
private fun PrivacySettings() {
    val local by LocalAppContainer.current.feedLocal.state.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    SettingsPage("Privacy & safety", "settings-privacy") {
        SettingsHeader("Chats", first = true)
        social.hop.ui.messages.ChatPrivacySettings() // chat: read receipts ("Seen")
        social.hop.ui.components.LinkPreviewSetting() // links: pref `link_previews`, default on
        social.hop.ui.money.ExchangeRatesSetting() // money lane (#95): rates for splits, default on

        SettingsHeader("Media")
        val container = LocalAppContainer.current
        val shotScope = rememberCoroutineScope()
        val blockShots by container.blockPhotoScreenshots.collectAsStateWithLifecycle()
        SettingsSwitchRow(
            "Block screenshots of media",
            "While a media post is on screen, screenshots and screen recording are blocked, and Hop's preview in the app switcher is blank. Pictures attached to posts and chats aren't affected. It can't stop someone photographing your screen.",
            checked = blockShots,
            tag = "block-screenshots",
        ) { v -> shotScope.launch { container.prefs.setBlockPhotoScreenshots(v) } }

        SettingsHeader("Calls")
        SettingsActionRow("Who can call you", "Your friends: people you added who added you back.", Modifier.testTag("settings-who-can-call")) {}

        SettingsHeader("Muting and blocking")
        SettingsNavRow("Muted words", count(local.mutedWords.size, "word", "Hide posts that mention them"), tag = "settings-muted") { nav.go(Routes.MUTED_WORDS) }
        SettingsNavRow("Blocked accounts", count(local.blocked.size, "account", "Nobody blocked"), tag = "settings-blocked") { nav.go(Routes.BLOCKED) }
        val feedLocal = LocalAppContainer.current.feedLocal
        SettingsSwitchRow(
            "Show deleted posts",
            "Off: posts their authors deleted are left out, with no \u201cdeleted\u201d placeholder.",
            checked = local.showDeleted,
            tag = "show-deleted",
        ) { v -> feedLocal.setShowDeleted(v) }
        SettingsFootnote("These lists are kept on ${DeviceWords.thisDevice}.")
    }
}

// ---- Notifications ----------------------------------------------------------

@Composable
private fun NotificationSettings() {
    val context = LocalPlatformContext.current
    val container = LocalAppContainer.current
    val muted by container.chatPrefs.muted.collectAsStateWithLifecycle()
    var notifOk by remember { mutableStateOf(notificationsAllowed(context)) }
    var fullScreenOk by remember { mutableStateOf(fullScreenCallsAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        notifOk = notificationsAllowed(context)
        fullScreenOk = fullScreenCallsAllowed(context)
        onPauseOrDispose { }
    }
    val notifLauncher = social.hop.platform.rememberPermissionRequest() { notifOk = it }

    SettingsPage("Notifications", "settings-notifications") {
        SettingsHeader("On ${DeviceWords.thisDevice}", first = true)
        if (social.hop.platform.sdkInt >= 33) {
            SettingsActionRow("Notifications", "Messages, replies and mentions while Hop is closed.") {
                if (notifOk) SettingsStatus("On") else PillButton("Turn on", { notifLauncher.launch(social.hop.platform.Permissions.POST_NOTIFICATIONS) }, small = true, style = ButtonStyle.Outline)
            }
        } else {
            SettingsFootnote("Hop notifies you of messages, replies and mentions while it's closed. Turn them off in Android's settings for Hop.")
        }
        if (social.hop.platform.sdkInt >= 34) {
            // calls: this row replaces ui/call CallSettings() here (the same "allow full-screen
            // calls" action under the same condition, which showed twice). New call settings from
            // ui/call go in this group.
            SettingsActionRow(
                "Incoming calls",
                if (fullScreenOk) "Calls ring full screen, even when ${DeviceWords.yourDevice} is locked."
                else "Let calls ring full screen when ${DeviceWords.yourDevice} is locked. Otherwise they show as a notification.",
            ) {
                if (fullScreenOk) SettingsStatus("On") else PillButton("Allow", { openFullScreenIntentSettings(context) }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("allow-full-screen"))
            }
        }

        SoundSettings()

        SettingsHeader("Chats")
        SettingsActionRow("Muted chats", "Mute or unmute a chat from its menu in Messages.", Modifier.testTag("settings-muted-chats")) {
            Text(if (muted.isEmpty()) "None" else muted.size.toString(), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = HopTheme.colors.secondary)
        }
    }
}

// ---- Network & data ---------------------------------------------------------

@Composable
private fun NetworkSettings() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val context = LocalPlatformContext.current
    val c = HopTheme.colors
    var batteryOk by remember { mutableStateOf(social.hop.platform.ignoringBatteryOptimizations(context)) }
    LifecycleResumeEffect(Unit) {
        batteryOk = social.hop.platform.ignoringBatteryOptimizations(context)
        vm.refresh()
        onPauseOrDispose { }
    }

    SettingsPage("Network & data", "settings-network-data") {
        SettingsHeader("Sync", first = true)
        SyncMode.entries.forEach { mode ->
            SettingsChoiceRow(mode.title, mode.detail, selected = settings.syncMode == mode, tag = "mode-${mode.name}") { vm.setMode(mode) }
        }
        SettingsActionRow(
            "Run in the background",
            if (batteryOk) "Allowed. Android won't put Hop to sleep while it relays." else "Android may pause Hop to save battery. Allow it so friends' posts keep moving.",
        ) { if (batteryOk) SettingsStatus("Allowed") else PillButton("Allow", { requestBatteryExemption(context) }, small = true, style = ButtonStyle.Outline) }

        SettingsHeader("Pubs")
        SettingsFootnote("A pub is an always-on Hop peer anyone can run. It keeps your posts moving while your friends' phones sleep. Pubs see what your friends can see, nothing private.")
        if (state.pubs.isEmpty()) {
            Text("No pubs yet.", style = HopTheme.type.callout, color = c.tertiary, modifier = Modifier.padding(horizontal = Space.page, vertical = Space.s))
        }
        state.pubs.forEach { pub ->
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s).testTag("pub-row"), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).background(if (pub.connected) c.accent else c.tertiary, CircleShape))
                Spacer(Modifier.width(Space.m))
                Column(Modifier.weight(1f)) {
                    Text(pub.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        pub.label + if (pub.connected) " · connected" else "",
                        style = HopTheme.type.caption,
                        color = c.secondary,
                        modifier = Modifier.testTag("pub-label-${pub.label}"),
                    )
                }
                Text(
                    "Remove",
                    style = HopTheme.type.label,
                    color = c.danger,
                    modifier = Modifier.clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button) { vm.removePub(pub.feed) }.padding(Space.s),
                )
            }
        }
        AddPubField(vm::addPub)
        SettingsSwitchRow(
            "Use community pubs automatically",
            "Also use up to two extra pubs that other pubs list, picked by how reliably they answer. They make delivery more robust.",
            checked = state.autoPubs,
            tag = "auto-pubs",
            onChange = vm::setAutoPubs,
        )

        SettingsHeader("Reach and storage")
        SettingsNavRow("How reachable am I", "Your pubs, peers and how far your posts travel", tag = "settings-network") { nav.go(social.hop.ui.GrowthRoutes.NETWORK) } // growth
        SettingsNavRow("Storage", "Images and the cache limit", tag = "settings-storage", value = Format.bytes(state.storageBytes)) { nav.go(Routes.STORAGE) }
    }
}

@Composable
private fun AddPubField(onAdd: (String) -> Unit) {
    val c = HopTheme.colors
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).border(1.dp, c.hairline, RoundedCornerShape(12.dp)).padding(horizontal = Space.m, vertical = 11.dp)) {
            if (text.isEmpty()) Text("Add pub: invite (hop1.…) or node id (@…)", style = HopTheme.type.callout, color = c.tertiary)
            BasicTextField(text, { text = it }, singleLine = true, textStyle = HopTheme.type.callout.copy(color = c.text, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth().testTag("add-pub-field"))
        }
        Spacer(Modifier.width(Space.s))
        PillButton("Add", { onAdd(text); text = "" }, small = true, enabled = text.isNotBlank(), modifier = Modifier.testTag("add-pub"))
    }
}

// ---- About & support --------------------------------------------------------

@Composable
private fun rememberContributors(): List<Contributor>? {
    val context = LocalPlatformContext.current
    val list by produceState<List<Contributor>?>(null) { value = withContext(Dispatchers.IO) { Contributors.load(context) } }
    return list
}

@Composable
private fun AboutSettings() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val nav = LocalNavigator.current
    val context = LocalPlatformContext.current
    val contributors = rememberContributors()

    SettingsPage("About & support", "settings-about") {
        SettingsHeader("Hop", first = true)
        SettingsValueRow("Version", HopBuild.versionName)
        if (vm.isDemo) SettingsValueRow("Mode", "Demo network")
        SettingsNavRow("How Hop works", "Signed posts, two hops, and being good to each other", tag = "settings-guidelines") { nav.go(Routes.GUIDELINES) }
        SettingsNavRow("Get support", "Report a problem or ask a question on GitHub", tag = "settings-support") { openLink(context, SUPPORT_URL) }
        SettingsNavRow("Privacy policy", "What Hop keeps, where, and how to delete it", tag = "settings-privacy-policy") { openLink(context, PRIVACY_URL) }
        SettingsNavRow("Website", "hop.nareshkarthigeyan.com", tag = "settings-website") { openLink(context, WEBSITE_URL) }
        SettingsNavRow("What you agreed to", "The five points you accepted before entering Hop", tag = "settings-consent") { nav.go(SettingsRoutes.CONSENT) }
        if (HopBuild.debug) {
            SettingsNavRow("Mascot gallery", "Debug builds: every pose and 40 avatars", tag = "settings-mascot-gallery") { nav.go(SettingsRoutes.MASCOT_GALLERY) }
        }

        SettingsHeader("Credits")
        SettingsFootnote("Hop is built in the open by these people. Thank you for every line, fix and idea.")
        contributors?.take(Contributors.PREVIEW)?.forEach { ContributorRow(it) }
        if (contributors != null && contributors.size > Contributors.PREVIEW) {
            SettingsNavRow("Show all ${contributors.size}", tag = "settings-credits-all") { nav.go(SettingsRoutes.CONTRIBUTORS) }
        }
        ContributeFooter()

        SettingsHeader("Support Hop")
        SettingsFootnote("Hop runs on people, not servers. If you'd like to help, star the repo, send a fix, or host a pub so the network stays fast for everyone.")
        SettingsNavRow("Source code", "github.com/nareshkarthigeyan/hop", tag = "settings-github") { openLink(context, REPO_URL) }
        SettingsNavRow("Host a pub", "One command on any always-on computer", tag = "settings-run-pub") { openLink(context, RUN_A_PUB_URL) }

        SettingsHeader("Licences")
        SettingsNavRow("Licence", "Hop is free software under the GNU GPL v3", tag = "settings-licence") { openLink(context, LICENCE_URL) }
        SettingsNavRow(
            "Everything Hop bundles",
            "Trivia questions, Hop Words' word lists and the Inter typeface, with their licences",
            tag = "settings-licences-all",
        ) { nav.go(SettingsRoutes.LICENCES) }
        SettingsFootnote("Hop has no servers. Posts are signed on ${DeviceWords.yourDevice} and carried friend to friend. Set in Inter, licensed under the SIL Open Font License.")
    }
}

/** `settingsLicences`: every work Hop bundles from someone else, and its licence text. */
@Composable
fun LicencesScreen() {
    SettingsPage("Licences", "settings-licences") {
        SettingsFootnote(
            "Hop itself is free software under the GNU GPL v3. The parts below come from other people and keep their own licences. Every licence text ships inside the app, so this page works offline.",
            Modifier.padding(top = Space.m),
        )
        Spacer(Modifier.size(Space.s))
        Licences.all.forEach { LicenceRow(it) }
    }
}

/** One bundled work. Tapping it shows the licence text the APK carries. */
@Composable
private fun LicenceRow(licence: Licence) {
    val context = LocalPlatformContext.current
    val c = HopTheme.colors
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button) { open = !open }
            .padding(horizontal = Space.page, vertical = Space.m)
            .testTag("settings-licence-${licence.id}"),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(licence.title, style = HopTheme.type.headline, color = c.text)
                Text(licence.covers, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = Space.xxs))
                Text(licence.credit, style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.padding(top = Space.xs))
            }
            Spacer(Modifier.width(Space.s))
            Icon(HopIcons.Chevron, null, Modifier.size(18.dp).rotate(if (open) 90f else 0f), tint = c.tertiary)
        }
        if (open) {
            val url = licence.url
            if (url != null) {
                Text(
                    url,
                    style = HopTheme.type.label,
                    color = c.text,
                    modifier = Modifier
                        .padding(top = Space.m)
                        .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button) { openLink(context, url) }
                        .testTag("settings-licence-source-${licence.id}"),
                )
            }
            val body by produceState<String?>(null, licence.asset) {
                value = withContext(Dispatchers.IO) { Licences.text(context, licence) }
            }
            Text(
                body ?: "Loading…",
                style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                color = c.secondary,
                modifier = Modifier.padding(top = Space.m).testTag("settings-licence-text-${licence.id}"),
            )
        }
    }
}

/** `settingsContributors`: everyone in Credits. */
@Composable
fun ContributorsScreen() {
    val contributors = rememberContributors()
    SettingsPage("Credits", "settings-contributors") {
        SettingsFootnote("Hop is built in the open by these people. Thank you for every line, fix and idea.", Modifier.padding(top = Space.m))
        Spacer(Modifier.size(Space.s))
        contributors?.forEach { ContributorRow(it) }
        ContributeFooter()
    }
}

@Composable
private fun ContributorRow(person: Contributor) {
    val context = LocalPlatformContext.current
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button) { openLink(context, person.profileUrl) }
            .padding(horizontal = Space.page, vertical = 10.dp)
            .testTag("contributor-${person.login}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Their GitHub picture when the build bundled one (scripts/contributors.sh), else a generated avatar.
        val photo by produceState<ByteArray?>(null, person.login) {
            value = withContext(Dispatchers.IO) { Contributors.avatar(context, person.login) }
        }
        val seed = remember(person.login) { Contributors.seed(person.login) }
        Avatar(seed, photo, 40.dp, Modifier.testTag("contributor-avatar-${person.login}"))
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(person.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("@${person.login}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(Space.m))
        Text(Contributors.caption(person), style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"), color = c.tertiary)
    }
}

@Composable
private fun ContributeFooter() {
    val context = LocalPlatformContext.current
    SettingsNavRow("Want your name here?", "Contribute on GitHub", tag = "settings-contribute") { openLink(context, REPO_URL) }
}

// ---- Advanced ---------------------------------------------------------------

@Composable
private fun AdvancedSettings() {
    val vm = hopViewModel { SettingsViewModel(it) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalPlatformContext.current
    val c = HopTheme.colors
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }

    SettingsPage("Advanced", "settings-advanced") {
        SettingsFootnote("Technical details about ${DeviceWords.thisDevice}'s node. Handy when you report a problem.", Modifier.padding(top = Space.m))

        SettingsHeader("This node")
        val st = state.status
        SettingsValueRow("Status", if (st?.online == true) "Online" else "Offline", dot = if (st?.online == true) c.accent else c.tertiary)
        SettingsValueRow("Peers connected", st?.peers?.toString() ?: "–")
        SettingsValueRow("Feeds replicated", st?.feeds?.toString() ?: "–")
        SettingsValueRow("Messages stored", st?.messages?.toString() ?: "–")
        st?.relayUrl?.let { SettingsValueRow("Relay", it.substringAfter("://").trimEnd('/', '.')) }

        SettingsHeader("Identity")
        st?.nodeId?.let { id ->
            SettingsValueRow("Node id", id, mono = true, tag = "settings-node-id") {
                copyText(context, id, "Hop node id")
                vm.toast("Node id copied")
            }
            SettingsFootnote("Your public id. Safe to share: tap to copy. It is not your backup words.")
        }

        if (HopBuild.demoAvailable) {
            SettingsHeader("Developer")
            SettingsSwitchRow(
                "Demo network",
                "An in-memory network of sample friends. Debug builds only. Switching restarts Hop.",
                checked = vm.isDemo,
                tag = null,
            ) { vm.setDemo(it, context) }
            if (vm.isDemo) {
                SettingsActionRow("Incoming call", "Have Maya call you in a few seconds. Lock the ${DeviceWords.noun} to see it ring.") {
                    PillButton("Ring me", { vm.simulateCall() }, small = true, style = ButtonStyle.Outline, modifier = Modifier.testTag("demo-ring"))
                }
            }
        }
    }
}

/**
 * Desktop only: one account per device until multi-device (#126) lands, and Sign out. From
 * Swaroop's desktop app (#18): its warning and its sign-out, which erases this computer's copy
 * (the account lives on in the backup words and on friends' devices) and starts over.
 */
@Composable
private fun ThisComputer() {
    val context = LocalPlatformContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val c = HopTheme.colors
    var confirm by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    SettingsHeader("This computer")
    // multi-device (#126): linking replaced the old "one device at a time" warning. Restoring the
    // same backup words on two devices still doesn't work: say so, briefly.
    SettingsFootnote(
        "To use your account here and on another device, link them in Devices. Don't restore the same backup words on two devices.",
        Modifier.testTag("same-words-note"),
    )
    SettingsDestructiveRow(
        "Sign out",
        "Removes the account, feeds and messages from this computer. Nothing is deleted from the network: your backup words bring it all back.",
        tag = "settings-sign-out",
    ) { confirm = true }
    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = c.surface,
            title = { Text("Sign out of this computer?", style = HopTheme.type.title, color = c.text) },
            text = { Text("Make sure your backup words are saved first: they are the only way back in.", style = HopTheme.type.callout, color = c.secondary) },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = { confirm = false; scope.launch { social.hop.platform.appDataWiper(context).wipeAndRestart() } },
                    modifier = Modifier.testTag("sign-out-confirm"),
                ) { Text("Sign out", color = c.danger, style = HopTheme.type.label) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text("Cancel", color = c.text, style = HopTheme.type.label) } },
        )
    }
}
