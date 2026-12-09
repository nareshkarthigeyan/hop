package social.hop.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.model.PostImage
import social.hop.media.ViewerRequest

class ViewerSaveTest {
    private val images = listOf(PostImage("h", 10, 10, ByteArray(0), true))
    private val me = TestData.person("me", hop = 0)
    private val friend = TestData.person("kenji")

    @Test
    fun onlyMyOwnPhotosCanBeSaved() {
        assertTrue(ViewerRequest(images, 0, TestData.post("a", me, 1)).canSave)
        assertFalse(ViewerRequest(images, 0, TestData.post("b", friend, 1)).canSave)
    }

    @Test
    fun imagesWithNoPostCannotBeSaved() {
        assertFalse(ViewerRequest(images, 0).canSave)
    }
}
