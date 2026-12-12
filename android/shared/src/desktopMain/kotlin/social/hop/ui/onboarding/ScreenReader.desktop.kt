package social.hop.ui.onboarding

import androidx.compose.runtime.Composable

/** No screen-reader state to read here yet, so the tour plays by itself as it does with none. */
@Composable
internal actual fun rememberScreenReader(): Boolean = false
