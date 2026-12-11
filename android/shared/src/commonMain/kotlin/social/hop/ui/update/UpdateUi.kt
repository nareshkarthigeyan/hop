package social.hop.ui.update

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.update.Installer
import social.hop.update.NoteBlock
import social.hop.update.ReleaseNotes
import social.hop.update.UpdateState
import social.hop.util.Format

/** Small persimmon dot for "an update is waiting". */
@Composable
fun UpdateDot(modifier: Modifier = Modifier) {
    val updates = LocalAppContainer.current.updates
    val state by updates.state.collectAsStateWithLifecycle()
    if (state.available != null) Box(modifier.size(7.dp).background(HopTheme.colors.accent, CircleShape).testTag("update-dot"))
}

/** The calm card at the top of Home. */
@Composable
fun UpdateCard(modifier: Modifier = Modifier) {
    val updates = LocalAppContainer.current.updates
    val state by updates.state.collectAsStateWithLifecycle()
    val r = state.available ?: return
    val c = HopTheme.colors
    if (!state.showCard && state.phase == UpdateState.Phase.Idle) {
        // After "Later" the update stays on Home as one quiet line, until it's installed.
        Row(
            modifier
                .fillMaxWidth()
                .clickable { updates.reopen() }
                .padding(horizontal = Space.page, vertical = 10.dp)
                .testTag("update-slim"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).background(c.accent, CircleShape))
            Spacer(Modifier.width(Space.s))
            Text("Hop ${r.version} is ready", style = HopTheme.type.label, color = c.text, modifier = Modifier.weight(1f))
            Text("Update", style = HopTheme.type.label, color = c.accentText)
        }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier
            .padding(horizontal = Space.page, vertical = Space.s)
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
            .background(c.surface, RoundedCornerShape(16.dp))
            .padding(Space.l)
            .animateContentSize()
            .testTag("update-card"),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(c.accent, CircleShape))
            Spacer(Modifier.width(Space.s))
            Text("Hop ${r.version} is ready", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
        }
        val blocks = remember(r.notes) { ReleaseNotes.parse(r.notes) }
        if (blocks.isNotEmpty()) {
            Spacer(Modifier.height(Space.s))
            Notes(blocks, if (expanded) Int.MAX_VALUE else 3, Modifier.heightIn(max = if (expanded) 280.dp else 120.dp))
            if (blocks.size > 3 && !expanded) {
                Text("More", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.padding(top = 4.dp).clickable { expanded = true }.padding(vertical = 4.dp).testTag("update-more"))
            }
        }
        Spacer(Modifier.height(Space.m))
        UpdateActions(state, onLater = updates::later)
    }
}

@Composable
private fun Notes(blocks: List<NoteBlock>, max: Int, modifier: Modifier) {
    val c = HopTheme.colors
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks.take(max).forEach { b ->
            when (b) {
                is NoteBlock.Heading -> Text(b.text, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, modifier = Modifier.padding(top = 2.dp))
                is NoteBlock.Bullet -> Row {
                    Text("·", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.width(12.dp))
                    Text(b.text, style = HopTheme.type.callout, color = c.secondary)
                }
                is NoteBlock.Paragraph -> Text(b.text, style = HopTheme.type.callout, color = c.secondary)
            }
        }
    }
}

