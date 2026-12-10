package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * A bottom sheet as the app shows it ([social.hop.ui.components.HopSheet]): [behind] dimmed by
 * the scrim, and the sheet anchored to the bottom with rounded top corners and its handle,
 * wrapping its content (scrolling past ~92% of the height, like the real one). Static, because
 * a ModalBottomSheet opens in its own window that screenshots can't capture.
 */
@Composable
fun SheetShot(behind: @Composable () -> Unit, sheet: @Composable ColumnScope.() -> Unit) {
    val c = HopTheme.colors
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(c.background)) { behind() }
        Box(Modifier.fillMaxSize().background(c.scrim))
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.92f)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(c.surface),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = Space.s).size(width = 36.dp, height = 4.dp).background(c.hairline, CircleShape))
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Space.page)
                    .padding(top = Space.s, bottom = Space.xl),
                content = sheet,
            )
        }
    }
}
