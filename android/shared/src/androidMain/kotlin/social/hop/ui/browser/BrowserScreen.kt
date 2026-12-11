package social.hop.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import social.hop.ui.LocalNavigator
import social.hop.ui.common.copyText
import social.hop.ui.common.shareText
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopIconButton
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopMenu
import social.hop.ui.components.HopMenuItem
import social.hop.ui.theme.HopTheme
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/** The ad and tracker hosts from assets/browser/blocklist.txt, loaded once. */
internal object BrowserBlocklist {
    @Volatile private var list: Blocklist? = null

    fun get(context: Context): Blocklist = list ?: synchronized(this) {
        list ?: runCatching {
            context.assets.open("browser/blocklist.txt").bufferedReader().use { Blocklist.parse(it.readText()) }
        }.getOrDefault(Blocklist(emptyList())).also { list = it }
    }
}

/** A message for the browser's own snackbar, with an optional action. */
private class Notice(val text: String, val action: String? = null, val onAction: (() -> Unit)? = null)

private class Notices(private val host: SnackbarHostState, private val scope: CoroutineScope) {
    private val main = Handler(Looper.getMainLooper())
    private var lastPopup = 0L

    fun show(n: Notice) = main.post {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            val r = host.showSnackbar(n.text, n.action, duration = if (n.action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) n.onAction?.invoke()
        }
    }

    fun show(text: String) = show(Notice(text))

    fun popup() {
        val now = System.currentTimeMillis()
        if (now - lastPopup < 3_000) return
        lastPopup = now
        show("Blocked a pop-up")
    }
}

/** What pages see as `HopBrowser`: one call, used by the window.open shim to say a pop-up was blocked. */
private class PopupBridge(private val notices: Notices) {
    @JavascriptInterface
    fun popup() = notices.popup()
}

private const val POPUP_SHIM = "(function(){try{if(window.__hopNoPopups)return;window.__hopNoPopups=1;" +
    "window.open=function(){try{HopBrowser.popup()}catch(e){}return null}}catch(e){}})()"

