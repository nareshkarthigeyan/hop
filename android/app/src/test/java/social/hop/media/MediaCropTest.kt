package social.hop.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.photo.PhotoCrop

class MediaCropTest {
    private fun ints(r: FloatArray) = r.map { Math.round(it) }.toIntArray()

    @Test
    fun atRestTheCropIsTheCentredWindowOfTheFramesShape() {
        for ((w, h, ratio) in listOf(Triple(2000, 1000, 1f), Triple(1000, 2000, 0.8f), Triple(3000, 4000, 16f / 9f))) {
            val c = PhotoCrop.centerRect(w, h, ratio)
            val want = intArrayOf(c[0], c[1], c[0] + c[2], c[1] + c[3])
            val got = ints(MediaCrop.rect(w, h, ratio, CropSpec()))
            for (k in 0 until 4) assertEquals("$w x $h at $ratio", want[k].toFloat(), got[k].toFloat(), 1f)
        }
    }

    @Test
    fun theFramesOwnShapeAtRestKeepsTheWholePhoto() {
        assertArrayEquals(intArrayOf(0, 0, 1200, 900), ints(MediaCrop.rect(1200, 900, 1200f / 900f, CropSpec())))
    }

    @Test
    fun zoomStaysBetweenOneAndTheMaximumAndTheWindowInsideThePhoto() {
        val tooFar = MediaCrop.clamp(1000, 1000, 1f, CropSpec(zoom = 50f, cx = 2f, cy = -1f))
        assertEquals(MediaCrop.MAX_ZOOM, tooFar.zoom, 0f)
        val r = MediaCrop.rect(1000, 1000, 1f, tooFar)
        assertEquals(800f, r[0], 0.5f) // window 200 wide, pushed against the right edge
        assertEquals(0f, r[1], 0.5f)
        assertEquals(1f, MediaCrop.clamp(1000, 1000, 1f, CropSpec(zoom = 0.2f)).zoom, 0f)
        // At zoom 1 a square in a square photo can't move.
        assertEquals(0.5f, MediaCrop.clamp(1000, 1000, 1f, CropSpec(cx = 0.9f)).cx, 0f)
    }

    @Test
    fun pinchKeepsThePhotoPointUnderTheFingers() {
        val w = 2000
        val h = 1000
        val view = 500f
        val start = CropSpec()
        val before = MediaCrop.rect(w, h, 1f, start)
        val fx = 100f
        val fy = 300f
        val pointX = before[0] + fx * (before[2] - before[0]) / view
        val pointY = before[1] + fy * (before[3] - before[1]) / view
        val zoomed = MediaCrop.transform(w, h, 1f, start, view, 0f, 0f, 2f, fx, fy)
        assertEquals(2f, zoomed.zoom, 1e-4f)
        val after = MediaCrop.rect(w, h, 1f, zoomed)
        assertEquals(pointX, after[0] + fx * (after[2] - after[0]) / view, 0.5f)
        assertEquals(pointY, after[1] + fy * (after[3] - after[1]) / view, 0.5f)
    }

    @Test
    fun draggingRightShowsMoreOfTheLeftOfThePhoto() {
        val start = CropSpec()
        val moved = MediaCrop.transform(2000, 1000, 1f, start, 500f, 100f, 0f, 1f, 250f, 250f)
        // 100 frame px at 2 photo px per frame px: the window moves 200 px left.
        assertEquals(start.cx - 200f / 2000f, moved.cx, 1e-4f)
        // And never past the edge.
        val far = MediaCrop.transform(2000, 1000, 1f, start, 500f, 10_000f, 0f, 1f, 250f, 250f)
        assertEquals(0f, MediaCrop.rect(2000, 1000, 1f, far)[0], 0.5f)
    }

    @Test
    fun placementDrawsTheWindowExactlyOverTheFrame() {
        val spec = CropSpec(zoom = 2f, cx = 0.3f, cy = 0.6f)
        val r = MediaCrop.rect(1600, 1200, 0.8f, spec)
        val p = MediaCrop.placement(1600, 1200, 0.8f, spec, 400f)
        val s = p[2] / 1600f
        assertEquals(0f, p[0] + r[0] * s, 0.01f)
        assertEquals(400f, p[0] + r[2] * s, 0.01f)
        assertEquals(500f, (r[3] - r[1]) * s, 0.01f) // a 4:5 frame 400 px wide is 500 px tall
    }

    @Test
    fun pixelsAreAlwaysAValidBitmapRegion() {
        for (spec in listOf(CropSpec(), CropSpec(5f, 1f, 1f), CropSpec(3f, 0f, 0f))) {
            for (ratio in listOf(0.8f, 1f, 16f / 9f, 3f)) {
                val p = MediaCrop.pixels(1601, 999, ratio, spec)
                assertTrue(p[0] >= 0 && p[1] >= 0 && p[2] >= 1 && p[3] >= 1)
                assertTrue(p[0] + p[2] <= 1601 && p[1] + p[3] <= 999)
            }
        }
    }
}
