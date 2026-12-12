package social.hop.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import social.hop.platform.LocalPlatformContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import social.hop.data.InviteCodes
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.copyText
import social.hop.ui.common.shareText
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopLoader
import social.hop.ui.components.PillButton
import social.hop.ui.invite.AcceptInviteForm
import social.hop.ui.invite.CameraDeniedNote
import social.hop.ui.invite.InviteQr
import social.hop.ui.invite.QrCode
import social.hop.ui.invite.openAppSettings
import social.hop.ui.invite.rememberInviteScanner
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** "Add your first friend": show my code, scan theirs, or paste an invite. Or skip. */
@Composable
internal fun FirstFriendStep(state: OnboardingState, vm: OnboardingViewModel) {
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = rememberHaptics()
    val reduced = HopTheme.reducedMotion
    var cameraDenied by remember { mutableStateOf(false) }
    val scan = rememberInviteScanner(
        prompt = "Point at a friend's Hop invite code",
        onScanned = { text ->
            val code = InviteCodes.find(text)
            if (code == null) haptics.reject() else haptics.tick()
            vm.onInvite(code ?: text)
            vm.setFriendMode(FriendMode.Paste)
            vm.accept(code ?: text)
        },
        onCameraDenied = { cameraDenied = it },
    )
    // An invite they copied from a chat is offered straight away.
    LaunchedEffect(Unit) { vm.offerClipboard(runCatching { clipboard.getText()?.text }.getOrNull()) }

    Page(
        // Choosing: the friend, the copy and the three ways sit centred above the pinned button.
        centered = state.friendMode == FriendMode.Choose,
        content = {
            if (state.friendMode == FriendMode.Choose) {
                // On their own for now: the empty place is where the first friend goes.
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    social.hop.ui.mascot.Mascot(social.hop.ui.mascot.MascotPose.Lonely, width = 180.dp, height = 112.dp)
                }
            } else {
                Spacer(Modifier.height(Space.s))
            }
            StepTitle(
                "Add your first friend",
                when (state.friendMode) {
                    FriendMode.ShowCode -> "Let a friend scan this, or send them the link. You'll see them here as soon as they join."
                    FriendMode.Paste -> "Paste the invite a friend sent you. The whole message is fine."
                    FriendMode.Choose -> "Hop works between people who know each other. Friends see each other's posts, and can message and call."
                },
            )
            Spacer(Modifier.height(Space.xl))
            AnimatedContent(
                targetState = state.friendMode,
                transitionSpec = { fadeIn(tween(if (reduced) 0 else 220)) togetherWith fadeOut(tween(if (reduced) 0 else 120)) },
                label = "friend-mode",
            ) { mode ->
                when (mode) {
                    FriendMode.Choose -> Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        FriendOption(HopIcons.Qr, "Show my code", "A friend scans it, or you send the link", "friend-show-code") {
                            vm.setFriendMode(FriendMode.ShowCode)
                        }
                        FriendOption(HopIcons.Scan, "Scan a code", "Point your camera at a friend's code", "friend-scan") { scan() }
                        FriendOption(HopIcons.Paste, "Paste an invite", "From a message a friend sent you", "friend-paste") {
                            vm.setFriendMode(FriendMode.Paste)
                        }
                        if (cameraDenied) CameraDeniedNote(onOpenSettings = { openAppSettings(context) })
                    }
                    FriendMode.ShowCode -> MyCode(state, onShare = { code -> shareText(context, vm.shareMessage(code)) }, onOther = { vm.setFriendMode(FriendMode.Choose) })
                    FriendMode.Paste -> Column {
                        if (state.invitePrefilled && state.inviteError == null) {
                            Text(
                                "Found an invite you copied. Tap Connect.",
                                style = HopTheme.type.callout,
                                color = c.accentText,
                                modifier = Modifier.padding(bottom = Space.m).testTag("invite-found"),
                            )
                        }
                        AcceptInviteForm(
                            input = state.invite,
                            onInput = vm::onInvite,
                            onAccept = vm::accept,
                            accepting = state.accepting,
                            error = state.inviteError,
                        )
                        if (vm.isDemo) {
                            Text(
                                "Demo network: use a sample invite",
                                style = HopTheme.type.label,
                                color = c.accentText,
                                modifier = Modifier
                                    .padding(top = Space.l)
                                    .clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { vm.onInvite(vm.demoInvite()) }
                                    .padding(vertical = 8.dp)
                                    .testTag("demo-invite"),
                            )
                        }
                        OtherWays { vm.setFriendMode(FriendMode.Choose) }
                    }
                }
            }
        },
        bottom = {
            PillButton(
                if (state.friendMode == FriendMode.ShowCode) "Continue" else "Skip for now",
                vm::advance,
                style = ButtonStyle.Quiet,
                modifier = Modifier.fillMaxWidth().testTag("skip-invite"),
            )
        },
    )
}