/**
 * links: the sandboxed in-app browser. Every link in posts and chats opens here.
 * One WebView per visit: JavaScript on, but no pop-ups, downloads, file or
 * content access, location, camera or microphone, third-party cookies or form
 * saving; Safe Browsing on; mixed content never; ad and tracker hosts blocked;
 * non-web schemes held back; and cookies, cache and storage wiped on close.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun BrowserScreen(startUrl: String) {
    val c = HopTheme.colors
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val notices = remember { Notices(snackbar, scope) }

    var url by remember { mutableStateOf(startUrl) }
    var title by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var blocked by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val blockedCount = remember { AtomicInteger(0) }

    BackHandler {
        val wv = webView
        if (wv != null && wv.canGoBack()) wv.goBack() else nav.back()
    }

    Column(Modifier.fillMaxSize().background(c.background)) {
        // Top bar: close, where you are (domain first, lock or warning), menu.
        Column(Modifier.fillMaxWidth().background(c.background).windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                HopIconButton(HopIcons.Close, "Close", { nav.back() }, Modifier.testTag("browser-close"))
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    val secure = url.startsWith("https://", ignoreCase = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (secure) HopIcons.Lock else HopIcons.Warning,
                            if (secure) "Secure connection" else "Not secure",
                            Modifier.size(14.dp),
                            tint = if (secure) c.secondary else c.danger,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            Sites.host(url)?.removePrefix("www.") ?: url,
                            style = HopTheme.type.headline,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("browser-domain"),
                        )
                    }
                    title?.takeIf { it.isNotBlank() && !url.contains(it) }?.let {
                        Text(it, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box {
                    HopIconButton(HopIcons.More, "More", { menu = true }, Modifier.testTag("browser-menu"))
                    HopMenu(menu, onDismiss = { menu = false }) {
                        HopMenuItem("Open in browser", HopIcons.External) {
                            menu = false
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }.onFailure { notices.show("No browser on this phone can open it") }
                        }
                        HopMenuItem("Copy link", HopIcons.Copy) { menu = false; copyText(context, url, "Link"); notices.show("Link copied") }
                        HopMenuItem("Share", HopIcons.Share) { menu = false; shareText(context, url) }
                        HopMenuItem(if (blocked == 1) "1 blocked" else "$blocked blocked", HopIcons.Shield) { menu = false }
                    }
                }
            }
            // A thin progress line, gone once the page has loaded.
            val shown by animateFloatAsState(progress / 100f, if (HopTheme.reducedMotion) tween(0) else tween(180), label = "progress")
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (progress in 1..99) Box(Modifier.fillMaxWidth(shown).height(2.dp).background(c.text).testTag("browser-progress"))
            }
            Hairline()
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { ctx ->
                    val blocklist = BrowserBlocklist.get(ctx)
                    val main = Handler(Looper.getMainLooper())
                    val chain = RedirectChain()
                    var tapped = startUrl
                    val warned = HashSet<String>()

                    fun openOutside(target: String) {
                        val intent = if (target.startsWith("intent:", ignoreCase = true)) {
                            runCatching { Intent.parseUri(target, Intent.URI_INTENT_SCHEME) }.getOrNull()?.apply {
                                // Only a plain view of what it names: no explicit component or selector.
                                component = null
                                selector = null
                                addCategory(Intent.CATEGORY_BROWSABLE)
                            }
                        } else {
                            Intent(Intent.ACTION_VIEW, Uri.parse(target)).addCategory(Intent.CATEGORY_BROWSABLE)
                        }
                        val ok = intent != null && runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                        if (!ok) notices.show("No app on this phone can open that link")
                    }

                    WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            setSupportMultipleWindows(false)
                            javaScriptCanOpenWindowsAutomatically = false
                            allowFileAccess = false
                            allowContentAccess = false
                            setGeolocationEnabled(false)
                            safeBrowsingEnabled = true
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            @Suppress("DEPRECATION")
                            saveFormData = false
                            @Suppress("DEPRECATION")
                            savePassword = false
                            mediaPlaybackRequiresUserGesture = true
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                        }
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        addJavascriptInterface(PopupBridge(notices), "HopBrowser")
                        setDownloadListener { _, _, _, _, _ ->
                            notices.show("Downloads are blocked here. Use ⋯ → Open in browser if you trust this site.")
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                            override fun onReceivedTitle(view: WebView, t: String?) { title = t }
                            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) =
                                callback.invoke(origin, false, false)
                            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                                cb.onReceiveValue(null)
                                notices.show("Uploading files is blocked here")
                                return true
                            }
                            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                                notices.show("Blocked a pop-up")
                                return false
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val target = request.url.toString()
                                val tap = request.hasGesture()
                                if (Schemes.verdict(target) == SchemeVerdict.Blocked) {
                                    val what = Schemes.describe(target)
                                    if (tap && request.isForMainFrame) {
                                        notices.show(Notice("This page wants to open a $what link outside Hop.", "Open anyway") { openOutside(target) })
                                    } else {
                                        notices.show("Blocked this page from opening a $what link")
                                    }
                                    return true
                                }
                                if (!request.isForMainFrame) return false
                                if (chain.record(tap, System.currentTimeMillis())) {
                                    view.stopLoading()
                                    view.loadDataWithBaseURL(null, errorPage(c.isDark), "text/html", "utf-8", null)
                                    return true
                                }
                                if (tap) {
                                    tapped = target
                                } else {
                                    val site = Sites.host(target)?.let(Sites::site)
                                    val msg = RedirectNotice.message(tapped, target)
                                    if (msg != null && site != null && warned.add(site)) notices.show(msg)
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                if (request.isForMainFrame) return null
                                if (!blocklist.blocks(request.url.host)) return null
                                val n = blockedCount.incrementAndGet()
                                main.post { blocked = n }
                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                            }

                            override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                                if (u != "about:blank" && !u.startsWith("data:")) url = u
                                title = null
                            }

                            override fun onPageCommitVisible(view: WebView, u: String) = view.evaluateJavascript(POPUP_SHIM, null)

                            override fun onPageFinished(view: WebView, u: String) {
                                view.evaluateJavascript(POPUP_SHIM, null)
                                progress = 100
                            }

                            override fun doUpdateVisitedHistory(view: WebView, u: String, isReload: Boolean) {
                                if (u.startsWith("http")) url = u
                            }
                        }

                        if (Schemes.verdict(startUrl) == SchemeVerdict.Load && startUrl.startsWith("http", ignoreCase = true)) {
                            loadUrl(startUrl)
                        } else {
                            loadDataWithBaseURL(null, errorPage(c.isDark, "Hop only opens web links here.", "Can't open this link"), "text/html", "utf-8", null)
                        }
                        webView = this
                    }
                },
                onRelease = { wv ->
                    // Fresh state for the next visit: no cookies, cache, storage or history left behind.
                    wv.stopLoading()
                    wv.removeJavascriptInterface("HopBrowser")
                    wv.clearHistory()
                    wv.clearFormData()
                    wv.clearCache(true)
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    wv.destroy()
                    webView = null
                },
                modifier = Modifier.fillMaxSize().testTag("browser-webview"),
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp)) { data ->
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .background(c.text, RoundedCornerShape(14.dp))
                        .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
                        .testTag("browser-toast"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(data.visuals.message, style = HopTheme.type.callout, color = c.background, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                    data.visuals.actionLabel?.let { label ->
                        Text(
                            label,
                            style = HopTheme.type.label.copy(fontWeight = FontWeight.SemiBold),
                            color = c.background,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .clickable { data.performAction() }
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                                .testTag("browser-toast-action"),
                        )
                    }
                }
            }
        }
    }
}

private fun errorPage(
    dark: Boolean,
    message: String = "This link kept redirecting, so Hop stopped it before it went any further.",
    heading: String = "Too many redirects",
): String {
    val bg = if (dark) "#0B0B0C" else "#FAF8F5"
    val ink = if (dark) "#F2F1EE" else "#111214"
    return """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{margin:0;padding:48px 28px;background:$bg;color:$ink;font:16px/1.45 sans-serif}h1{font-size:20px;margin:0 0 8px}p{opacity:.7;margin:0}</style>
        </head><body><h1>$heading</h1><p>$message</p></body></html>"""
}
