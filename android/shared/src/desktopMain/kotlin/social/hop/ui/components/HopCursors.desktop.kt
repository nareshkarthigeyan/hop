package social.hop.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerIcon
import social.hop.ui.theme.HopColors
import java.awt.BasicStroke
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.image.BaseMultiResolutionImage
import java.awt.image.BufferedImage

@Composable
actual fun rememberHopCursors(colors: HopColors): HopCursors {
    val fill = colors.accent
    val ink = colors.text
    val paper = colors.background
    return remember(fill, ink, paper) {
        runCatching { HopCursorArt.cursors(fill, ink, paper) }
            .getOrElse { HopCursors(PointerIcon.Default, PointerIcon.Hand, PointerIcon.Text) }
    }
}

/**
 * Draws the pointers on a 24-unit grid (the brand's grid), as a multi-resolution image so they
 * stay sharp on Retina screens: 32 px for 1x and 64 px for 2x.
 */
object HopCursorArt {
    /** The arrow, tip at (3, 2): with 1 px per unit at 1x, that is also the hotspot. */
    private fun arrow(): Path2D.Float = Path2D.Float().apply {
        moveTo(3f, 2f); lineTo(3f, 19.5f); lineTo(7.6f, 15.3f); lineTo(10.5f, 21.6f)
        lineTo(13.6f, 20.2f); lineTo(10.8f, 14.1f); lineTo(17f, 14f); closePath()
    }

    private fun beam(): Path2D.Float = Path2D.Float().apply {
        moveTo(8f, 3f); lineTo(16f, 3f); moveTo(12f, 3f); lineTo(12f, 20f); moveTo(8f, 20f); lineTo(16f, 20f)
    }

    enum class Kind { Arrow, Link, Text }

    fun cursors(fill: Color, ink: Color, paper: Color): HopCursors = HopCursors(
        arrow = icon(Kind.Arrow, fill, ink, paper, Point(3, 2), "hop-arrow"),
        link = icon(Kind.Link, fill, ink, paper, Point(3, 2), "hop-link"),
        text = icon(Kind.Text, fill, ink, paper, Point(12, 11), "hop-text"),
    )

    private fun icon(kind: Kind, fill: Color, ink: Color, paper: Color, hot: Point, name: String): PointerIcon {
        val img = BaseMultiResolutionImage(draw(kind, fill, ink, paper, 1), draw(kind, fill, ink, paper, 2))
        return PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(img, hot, name))
    }

    /** One frame of [kind] at [scale] (1 = 32 px). Public for the screenshot test. */
    fun draw(kind: Kind, fill: Color, ink: Color, paper: Color, scale: Int): BufferedImage {
        val px = 32 * scale
        val img = BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        val unit = px / 24f * 0.75f // the art fills 24 of 32 units: room for the outline
        g.scale(unit.toDouble(), unit.toDouble())
        val fillC = java.awt.Color(fill.toArgb(), true)
        val inkC = java.awt.Color(ink.toArgb(), true)
        val paperC = java.awt.Color(paper.toArgb(), true)
        when (kind) {
            Kind.Arrow, Kind.Link -> {
                val a = arrow()
                g.color = fillC; g.fill(a)
                g.color = inkC; g.stroke = BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(a)
                if (kind == Kind.Link) {
                    // The post that has landed: a dot in ink, ringed in the page colour.
                    val dot = Ellipse2D.Float(17.6f - 2.6f, 8.4f - 2.6f, 5.2f, 5.2f)
                    g.color = inkC; g.fill(dot)
                    g.color = paperC; g.stroke = BasicStroke(1f); g.draw(dot)
                }
            }
            Kind.Text -> {
                val b = beam()
                g.color = inkC; g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(b)
                g.color = fillC; g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(b)
            }
        }
        g.dispose()
        return img
    }
}
