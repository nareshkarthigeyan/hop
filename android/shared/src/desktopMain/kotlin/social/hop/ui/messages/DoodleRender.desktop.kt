package social.hop.ui.messages

import androidx.compose.ui.graphics.nativeCanvas
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PaintStrokeCap
import org.jetbrains.skia.PaintStrokeJoin
import org.jetbrains.skia.Path
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.TextLine
import social.hop.data.DoodleMark
import social.hop.data.Stroke
import social.hop.media.Bitmap

/** The Android renderer (DoodleRender.android.kt) drawn with Skia: same strokes, same marks. */
internal actual fun renderDoodle(w: Int, h: Int, background: Bitmap?, strokes: List<Stroke>, marks: List<DoodleMark>, paper: Int): Bitmap {
    val surface = Surface.makeRasterN32Premul(w, h)
    val canvas = surface.canvas
    if (background != null) {
        canvas.drawImageRect(background.image, Rect.makeWH(w.toFloat(), h.toFloat()))
    } else {
        canvas.clear(paper)
    }
    val layerSurface = Surface.makeRasterN32Premul(w, h)
    val lc = layerSurface.canvas
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val paint = Paint().apply {
            isAntiAlias = true
            mode = PaintMode.STROKE
            strokeWidth = s.width * w
            strokeCap = PaintStrokeCap.ROUND
            strokeJoin = PaintStrokeJoin.ROUND
            color = s.color.toInt()
            if (s.erase) blendMode = BlendMode.CLEAR
        }
        val path = Path()
        s.points.forEachIndexed { i, (x, y) ->
            if (i == 0) path.moveTo(x * w, y * h) else {
                val (px, py) = s.points[i - 1]
                path.quadTo(px * w, py * h, (px + x) / 2 * w, (py + y) / 2 * h)
            }
        }
        val (lx, ly) = s.points.last()
        path.lineTo(lx * w, ly * h)
        if (s.points.size == 1) path.lineTo(lx * w + 0.1f, ly * h)
        lc.drawPath(path, paint)
    }
    canvas.drawImage(layerSurface.makeImageSnapshot(), 0f, 0f)
    val typeface = FontMgr.default.matchFamilyStyle(null, FontStyle.BOLD)
    for (m in marks) {
        val font = Font(typeface, m.size * w)
        val line = TextLine.make(m.text, font)
        val paint = Paint().apply { isAntiAlias = true; color = m.color.toInt() }
        canvas.drawTextLine(line, m.x * w - line.width / 2, m.y * h + font.size / 3, paint)
    }
    return Bitmap(surface.makeImageSnapshot())
}

internal actual fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDoodleMark(m: DoodleMark) {
    val font = Font(FontMgr.default.matchFamilyStyle(null, FontStyle.BOLD), m.size * size.width)
    val line = TextLine.make(m.text, font)
    val paint = Paint().apply { isAntiAlias = true; color = m.color.toInt() }
    drawContext.canvas.nativeCanvas.drawTextLine(line, m.x * size.width - line.width / 2, m.y * size.height + font.size / 3, paint)
}