@Composable
private fun FriendOption(icon: ImageVector, title: String, detail: String, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
            .clickable(remember { MutableInteractionSource() }, ripple(), role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = Space.l, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).border(1.dp, c.hairline, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = c.text)
        }
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.label, color = c.text)
            Text(detail, style = HopTheme.type.caption, color = c.secondary)
        }
        Icon(HopIcons.Chevron, null, Modifier.size(16.dp), tint = c.tertiary)
    }
}

@Composable
private fun OtherWays(onClick: () -> Unit) {
    Text(
        "Other ways to add a friend",
        style = HopTheme.type.label,
        color = HopTheme.colors.secondary,
        modifier = Modifier
            .padding(top = Space.m)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Space.s)
            .testTag("friend-other-ways"),
    )
}

/** My invite as a QR code of the web link, with Share invite and Copy link. */
@Composable
private fun MyCode(state: OnboardingState, onShare: (String) -> Unit, onOther: () -> Unit) {
    val c = HopTheme.colors
    val context = LocalPlatformContext.current
    val container = LocalAppContainer.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .fillMaxWidth(0.72f)
                .widthIn(max = 280.dp)
                .aspectRatio(1f)
                .border(1.dp, c.hairline, RoundedCornerShape(24.dp))
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val code = state.myCode
            when {
                code != null -> QrCode(InviteQr.content(code), "Invite QR code", Modifier.fillMaxSize().testTag("invite-qr"))
                state.myCodeError != null -> Text(state.myCodeError, style = HopTheme.type.callout, color = c.secondary, textAlign = TextAlign.Center)
                else -> HopLoader()
            }
        }
        state.myCode?.let { code ->
            Spacer(Modifier.height(Space.m))
            Text(
                code,
                style = HopTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                color = c.tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.72f).testTag("invite-code"),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.l))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Share invite", { onShare(code) }, style = ButtonStyle.Accent, leading = HopIcons.Share, modifier = Modifier.weight(1f).testTag("invite-share"))
                PillButton(
                    "Copy link",
                    {
                        copyText(context, InviteCodes.webLink(code), "Hop invite")
                        container.toast("Invite link copied. Send it to a friend.")
                    },
                    style = ButtonStyle.Outline,
                    leading = HopIcons.Copy,
                    modifier = Modifier.weight(1f).testTag("invite-copy"),
                )
            }
            Spacer(Modifier.height(Space.l))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                HopLoader(width = 28.dp)
                Spacer(Modifier.width(Space.s))
                Text("Waiting for your friend to join", style = HopTheme.type.caption, color = c.secondary)
            }
        }
        Box(Modifier.fillMaxWidth()) { OtherWays(onOther) }
    }
}

/**
 * "You and Aria are now friends": the two avatars slide together, a dot hops from you to
 * them, and their avatar settles with a small lift. Under reduced motion it simply appears.
 */
@Composable
internal fun FriendMadeStep(state: OnboardingState, onContinue: () -> Unit) {
    val c = HopTheme.colors
    val friend = state.friend
    val me = state.me
    Page(
        centered = true,
        content = {
            Column(Modifier.fillMaxWidth().testTag("friend-made"), horizontalAlignment = Alignment.CenterHorizontally) {
                if (friend == null || me == null) {
                    // The invite is still being accepted (it started when the identity was made).
                    HopLoader()
                    Spacer(Modifier.height(Space.l))
                    Text(
                        "Connecting you with your friend",
                        style = HopTheme.type.bodyLarge,
                        color = c.secondary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    Celebration(me, friend)
                    Spacer(Modifier.height(Space.xl))
                    StepTitle(
                        "You and ${friend.name} are now friends",
                        if (friend.followsMe) "You'll see each other's posts, and you can message and call."
                        else "${friend.name}'s phone confirms it as soon as you're both online.",
                        center = true,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("friend-made-title"),
                    )
                }
            }
        },
        bottom = {
            PillButton(
                "Continue",
                onContinue,
                style = ButtonStyle.Accent,
                enabled = friend != null,
                modifier = Modifier.fillMaxWidth().testTag("friend-made-continue"),
            )
        },
    )
}

/** You and your new friend hug, each in the colours of your own mascot, under a heart. */
@Composable
private fun Celebration(me: Profile, friend: Profile) {
    val haptics = rememberHaptics()
    LaunchedEffect(friend.feed) { haptics.tick() }
    val colors = remember(me.feed, friend.feed) {
        listOf(me, friend).map { social.hop.ui.avatar.MascotAvatarSpec.from(it.avatarSeed).head }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(170.dp)
            .semantics(mergeDescendants = true) { contentDescription = "You and ${friend.name}" }
            .testTag("friend-made-avatar"),
        contentAlignment = Alignment.Center,
    ) {
        social.hop.ui.mascot.Mascot(social.hop.ui.mascot.MascotPose.Hugging, width = 260.dp, height = 170.dp, colors = colors, contentDescription = "You and ${friend.name} hugging")
    }
}
