package social.hop.ui.common

import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.testTagsAsResourceId as androidTestTags

actual var SemanticsPropertyReceiver.testTagsAsResourceId: Boolean
    get() = androidTestTags
    set(value) {
        androidTestTags = value
    }
