package social.hop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import social.hop.ui.common.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * A small modal sheet from the bottom: surface colour, a hairline grab handle, no shadow or
 * tonal tint. [tag] goes on the content (the e2e drivers find the sheet by it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HopSheet(onDismiss: () -> Unit, tag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = HopTheme.colors
    social.hop.ui.jam.JamCover.While()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        containerColor = c.surface,
        contentColor = c.text,
        scrimColor = c.scrim,
        tonalElevation = 0.dp,
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = Space.s).size(width = 36.dp, height = 4.dp).background(c.hairline, CircleShape))
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Space.page)
                .padding(top = Space.s, bottom = Space.xl)
                // A sheet is its own window: export its test tags too (HopRoot does it for the app's).
                .semantics { testTagsAsResourceId = true }
                .then(if (tag != null) Modifier.testTag(tag) else Modifier),
            content = content,
        )
    }
}
