package social.hop.ui.browser

import androidx.compose.runtime.Composable

/**
 * links: the sandboxed in-app browser. Every link in posts and chats opens here.
 * One WebView per visit: JavaScript on, but no pop-ups, downloads, file or
 * content access, location, camera or microphone, third-party cookies or form
 * saving; Safe Browsing on; mixed content never; ad and tracker hosts blocked;
 * non-web schemes held back; and cookies, cache and storage wiped on close.
 */
@Composable
expect fun BrowserScreen(startUrl: String)
