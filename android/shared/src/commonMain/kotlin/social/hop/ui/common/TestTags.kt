package social.hop.ui.common

import androidx.compose.ui.semantics.SemanticsPropertyReceiver

/** Android: UI automation (uiautomator, the adb e2e script) finds elements by test tag. Nothing elsewhere. */
expect var SemanticsPropertyReceiver.testTagsAsResourceId: Boolean
