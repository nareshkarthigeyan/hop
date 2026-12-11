package social.hop.ui.messages

import android.graphics.Bitmap
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.ui.graphics.nativeCanvas
import social.hop.data.DoodleMark
import social.hop.data.Stroke

/** Renders a doodle into a bitmap [w]×[h]: the photo, the strokes (erasers reveal the photo), the marks. */
internal actual fun renderDoodle(w: Int, h: Int, background: Bitmap?, strokes: List<Stroke>, marks: List<DoodleMark>, paper: Int): Bitmap {
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    if (background != null) {
        canvas.drawBitmap(background, null, android.graphics.Rect(0, 0, w, h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
    } else {
        canvas.drawColor(paper)
    }
    val layer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val lc = android.graphics.Canvas(layer)
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = s.width * w
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            color = s.color.toInt()
            if (s.erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val path = android.graphics.Path()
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
    canvas.drawBitmap(layer, 0f, 0f, null)
    layer.recycle()
    for (m in marks) {
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = m.size * w
            color = m.color.toInt()
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
            setShadowLayer(4f, 0f, 1f, 0x55000000)
        }
        canvas.drawText(m.text, m.x * w, m.y * h + paint.textSize / 3, paint)
    }
    return out
}

internal actual fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDoodleMark(m: DoodleMark) {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = m.size * size.width
        color = m.color.toInt()
        textAlign = android.graphics.Paint.Align.CENTER
        isFakeBoldText = true
        setShadowLayer(4f, 0f, 1f, 0x55000000)
    }
    drawContext.canvas.nativeCanvas.drawText(m.text, m.x * size.width, m.y * size.height + paint.textSize / 3, paint)
}
