package social.hop.media

import androidx.compose.ui.geometry.Offset

/** The viewer's pinch and pan arithmetic, kept apart from the gesture code so it can be tested. */
object ZoomMath {
    const val MAX_SCALE = 5f

    /**
     * The scale and offset after a gesture step. [centroid] is where the fingers are; it is
     * unspecified (NaN) when none is down, as on the event that ends a gesture. Such a step, or
     * any non-finite input, changes nothing: a NaN offset would draw the image nowhere (a black
     * screen) for good.
     */
    fun next(scale: Float, offset: Offset, zoom: Float, pan: Offset, centroid: Offset, width: Float, height: Float): Pair<Float, Offset> {
        if (!centroid.isFinite() || !pan.isFinite() || !zoom.isFinite() || scale <= 0f) return scale to offset
        val newScale = (scale * zoom).coerceIn(1f, MAX_SCALE)
        val center = Offset(width / 2f, height / 2f)
        val moved = offset + pan + (centroid - center - offset) * (1 - newScale / scale)
        val maxX = width * (newScale - 1) / 2f
        val maxY = height * (newScale - 1) / 2f
        val clamped = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
        return if (clamped.isFinite()) newScale to clamped else scale to offset
    }

    private fun Offset.isFinite() = x.isFinite() && y.isFinite()
}
