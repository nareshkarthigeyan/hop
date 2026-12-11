package social.hop.ui.messages.info

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import social.hop.media.ImageCodec
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.LocalNow
import social.hop.ui.components.PillButton
import social.hop.ui.components.ButtonStyle
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

// ---- Media ---------------------------------------------------------------------------

object MediaTab : ChatInfoTab {
    override val id = "media"
    override val title = "Media"
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = ctx.shared.photos.size

    override fun LazyListScope.content(ctx: ChatInfoContext) {
        val photos = ctx.shared.photos
        if (photos.isEmpty()) {
            item("media-empty") { InfoEmpty("No photos yet", "Photos sent in this chat show up here.") }
            return
        }
        items(photos.chunked(3), key = { row -> "media-" + row.first().media.hash + row.first().item.id }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 1.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEach { p -> PhotoCell(p, ctx, Modifier.weight(1f)) }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun PhotoCell(p: ChatShared.Photo, ctx: ChatInfoContext, modifier: Modifier) {
    val c = HopTheme.colors
    val store = LocalAppContainer.current.images
    val container = LocalAppContainer.current
    val cached = remember(p.media.hash) { store.cachedChatPhoto(p.media.hash) }
    val decoded by produceState(cached, p.media.hash, p.media.available) {
        if (value == null) {
            val bytes = runCatching { container.backend.chatMedia(p.media.hash) }.getOrNull()
            if (bytes == null) runCatching { container.backend.fetchChatMedia(p.media.hash) } else value = store.chatPhoto(p.media.hash, bytes)
        }
    }
    val preview = remember(p.media.preview) { if (p.media.preview.isNotEmpty()) ImageCodec.decodeBytes(p.media.preview, 64) else null }
    val reveal = remember(p.media.hash) { Animatable(if (cached != null) 1f else 0f) }
    val reduced = HopTheme.reducedMotion
    LaunchedEffect(decoded) { if (decoded != null && reveal.value < 1f) { if (reduced) reveal.snapTo(1f) else reveal.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) } }
    var open by remember { mutableStateOf(false) }
    Box(
        modifier.aspectRatio(1f).background(c.raised).clickable(enabled = decoded != null) { open = true }.testTag("info-photo"),
    ) {
        if (preview != null && reveal.value < 1f) Image(preview.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        decoded?.let { Image(it, "Photo from ${p.item.author.name}", Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }, contentScale = ContentScale.Crop) }
    }
    val bmp = decoded
    if (open && bmp != null) {
        Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(HopTheme.colors.stage).testTag("info-photo-viewer")) {
                Image(bmp, "Photo", Modifier.fillMaxSize().clickable { open = false }, contentScale = ContentScale.Fit)
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HopIconButton(HopIcons.Close, "Close", { open = false }, tint = HopTheme.colors.onStage)
                    Column(Modifier.weight(1f)) {
                        Text(p.item.author.name, style = HopTheme.type.label, color = HopTheme.colors.onStage, maxLines = 1)
                        Text(Format.chat(p.item.ts, LocalNow.current), style = HopTheme.meta(HopTheme.type.caption), color = HopTheme.colors.onStage.copy(alpha = 0.7f))
                    }
                }
                Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(Space.l)) {
                    PillButton("Show in chat", { open = false; ctx.actions.showInChat(p.item.id) }, style = ButtonStyle.Outline, small = true, modifier = Modifier.testTag("info-show-in-chat"))
                }
            }
        }
    }
}

// ---- Links ---------------------------------------------------------------------------

object LinksTab : ChatInfoTab {
    override val id = "links"
    override val title = "Links"
    override val alwaysShown = true
    override fun count(ctx: ChatInfoContext) = ctx.shared.links.size

    override fun LazyListScope.content(ctx: ChatInfoContext) {
        val links = ctx.shared.links
        if (links.isEmpty()) {
            item("links-empty") { InfoEmpty("No links yet", "Links shared in this chat show up here.") }
            return
        }
        items(links, key = { "link-" + it.url + it.item.id }) { l -> LinkRow(l, ctx) }
    }
}

@Composable
private fun LinkRow(l: ChatShared.Link, ctx: ChatInfoContext) {
    val c = HopTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable { ctx.actions.openLink(l.url) }.padding(start = Space.page, end = 4.dp, top = 10.dp, bottom = 10.dp).testTag("info-link"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.raised), contentAlignment = Alignment.Center) {
            Icon(HopIcons.Link, null, Modifier.size(20.dp), tint = c.secondary)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(l.domain, style = HopTheme.type.label.copy(fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(l.url.removePrefix("https://").removePrefix("http://"), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (l.item.fromMe) "You" else l.item.author.name) + " · " + Format.chat(l.item.ts, LocalNow.current),
                style = HopTheme.type.caption,
                color = c.tertiary,
                maxLines = 1,
            )
        }
        HopIconButton(HopIcons.Messages, "Show in chat", { ctx.actions.showInChat(l.item.id) }, modifier = Modifier.testTag("info-link-in-chat"))
    }
}

// ---- Shared bits ---------------------------------------------------------------------

/** A tab's empty state: shorter than a screen's, so the page doesn't jump when switching tabs. */
@Composable
internal fun InfoEmpty(title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    EmptyState(title, body, Modifier.padding(top = 0.dp).testTag("info-empty"), action = action, onAction = onAction)
}
