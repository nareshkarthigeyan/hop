package social.hop.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.photo.PhotoCrop
import social.hop.ui.photo.PhotoRatio

class PhotoCropTest {
    @Test
    fun landscapeToSquareKeepsTheCentre() {
        assertArrayEquals(intArrayOf(500, 0, 1000, 1000), PhotoCrop.centerRect(2000, 1000, 1f))
    }

    @Test
    fun portraitToSquareKeepsTheCentre() {
        assertArrayEquals(intArrayOf(0, 500, 1000, 1000), PhotoCrop.centerRect(1000, 2000, 1f))
    }

    @Test
    fun alreadyTheRightShapeIsUntouched() {
        assertArrayEquals(intArrayOf(0, 0, 800, 1000), PhotoCrop.centerRect(800, 1000, PhotoRatio.Portrait.value!!))
    }

    @Test
    fun squareToFourByFiveCutsHeight() {
        val r = PhotoCrop.centerRect(1000, 1000, PhotoRatio.Portrait.value!!)
        assertEquals(800, r[2])
        assertEquals(1000, r[3])
        assertEquals(100, r[0])
    }

    @Test
    fun landscapeSixteenByNineFromAPhone() {
        val r = PhotoCrop.centerRect(3000, 4000, PhotoRatio.Landscape.value!!)
        assertEquals(3000, r[2])
        assertEquals(1687, r[3])
        assertEquals(1156, r[1])
    }

    @Test
    fun originalKeepsEveryPhotoWhole() {
        assertEquals(null, PhotoRatio.Original.value)
        assertTrue(PhotoRatio.entries.first() == PhotoRatio.Original)
    }

    @Test
    fun cropAlwaysStaysInsideTheImageAndIsNeverEmpty() {
        for (w in listOf(1, 3, 97, 1280, 4000)) for (h in listOf(1, 5, 101, 1280, 3000)) for (ratio in listOf(1f, 0.8f, 16f / 9f)) {
            val (x, y, cw, ch) = PhotoCrop.centerRect(w, h, ratio).toList()
            assertTrue("$w x $h @ $ratio", cw >= 1 && ch >= 1 && x >= 0 && y >= 0 && x + cw <= w && y + ch <= h)
        }
    }
}
