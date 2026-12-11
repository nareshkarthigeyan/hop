package social.hop.ui.common

import androidx.compose.runtime.Composable

/** Desktop windows can't block screenshots reliably on every system; nothing to do yet. */
@Composable
actual fun ScreenshotProtected() {}

@Composable
actual fun KeepOffScreenshots(active: Boolean) {}
