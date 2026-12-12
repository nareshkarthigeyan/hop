package social.hop.screenshots

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import org.junit.Test
import social.hop.R
import social.hop.ui.theme.HopTheme

/**
 * The app icon (#114) from the real resources: the adaptive layers through circle and
 * squircle masks at 48, 96 and 192 px, the themed (monochrome) icon, the legacy PNGs
 * and the notification glyph.
 */
class IconShots : ScreenshotTest() {

    @Test
    fun adaptiveIconAtLauncherSizes() {
        for (px in listOf(48, 96, 192)) {
            shot("icon-circle-$px", frame = Frame.Pixels(px)) { Adaptive(px, CircleShape) }
            shot("icon-squircle-$px", frame = Frame.Pixels(px)) { Adaptive(px, Squircle) }
            shot("icon-themed-$px", frame = Frame.Pixels(px)) { Adaptive(px, CircleShape, themed = true) }
        }
    }

    @Test
    fun iconSheet() = shots("icon-sheet") {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Label("Adaptive icon: circle and squircle masks at 48, 96, 192 px")
            for (shape in listOf(CircleShape, Squircle)) {
                // On a wallpaper-ish backdrop, so the mask edge shows.
                Row(Modifier.background(Color(0xFF6E8CA8), androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Bottom) {
                    for (px in listOf(48, 96, 192)) Adaptive(px, shape)
                }
            }
            Label("Themed icon (Android 13+), legacy PNG, notification glyph")
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Adaptive(192, CircleShape, themed = true)
                // The legacy PNG straight from res/ (R.mipmap.ic_launcher resolves to the adaptive XML on API 26+).
                val legacy = android.graphics.BitmapFactory.decodeFile("src/main/res/mipmap-xxxhdpi/ic_launcher.png").asImageBitmap()
                Image(legacy, null, Modifier.size(px(192)))
                Box(Modifier.size(px(96)).background(Color(0xFF1F1F1F), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(painterResource(social.hop.shared.R.drawable.ic_stat_hop), null, Modifier.size(24.dp), tint = Color.White)
                }
            }
        }
    }

    @Composable
    private fun Label(text: String) = Text(text, style = HopTheme.type.headline, color = HopTheme.colors.text)

    @Composable
    private fun px(n: Int): Dp = with(LocalDensity.current) { n.toDp() }

    /** What a launcher shows: the middle 72 of the 108 dp layers, through [mask]. */
    @Composable
    private fun Adaptive(sizePx: Int, mask: Shape, themed: Boolean = false) {
        val full = px(sizePx * 108 / 72)
        Box(Modifier.size(px(sizePx)).clip(mask).background(if (themed) Color(0xFF2B3A4A) else Color.Transparent), contentAlignment = Alignment.Center) {
            // The oversized layers are centred, so the box shows their middle 72 dp.
            if (themed) {
                Image(
                    painterResource(R.drawable.ic_launcher_monochrome), null,
                    Modifier.requiredSize(full),
                    colorFilter = ColorFilter.tint(Color(0xFFCFE3F7)),
                )
            } else {
                Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.requiredSize(full))
                Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(full))
            }
        }
    }
}

/** A superellipse (n = 4), close to the squircle masks Samsung and Pixel launchers use. */
private val Squircle: Shape = GenericShape { size, _ ->
    val a = size.width / 2
    val b = size.height / 2
    for (i in 0..120) {
        val t = 2 * Math.PI * i / 120
        val c = cos(t)
        val s = sin(t)
        val x = a + a * sign(c) * abs(c).pow(0.5)
        val y = b + b * sign(s) * abs(s).pow(0.5)
        if (i == 0) moveTo(x.toFloat(), y.toFloat()) else lineTo(x.toFloat(), y.toFloat())
    }
    close()
}
