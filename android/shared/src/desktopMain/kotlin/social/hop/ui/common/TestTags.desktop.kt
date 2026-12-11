package social.hop.ui.common

import androidx.compose.ui.semantics.SemanticsPropertyReceiver

actual var SemanticsPropertyReceiver.testTagsAsResourceId: Boolean
    get() = false
    set(@Suppress("UNUSED_PARAMETER") value) {}
