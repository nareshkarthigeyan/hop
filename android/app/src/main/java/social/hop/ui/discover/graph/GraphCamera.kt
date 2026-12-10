package social.hop.ui.discover.graph

import kotlin.math.abs
import kotlin.math.min

/**
 * Pan and zoom over the graph. World units are dp with the origin at "me"; the
 * screen origin is the top left of the canvas, in px. [panX]/[panY] move the
 * world origin away from the canvas centre, in px.
 */
class GraphCamera(
    var scale: Float = 1f,
    var panX: Float = 0f,
    var panY: Float = 0f,
) {
    var minScale: Float = 0.4f
    var maxScale: Float = 3f

    fun screenX(wx: Float, centreX: Float, density: Float) = centreX + panX + wx * density * scale
    fun screenY(wy: Float, centreY: Float, density: Float) = centreY + panY + wy * density * scale
    fun worldX(sx: Float, centreX: Float, density: Float) = (sx - centreX - panX) / (density * scale)
    fun worldY(sy: Float, centreY: Float, density: Float) = (sy - centreY - panY) / (density * scale)

    /** Zooms by [factor] keeping the point under ([focusX], [focusY]) where it is. */
    fun zoomBy(factor: Float, focusX: Float, focusY: Float, centreX: Float, centreY: Float) {
        val next = (scale * factor).coerceIn(minScale, maxScale)
        val k = next / scale
        panX = (focusX - centreX) - (focusX - centreX - panX) * k
        panY = (focusY - centreY) - (focusY - centreY - panY) * k
        scale = next
    }

    fun panBy(dx: Float, dy: Float) {
        panX += dx
        panY += dy
    }

    /**
     * Keeps part of the graph on screen: the graph, [extentDp] in radius, may move
     * until its nearest edge reaches half way from the centre to the side.
     */
    fun clampPan(extentDp: Float, halfWidth: Float, halfHeight: Float, density: Float) {
        val r = extentDp * density * scale
        panX = panX.coerceIn(-(r + halfWidth / 2f), r + halfWidth / 2f)
        panY = panY.coerceIn(-(r + halfHeight / 2f), r + halfHeight / 2f)
    }

    fun set(scale: Float, panX: Float, panY: Float) {
        this.scale = scale
        this.panX = panX
        this.panY = panY
    }

    val isHome: Boolean get() = abs(panX) < 0.5f && abs(panY) < 0.5f

    companion object {
        /** The scale at which a graph [extentDp] in radius fits a canvas, leaving [marginPx] at the sides; capped at 1.2. */
        fun fitScale(extentDp: Float, halfWidth: Float, halfHeight: Float, density: Float, marginPx: Float): Float {
            if (extentDp <= 0f) return 1f
            val room = min(halfWidth, halfHeight) - marginPx
            return (room / (extentDp * density)).coerceIn(0.3f, 1.2f)
        }
    }
}