/** Update / Later, progress, the unknown-apps step and errors. Shared by the card and Settings. */
@Composable
fun UpdateActions(state: UpdateState, onLater: (() -> Unit)?) {
    val updates = LocalAppContainer.current.updates
    val context = LocalContext.current
    val c = HopTheme.colors
    LifecycleResumeEffect(state.phase) {
        // Back from "Install unknown apps": carry on if it was allowed.
        if (social.hop.Edition.updater && state.phase == UpdateState.Phase.NeedsPermission && Installer.canInstall(context)) {
            updates.permissionHandled()
            updates.update()
        }
        onPauseOrDispose { }
    }
    when (state.phase) {
        UpdateState.Phase.Downloading, UpdateState.Phase.Verifying, UpdateState.Phase.Installing -> {
            val label = when (state.phase) {
                UpdateState.Phase.Downloading -> state.progress?.let { "Downloading… ${(it * 100).toInt()}%" } ?: "Downloading…"
                UpdateState.Phase.Verifying -> "Checking the download…"
                else -> "Opening the installer…"
            }
            Text(label, style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.secondary, modifier = Modifier.testTag("update-progress"))
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(3.dp).background(c.hairline, CircleShape)) {
                Box(Modifier.fillMaxWidth(state.progress ?: 1f).height(3.dp).background(if (state.progress == null) c.secondary else c.text, CircleShape))
            }
        }
        UpdateState.Phase.NeedsPermission -> {
            Text(
                "Android asks you to allow Hop to install apps once. Hop only installs its own updates, signed with the same key.",
                style = HopTheme.type.callout,
                color = c.secondary,
            )
            Spacer(Modifier.height(Space.s))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Open settings", { if (social.hop.Edition.updater) runCatching { context.startActivity(Installer.unknownSourcesIntent(context)) } }, small = true, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("update-allow"))
                PillButton("Not now", updates::permissionHandled, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f))
            }
        }
        UpdateState.Phase.Idle -> {
            state.error?.let {
                Text(it, style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(bottom = Space.s).testTag("update-error"))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Update", updates::update, small = true, style = ButtonStyle.Ink, modifier = Modifier.weight(1f).testTag("update-now"))
                if (onLater != null) PillButton("Later", onLater, small = true, style = ButtonStyle.Outline, modifier = Modifier.weight(1f).testTag("update-later"))
            }
        }
    }
}

/** Settings → "Check for updates". F-Droid builds (no updater) show the version only. */
@Composable
fun UpdateSettings() {
    val updates = LocalAppContainer.current.updates
    val state by updates.state.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    if (!social.hop.Edition.updater) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp).testTag("settings-updates")) {
            Text("Version ${state.current}", style = HopTheme.type.headline, color = c.text)
            Text(
                "Updates come from ${social.hop.Edition.updatesFrom ?: "F-Droid"}",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp).testTag("update-status"),
            )
        }
        return
    }
    val now = social.hop.ui.components.LocalNow.current
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp).testTag("settings-updates")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Version ${state.current}", style = HopTheme.type.headline, color = c.text)
                Text(
                    when {
                        state.checking -> "Checking…"
                        state.available != null -> "Hop ${state.available!!.version} is available"
                        state.lastChecked > 0 -> "Up to date · checked ${Format.relative(state.lastChecked, now)}"
                        else -> "Updates come from Hop's GitHub releases"
                    },
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.padding(top = 2.dp).testTag("update-status"),
                )
            }
            Spacer(Modifier.width(Space.m))
            if (state.available == null) {
                PillButton("Check for updates", { updates.check(manual = true) }, small = true, style = ButtonStyle.Outline, enabled = !state.checking, modifier = Modifier.testTag("check-updates"))
            } else {
                UpdateDot()
            }
        }
        if (state.available != null) {
            Spacer(Modifier.height(Space.m))
            UpdateActions(state, onLater = null)
        }
    }
}

/** Once, on the first launch after an update: what changed in this version. */
@Composable
fun WhatsNewDialog() {
    val updates = LocalAppContainer.current.updates
    val context = LocalContext.current
    var notes by remember {
        mutableStateOf(
            runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                updates.whatsNew(upgraded = info.lastUpdateTime > info.firstInstallTime)
            }.getOrNull(),
        )
    }
    val n = notes ?: return
    val c = HopTheme.colors
    val done = {
        updates.whatsNewSeen()
        notes = null
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = done) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(c.background, RoundedCornerShape(24.dp))
                .padding(Space.l)
                .testTag("whats-new"),
        ) {
            Text("What's new", style = HopTheme.type.display, color = c.text)
            Text("Hop ${n.version}", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(Space.m))
            val blocks = remember(n.markdown) { ReleaseNotes.parse(n.markdown, maxBlocks = 40) }
            Notes(blocks, Int.MAX_VALUE, Modifier.heightIn(max = 420.dp))
            Spacer(Modifier.height(Space.l))
            PillButton("Got it", done, style = ButtonStyle.Ink, modifier = Modifier.fillMaxWidth().testTag("whats-new-done"))
        }
    }
}
