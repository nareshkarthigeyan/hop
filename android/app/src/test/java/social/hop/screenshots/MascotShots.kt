package social.hop.screenshots

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.ui.mascot.Mascot
import social.hop.ui.mascot.MascotAccessoryRow
import social.hop.ui.mascot.MascotAvatarGrid
import social.hop.ui.mascot.MascotAvatarSizes
import social.hop.ui.mascot.MascotCountRow
import social.hop.ui.mascot.MascotPose
import social.hop.ui.mascot.MascotPoseGrid
import social.hop.ui.theme.HopTheme

/** The mascot (#114) and default avatars (#115): every pose light and dark, heads, accessories, avatars. */
class MascotShots : ScreenshotTest() {

    @Test
    fun eachPose() {
        for (pose in MascotPose.entries) {
            val count = when (pose) {
                MascotPose.Waving, MascotPose.Celebrating -> 3
                else -> 2
            }
            shots("mascot-pose-${pose.name.lowercase()}", Frame.Component) {
                Mascot(pose, width = 300.dp, height = 210.dp, count = count, animate = false)
            }
        }
    }

    @Test
    fun poseSheet() = shots("mascot-poses") {
        Column(Modifier.padding(top = 24.dp)) {
            Title("Poses")
            MascotPoseGrid()
        }
    }

    @Test
    fun heads() = shots("mascot-heads") {
        Column(Modifier.padding(top = 24.dp)) {
            Title("Heads: 1, 2, 3, 5")
            MascotCountRow(counts = listOf(1, 2, 3, 5), avatarColours = false)
        }
    }

    @Test
    fun moreHeadsAndAccessories() = shots("mascot-heads-more") {
        Column(Modifier.padding(top = 24.dp)) {
            Title("7, 10 ('+N') and per-head colours")
            MascotCountRow(counts = listOf(7, 10))
            Spacer(Modifier.height(16.dp))
            Title("Accessories")
            MascotAccessoryRow()
        }
    }

    @Test
    fun avatarGrid() = shots("avatar-grid") {
        Column(Modifier.padding(top = 24.dp)) {
            Title("40 default avatars")
            MascotAvatarGrid()
            Spacer(Modifier.height(16.dp))
            Title("24, 32, 48, 64 dp")
            MascotAvatarSizes()
        }
    }

    @androidx.compose.runtime.Composable
    private fun Title(text: String) {
        Text(text, style = HopTheme.type.title, color = HopTheme.colors.text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}
