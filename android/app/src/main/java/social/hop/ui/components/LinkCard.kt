package social.hop.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import social.hop.links.LinkKind
import social.hop.links.LinkText
import social.hop.links.PageMeta
import social.hop.ui.LocalNavigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

private val CardShape = RoundedCornerShape(14.dp)

/**
 * links: display names for the handles mentioned in [text] (handle → name), from
 * the app's [social.hop.links.MentionDirectory]. Asks for unknown handles once.
 */
@Composable
fun rememberMentionNames(text: String?): Map<String, String> {
    val handles = remember(text) { LinkText.mentionHandles(text) }
    if (handles.isEmpty()) return emptyMap()
    val directory = LocalAppContainer.current.mentions
    val all by directory.names.collectAsStateWithLifecycle()
    LaunchedEffect(handles) { directory.request(handles) }
    return remember(all, handles) { handles.mapNotNull { h -> all[h]?.let { h to it } }.toMap() }
}

/**
 * links: the card under a post (or chat message) with a link. YouTube links get a
 * video card that plays inline, picture links show the picture, other pages
 * show their title, description and image. With link previews off in
 * Settings, a plain card with the domain only, and nothing is fetched.
 * Tapping a card opens the in-app browser.
 */
@Composable
fun LinkCard(url: String, modifier: Modifier = Modifier) {
    val container = LocalAppContainer.current
    val enabled by container.links.enabled.collectAsStateWithLifecycle()
    val kind = remember(url) { LinkKind.of(url) }
    val nav = LocalNavigator.current
    val open = { nav.browser(url) }
    if (enabled != true) {
        PlainLinkCard(url, open, modifier)
        return
    }
    when (kind) {
        is LinkKind.YouTubeVideo -> YouTubeCard(kind, modifier)
        is LinkKind.Image -> ImageLinkCard(kind.url, open, modifier)
        is LinkKind.Page -> PageCard(kind, open, modifier)
    }
}

@Composable
private fun cardModifier(onClick: () -> Unit, tag: String): Modifier {
    val c = HopTheme.colors
    return Modifier
        .fillMaxWidth()
        .clip(CardShape)
        .background(c.background)
        .border(1.dp, c.hairline, CardShape)
        .clickable(remember { MutableInteractionSource() }, ripple(color = c.text), role = Role.Button, onClick = onClick)
        .testTag(tag)
}

