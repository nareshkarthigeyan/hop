package social.hop.ui.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import social.hop.links.LinkKind

/**
 * Makes YouTube pick H.264 instead of VP9 or AV1, which every phone decodes. Run in YouTube's own
 * frame before its scripts do, it tells the page those codecs are unsupported.
 */
internal const val PREFER_H264_SCRIPT = """(function(){
  var bad=/vp0?9|av01|av1/i;
  try{var ms=window.MediaSource;if(ms&&ms.isTypeSupported){var a=ms.isTypeSupported.bind(ms);ms.isTypeSupported=function(t){return bad.test(String(t))?false:a(t)}}}catch(e){}
  try{var p=HTMLMediaElement.prototype.canPlayType;HTMLMediaElement.prototype.canPlayType=function(t){return bad.test(String(t))?'':p.call(this,t)}}catch(e){}
  try{var mc=navigator.mediaCapabilities;if(mc&&mc.decodingInfo){var d=mc.decodingInfo.bind(mc);mc.decodingInfo=function(c){var t=(c&&c.video&&c.video.contentType)||'';return bad.test(String(t))?Promise.resolve({supported:false,smooth:false,powerEfficient:false}):d(c)}}}catch(e){}
})();"""

/**
 * The privacy-enhanced YouTube player in a plain WebView, with all of YouTube's own controls: play and
 * pause, seek, speed, quality, captions, double-tap to skip, and a working fullscreen button
 * ([fullscreen] puts the video over the whole screen).
 *
 * It is a classic view in a classic screen on purpose: a web view's video frames did not show
 * (sound only) when the view sat inside the app's Compose screens.
 *
 * JavaScript is on for this WebView only, with no file or content access, no third-party cookies and
 * no permissions; any navigation away from the player goes to [onBrowse] (the in-app browser). The
 * embed is framed in a page "from" https://social.hop (the app id) because YouTube refuses embeds
 * that send no referrer.
 */
object YouTubeWebView {
    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, kind: LinkKind.YouTubeVideo, fullscreen: VideoFullscreen, onBrowse: (String) -> Unit): WebView =
        WebView(context).apply {
            setBackgroundColor(AndroidColor.BLACK)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(this, PREFER_H264_SCRIPT, setOf("https://www.youtube-nocookie.com", "https://social.hop"))
            }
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

                // The player's fullscreen button: show its video over the whole screen.
                override fun onShowCustomView(view: View, callback: CustomViewCallback) = fullscreen.show(view, callback)

                override fun onHideCustomView() = fullscreen.hide()

                // No grey poster while the player starts.
                override fun getDefaultVideoPoster() = null

                // Player errors go to the log (adb logcat -s hop-video), never to the screen.
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("hop-video", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val target = request.url.toString()
                    if (target.startsWith("https://") || target.startsWith("http://")) onBrowse(target)
                    return true
                }
            }
            val html = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{border:0;width:100%;height:100%}</style></head>
                <body><iframe src="${kind.embed}" allow="autoplay; encrypted-media; picture-in-picture; fullscreen" referrerpolicy="strict-origin-when-cross-origin" allowfullscreen></iframe></body></html>"""
            loadDataWithBaseURL("https://social.hop/", html, "text/html", "utf-8", null)
        }

    /** Stops the page and frees the view. */
    fun release(web: WebView) {
        web.stopLoading()
        web.loadUrl("about:blank")
        web.onPause()
        web.removeAllViews()
        web.destroy()
    }
}
