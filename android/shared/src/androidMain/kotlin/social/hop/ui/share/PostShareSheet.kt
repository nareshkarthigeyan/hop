package social.hop.ui.share

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import social.hop.data.InviteCodes
import social.hop.data.model.ChatSend
import social.hop.data.model.Post
import social.hop.share.PostShare
import social.hop.ui.avatar.Avatar
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.common.copyText
import social.hop.ui.common.friendly
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.components.ThinSpinner
import social.hop.ui.messages.ChatTarget
import social.hop.ui.messages.GroupFace
import social.hop.ui.messages.chatTargets
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/**
 * Everything you can do to pass a post on, in one sheet: send it into a Hop chat
 * (recent chats first, one tap each), share it to other apps with its pictures and
 * a link that brings people into Hop, or copy it.
 */
@Composable
fun PostShareSheet(post: Post, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val c = HopTheme.colors
    var targets by remember { mutableStateOf<List<ChatTarget>?>(null) }
    var sending by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(Unit) { targets = chatTargets(container) }

    HopSheet(onDismiss, tag = "post-share") {
        Text("Share", style = HopTheme.type.title, color = c.text)
        Spacer(Modifier.height(Space.m))
        val list = targets
        when {
            list == null -> Box(Modifier.fillMaxWidth().height(SEND_ROW_HEIGHT), contentAlignment = Alignment.Center) { ThinSpinner(18.dp, c.secondary) }
            list.isEmpty() -> Text(
                "Send it to a friend in Hop once you've started a chat.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.fillMaxWidth().padding(vertical = Space.m),
            )
            else -> LazyRow(
                Modifier.fillMaxWidth().height(SEND_ROW_HEIGHT),
                horizontalArrangement = Arrangement.spacedBy(Space.m),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(list.take(MAX_TARGETS), key = { it.chat }) { t ->
                    SendTarget(
                        target = t,
                        sending = sending == t.chat,
                        sent = t.chat in sent,
                        onClick = {
                            if (sending != null || t.chat in sent) return@SendTarget
                            haptics.send()
                            sending = t.chat
                            scope.launch {
                                runCatching { container.backend.chatSend(t.chat, ChatSend("", sharedPostId = post.id)) }
                                    .onSuccess { sent = sent + t.chat }
                                    .onFailure { e -> container.toast(e.friendly()) }
                                sending = null
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(Space.l))
        ShareAction(HopIcons.Share, "Share to other apps", "With the pictures and a link to join you on Hop", "share-apps") {
            scope.launch {
                runCatching { PostShare.toApps(context, container, post) }.onFailure { e -> container.toast(e.friendly()) }
                onDismiss()
            }
        }
        if (!post.text.isNullOrBlank()) {
            ShareAction(HopIcons.Copy, "Copy text", null, "share-copy") {
                copyText(context, post.text)
                container.toast("Copied")
                onDismiss()
            }
        }
        ShareAction(HopIcons.Link, "Copy invite link", "Anyone with it can join you on Hop", "share-invite") {
            scope.launch {
                val code = container.invites.codeOrNull()
                if (code != null) {
                    copyText(context, InviteCodes.webLink(code), "Hop invite")
                    container.toast("Invite link copied")
                } else {
                    copyText(context, InviteCodes.RELEASES, "Hop")
                    container.toast("Download link copied")
                }
                onDismiss()
            }
        }
    }
}

@Composable
private fun SendTarget(target: ChatTarget, sending: Boolean, sent: Boolean, onClick: () -> Unit) {
    val c = HopTheme.colors
    Column(
        Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .testTag("share-to-${target.title}"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            when (target) {
                is ChatTarget.Person -> Avatar(target.profile, 52.dp)
                is ChatTarget.InGroup -> GroupFace(target.group, 52.dp)
            }
            AnimatedContent(
                targetState = when { sent -> 2; sending -> 1; else -> 0 },
                transitionSpec = { (scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn()) togetherWith fadeOut() },
                label = "sent",
            ) { s ->
                when (s) {
                    2 -> Box(
                        Modifier.size(20.dp).background(c.accent, CircleShape).border(2.dp, c.surface, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Check, null, Modifier.size(11.dp), tint = c.onAccent) }
                    1 -> Box(Modifier.size(20.dp).background(c.surface, CircleShape), contentAlignment = Alignment.Center) { ThinSpinner(12.dp, c.secondary) }
                    else -> Spacer(Modifier.size(20.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            if (sent) "Sent" else target.title,
            style = HopTheme.type.caption,
            color = if (sent) c.accent else c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ShareAction(icon: ImageVector, title: String, detail: String?, tag: String, onClick: () -> Unit) {
    val c = HopTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).background(c.hairline.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = c.text)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.headline, color = c.text)
            if (detail != null) Text(detail, style = HopTheme.type.caption, color = c.secondary)
        }
    }
}

private val SEND_ROW_HEIGHT = 92.dp
private const val MAX_TARGETS = 24
