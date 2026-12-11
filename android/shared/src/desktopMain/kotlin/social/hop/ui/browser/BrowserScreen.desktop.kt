package social.hop.ui.browser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import social.hop.platform.LocalPlatformContext
import social.hop.platform.openUrl
import social.hop.ui.LocalNavigator

/** Links open in the computer's own browser (an in-app browser comes with the embedded one, phase 2). */
@Composable
actual fun BrowserScreen(startUrl: String) {
    val context = LocalPlatformContext.current
    val nav = LocalNavigator.current
    LaunchedEffect(startUrl) {
        if (startUrl.isNotBlank()) context.openUrl(startUrl)
        nav.back()
    }
}
