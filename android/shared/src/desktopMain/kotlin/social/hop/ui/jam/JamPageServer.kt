package social.hop.ui.jam

import dev.datlag.kcef.KCEFClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.callback.CefCallback
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse

/**
 * Serves the Jam's page at a real https address. YouTube refuses embeds from a page with no
 * website behind it (error 153: no referrer), and KCEF's "browser with HTML" loads from a
 * file:// address, which is exactly that. So the browser opens [url] and this answers that one
 * request with [html]; everything else (YouTube itself) goes to the network as usual.
 */
object JamPageServer {
    fun serve(client: KCEFClient, url: String, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        client.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun getResourceRequestHandler(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, isNavigation: Boolean,
                isDownload: Boolean, requestInitiator: String?, disableDefaultHandling: BoolRef?,
            ): CefResourceRequestHandler? {
                if (request?.url?.substringBefore('#') != url) return null
                return object : CefResourceRequestHandlerAdapter() {
                    override fun getResourceHandler(b: CefBrowser?, f: CefFrame?, r: CefRequest?): CefResourceHandler = page(bytes)
                }
            }
        })
    }

    private fun page(bytes: ByteArray): CefResourceHandler = object : CefResourceHandlerAdapter() {
        private var at = 0

        override fun processRequest(request: CefRequest?, callback: CefCallback?): Boolean {
            callback?.Continue()
            return true
        }

        override fun getResponseHeaders(response: CefResponse?, length: IntRef?, redirect: StringRef?) {
            response?.mimeType = "text/html"
            response?.status = 200
            response?.statusText = "OK"
            length?.set(bytes.size)
        }

        override fun readResponse(out: ByteArray?, max: Int, read: IntRef?, callback: CefCallback?): Boolean {
            val left = bytes.size - at
            if (out == null || left <= 0) {
                read?.set(0)
                return false
            }
            val n = minOf(max, left)
            System.arraycopy(bytes, at, out, 0, n)
            at += n
            read?.set(n)
            return true
        }
    }
}