/** Domain only: previews off, still loading, or the page gave nothing. */
@Composable
fun PlainLinkCard(url: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Row(
        modifier.then(cardModifier(onClick, "link-card-plain")).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Link, null, Modifier.size(16.dp), tint = c.secondary)
        Spacer(Modifier.width(8.dp))
        Text(LinkText.domain(url), style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PageCard(kind: LinkKind.Page, onClick: () -> Unit, modifier: Modifier) {
    val container = LocalAppContainer.current
    val meta by produceState(container.links.cachedMeta(kind.url), kind.url) { value = container.links.meta(kind) }
    val m = meta
    if (m == null) {
        PlainLinkCard(kind.url, onClick, modifier)
        return
    }
    val c = HopTheme.colors
    Column(modifier.then(cardModifier(onClick, "link-card"))) {
        m.image?.let { img -> LinkPicture(img, Modifier.fillMaxWidth().aspectRatio(1.91f)) }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(m.siteName ?: LinkText.domain(kind.url), style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            m.title?.let { Text(it, style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            m.description?.let { Text(it, style = HopTheme.type.caption, color = c.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

@Composable
private fun ImageLinkCard(url: String, onClick: () -> Unit, modifier: Modifier) {
    val container = LocalAppContainer.current
    val bmp by produceState(container.links.cachedImage(url), url) { value = container.links.image(url) }
    if (bmp == null) {
        PlainLinkCard(url, onClick, modifier)
        return
    }
    Box(modifier.then(cardModifier(onClick, "link-card-image"))) {
        val b = bmp!!
        val ratio = (b.width.toFloat() / b.height.coerceAtLeast(1)).coerceIn(0.75f, 2f)
        FadeImage(b, Modifier.fillMaxWidth().aspectRatio(ratio))
    }
}

/** A picture from the web, faded in when it arrives; a quiet placeholder until then. */
@Composable
private fun LinkPicture(url: String, modifier: Modifier) {
    val container = LocalAppContainer.current
    val bmp by produceState(container.links.cachedImage(url), url) { value = container.links.image(url) }
    val b = bmp
    if (b == null) {
        Box(modifier.background(HopTheme.colors.raised))
    } else {
        FadeImage(b, modifier)
    }
}

@Composable
private fun FadeImage(bitmap: ImageBitmap, modifier: Modifier) {
    val reduced = HopTheme.reducedMotion
    val alpha = remember(bitmap) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(bitmap) { if (!reduced) alpha.animateTo(1f, tween(220)) }
    Image(bitmap, null, contentScale = ContentScale.Crop, modifier = modifier.background(HopTheme.colors.raised).graphicsLayer { this.alpha = alpha.value })
}

// ---- YouTube -----------------------------------------------------------------------

/**
 * Thumbnail with a play button and the title. Tapping plays the video in the
 * card through youtube-nocookie.com; playback stops when the card scrolls
 * mostly out of view, the screen goes to the background or leaves.
 */
@Composable
private fun YouTubeCard(kind: LinkKind.YouTubeVideo, modifier: Modifier) {
    val c = HopTheme.colors
    val container = LocalAppContainer.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = rememberHaptics()
    val meta by produceState<PageMeta?>(container.links.cachedMeta(kind.url), kind.url) { value = container.links.meta(kind) }
    var playing by remember(kind.id) { mutableStateOf(false) }

    // Stop when the app or screen pauses, and when the card leaves composition.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) playing = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); playing = false }
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(c.background)
            .border(1.dp, c.hairline, CardShape)
            .testTag("link-card-youtube"),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black)
                .onGloballyPositioned { coords ->
                    // Stop once less than a third of the player is on screen.
                    val h = coords.size.height
                    if (playing && h > 0 && coords.boundsInWindow().height < h / 3f) playing = false
                },
            contentAlignment = Alignment.Center,
        ) {
            if (playing) {
                YouTubePlayer(kind)
            } else {
                LinkPicture(kind.thumbnail, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(remember { MutableInteractionSource() }, ripple(color = Color.White), role = Role.Button) {
                            haptics.tick()
                            playing = true
                        }
                        .semantics { contentDescription = "Play video" }
                        .testTag("youtube-play"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.62f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(HopIcons.Play, null, Modifier.size(26.dp).padding(start = 2.dp), tint = Color.White)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(meta?.title ?: "YouTube video", style = HopTheme.type.callout.copy(fontWeight = FontWeight.SemiBold), color = c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(meta?.description?.let { "$it · YouTube" } ?: "YouTube", style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(
                Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) {
                        playing = false
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(kind.watch)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }
                    }
                    .padding(horizontal = 8.dp)
                    .testTag("open-in-youtube"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HopIcons.External, null, Modifier.size(15.dp), tint = c.secondary)
                Spacer(Modifier.width(4.dp))
                Text("Open in YouTube", style = HopTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = c.secondary)
            }
        }
    }
}

/**
 * The privacy-enhanced YouTube player in a WebView of its own: JavaScript on for
 * this WebView only, no file or content access, no third-party cookies, no
 * permissions, and any navigation away from the player goes to the in-app
 * browser instead. The embed is framed in a page "from" https://social.hop
 * (the app id) because YouTube refuses embeds that send no referrer.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubePlayer(kind: LinkKind.YouTubeVideo) {
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(AndroidColor.BLACK)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.setGeolocationEnabled(false)
                settings.setSupportMultipleWindows(false)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        val target = request.url.toString()
                        if (target.startsWith("https://") || target.startsWith("http://")) scope.launch { nav.browser(target) }
                        return true
                    }
                }
                val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                    <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{border:0;width:100%;height:100%}</style></head>
                    <body><iframe src="${kind.embed}" allow="autoplay; encrypted-media; picture-in-picture" referrerpolicy="strict-origin-when-cross-origin" allowfullscreen></iframe></body></html>"""
                loadDataWithBaseURL("https://social.hop/", html, "text/html", "utf-8", null)
            }
        },
        onRelease = { wv ->
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.onPause()
            wv.destroy()
        },
        modifier = Modifier.fillMaxSize().testTag("youtube-player"),
    )
}

// ---- setting ---------------------------------------------------------------------

/**
 * links: the "Link previews" switch (pref key `link_previews`, on by default).
 * A self-contained row so Settings can place it wherever privacy lives.
 */
@Composable
fun LinkPreviewSetting() {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val on by container.links.enabled.collectAsStateWithLifecycle()
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Link previews", style = HopTheme.type.headline, color = c.text)
            Text(
                "Show a title and picture for links. Your phone fetches them, so the site sees your IP address.",
                style = HopTheme.type.callout,
                color = c.secondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(Space.m))
        Switch(
            checked = on != false,
            onCheckedChange = { v -> haptics.select(); scope.launch { container.prefs.setLinkPreviews(v) } },
            colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
            modifier = Modifier.testTag("link-previews"),
        )
    }
}
