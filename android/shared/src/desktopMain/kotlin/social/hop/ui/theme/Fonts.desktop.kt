package social.hop.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.loadXmlImageVector
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import org.xml.sax.InputSource

/* The same files as Android's res/ (font/, drawable/), on the desktop classpath (shared/build.gradle.kts). */

internal actual fun interFontFamily(): FontFamily = FontFamily(
    Font("font/inter_regular.ttf", FontWeight.Normal),
    Font("font/inter_medium.ttf", FontWeight.Medium),
    Font("font/inter_semibold.ttf", FontWeight.SemiBold),
    Font("font/inter_bold.ttf", FontWeight.Bold),
)

internal actual val hopPlatformTextStyle: PlatformTextStyle? = null

@Composable
private fun drawable(name: String): Painter {
    val density = LocalDensity.current
    val vector = remember(name, density) {
        val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("drawable/$name.xml")
            ?: error("missing drawable/$name.xml")
        stream.use { loadXmlImageVector(InputSource(it), density) }
    }
    return rememberVectorPainter(vector)
}

@Composable
internal actual fun hopMarkPainter(): Painter = drawable("hop_mark")

@Composable
internal actual fun hopWordmarkPainter(): Painter = drawable("hop_wordmark")
