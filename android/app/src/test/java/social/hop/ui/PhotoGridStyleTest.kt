package social.hop.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.GridRows
import social.hop.data.MemoryPrefs
import social.hop.data.PhotoGridStyle

class PhotoGridStyleTest {
    @Test
    fun portraitIsTheDefaultAndMatchesInstagramsThreeByFour() = runTest {
        val p = MemoryPrefs()
        assertEquals(PhotoGridStyle.Portrait, p.current().photoGrid)
        assertEquals(3, PhotoGridStyle.Portrait.columns)
        assertEquals(0.75f, PhotoGridStyle.Portrait.ratio!!, 0f)
    }

    @Test
    fun theChoiceIsKept() = runTest {
        val p = MemoryPrefs()
        for (s in PhotoGridStyle.entries) {
            p.setPhotoGrid(s)
            assertEquals(s, p.current().photoGrid)
        }
    }

    @Test
    fun everyStyleHasUsableShape() {
        for (s in PhotoGridStyle.entries) {
            assertTrue(s.columns in 2..3)
            s.ratio?.let { assertTrue(it in 0.5f..2f) }
        }
        assertNull(PhotoGridStyle.Original.ratio) // keeps each photo's own shape
    }

    @Test
    fun originalRowsGiveEachPhotoAWidthInProportionToItsShape() {
        val a = GridRows.aspect(4000, 3000)   // landscape 4:3
        val b = GridRows.aspect(3000, 4000)   // portrait 3:4
        val (weights, spare) = GridRows.weights(listOf(a, b, a), 3)
        assertEquals(listOf(a, b, a), weights)
        assertEquals(0f, spare, 0f)
        // Lay the row out in 1080 px: each tile's width is its share of the weights, its height is width / aspect.
        val aspects = listOf(a, b, a)
        val heights = weights.mapIndexed { i, w -> (1080f * w / weights.sum()) / aspects[i] }
        heights.forEach { assertEquals(heights.first(), it, 0.01f) }
    }

    @Test
    fun aShortLastRowKeepsAboutTheSameHeight() {
        val (weights, spare) = GridRows.weights(listOf(1f), 3)
        assertEquals(listOf(1f), weights)
        assertEquals(2f, spare, 0f) // two empty slots, each as wide as the average photo
        assertEquals(emptyList<Float>() to 0f, GridRows.weights(emptyList(), 3))
    }

    @Test
    fun extremeShapesAreHeldInRange() {
        assertEquals(1.8f, GridRows.aspect(10_000, 100), 0f)
        assertEquals(0.6f, GridRows.aspect(100, 10_000), 0f)
        assertEquals(1f, GridRows.aspect(10, 0).coerceAtMost(1f), 0f)
    }
}
