package social.hop.screenshots

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import social.hop.ui.theme.HopTheme

/**
 * Base class for JVM screenshot tests (Roborazzi on Robolectric, no emulator).
 *
 * Every test runs on a 1080 x 2400 px, 420 dpi phone with a plain [Application]
 * (HopApp, the core and the services never start), and renders with Hop's theme.
 * Call [shot] (one theme) or [shots] (light and dark) with any composable and fake
 * data; the PNG lands in `android/app/screenshots/<name>.png`.
 *
 * Run: `./gradlew :app:recordRoborazziDebug` (see docs/E2E.md). Plain
 * `testDebugUnitTest` skips this package.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = Phone.QUALIFIERS, application = Application::class)
abstract class ScreenshotTest {

    /** Renders [content] in Hop's theme and writes `<name>.png`. */
    protected fun shot(
        name: String,
        dark: Boolean = false,
        frame: Frame = Frame.Phone,
        palette: social.hop.ui.theme.HopPalette = social.hop.ui.theme.HopPalette.Hop,
        content: @Composable () -> Unit,
    ) {
        captureRoboImage(filePath = "${outputDir()}/$name.png") {
            HopTheme(darkTheme = dark, reducedMotion = true, palette = palette) {
                Framed(frame, content)
            }
        }
    }

    /** `<name>-light.png` and `<name>-dark.png`. */
    protected fun shots(name: String, frame: Frame = Frame.Phone, content: @Composable () -> Unit) {
        shot("$name-light", dark = false, frame = frame, content = content)
        shot("$name-dark", dark = true, frame = frame, content = content)
    }

    /** The PNG [shot] wrote for [name]. */
    protected fun outputFile(name: String): java.io.File = java.io.File("${outputDir()}/$name.png")

    @OptIn(ExperimentalRoborazziApi::class)
    private fun outputDir(): String = roborazziSystemPropertyOutputDirectory()
}

/** What a shot is drawn into. */
sealed interface Frame {
    /** A whole phone screen, exactly [Phone.WIDTH_PX] x [Phone.HEIGHT_PX], on the theme background. */
    data object Phone : Frame

    /** Wraps the content with a 16 dp margin on the theme background (components, rows). */
    data object Component : Frame

    /** Exactly [px] x [px] pixels on [background] (icons at launcher sizes); null = transparent. */
    data class Pixels(val px: Int, val background: Color? = null) : Frame

    /** A smaller phone screen, [width] x [height] dp, on the theme background. */
    data class Screen(val width: Int, val height: Int) : Frame
}

object Phone {
    const val WIDTH_PX = 1080
    const val HEIGHT_PX = 2400
    const val DPI = 420

    /** A window a touch larger than 1080 x 2400 at 420 dpi; [Frame.Phone] crops to the exact size. */
    const val QUALIFIERS = "w412dp-h915dp-port-420dpi"
}

@Composable
private fun Framed(frame: Frame, content: @Composable () -> Unit) {
    val px = with(LocalDensity.current) { { n: Int -> n.toDp() } }
    when (frame) {
        Frame.Phone -> Box(Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX)).background(HopTheme.colors.background)) { content() }
        Frame.Component -> Box(Modifier.background(HopTheme.colors.background).padding(16.dp)) { content() }
        is Frame.Screen -> Box(Modifier.size(frame.width.dp, frame.height.dp).background(HopTheme.colors.background)) { content() }
        is Frame.Pixels -> Box(Modifier.size(px(frame.px)).let { m -> frame.background?.let { m.background(it) } ?: m }) { content() }
    }
}
