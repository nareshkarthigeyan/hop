package social.hop.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import social.hop.ui.theme.HopTheme

/** What the computer can't do yet (docs/DESKTOP.md, phase 2): a quiet card that says so. */
@Composable
fun OnYourPhone(title: String, text: String = "Open it on your phone for now.", modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    Column(
        modifier.fillMaxWidth().background(c.raised, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp).testTag("on-your-phone"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = HopTheme.type.body, color = c.text)
        Text(text, style = HopTheme.type.caption, color = c.secondary)
    }
}
