package social.hop.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import social.hop.ui.common.OnYourPhone

/** Custom sounds come to the desktop in phase 2. */
@Composable
actual fun SoundSettings() {
    OnYourPhone("Sounds", "Pick message and call sounds on your phone for now.", Modifier.padding(horizontal = 16.dp))
}
