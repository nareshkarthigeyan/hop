package social.hop

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import social.hop.ui.jam.JamCrowd
import social.hop.ui.theme.HopTheme

/**
 * Not a test of behaviour: draws the Jam player's stage ([JamCrowd]) for 1, 2, 4 and 8
 * listeners and saves PNGs to the app's external files dir (shots/jam-stage-N.png).
 */
@RunWith(AndroidJUnit4::class)
class JamStageShots {
    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = listOf("Maya Fern", "Kenji Oak", "Aria Stone", "Leo Brook", "Ivy Moss", "Noor Vale", "Sam Reed", "Tess Lark")

    private fun person(i: Int) = testPeer(names[i]).copy(
        feed = "@" + ('a' + i).toString().repeat(52),
        avatarSeed = ByteArray(32) { ((it * 37 + i * 71 + 13) and 0xFF).toByte() },
    )

    @Test
    fun stages() {
        var n by androidx.compose.runtime.mutableIntStateOf(1)
        rule.setContent {
            HopTheme {
                Box(Modifier.background(HopTheme.colors.background).padding(16.dp).testTag("stage")) {
                    JamCrowd(List(n) { person(it) }, Modifier.width(360.dp).height(220.dp))
                }
            }
        }
        val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        for (count in listOf(1, 2, 4, 8)) {
            n = count
            rule.waitForIdle()
            val bmp = rule.onNodeWithTag("stage").captureToImage().asAndroidBitmap()
            File(dir, "jam-stage-$count.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
