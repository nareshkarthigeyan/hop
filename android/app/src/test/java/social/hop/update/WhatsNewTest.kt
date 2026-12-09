package social.hop.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.data.feed.Draft
import social.hop.update.MemoryUpdateStore
import social.hop.update.Release
import social.hop.update.ReleaseSource
import social.hop.update.UpdateManager
import social.hop.update.WhatsNew

class WhatsNewTest {
    private fun manager(version: String, store: MemoryUpdateStore) =
        UpdateManager(null, object : ReleaseSource { override suspend fun latest(): Release? = null }, store, CoroutineScope(Dispatchers.Unconfined), version)

    @Test
    fun onlyNewFeatureReleasesCount() {
        assertTrue(WhatsNew.isNewerRelease("0.5.0", "0.4.1"))
        assertTrue(WhatsNew.isNewerRelease("0.5.0", null))
        assertFalse(WhatsNew.isNewerRelease("0.5.2", "0.5.0"))
        assertFalse(WhatsNew.isNewerRelease("0.4.1", "0.5.0"))
    }

    @Test
    fun showsOnceAfterAnUpdateAndNeverOnAFreshInstall() {
        val fresh = MemoryUpdateStore()
        assertNull(manager("0.5.0", fresh).whatsNew(upgraded = false))
        assertEquals("0.5.0", fresh.seenVersion)

        val upgraded = MemoryUpdateStore()
        val m = manager("0.5.0", upgraded)
        assertNotNull(m.whatsNew(upgraded = true))
        m.whatsNewSeen()
        assertNull(m.whatsNew(upgraded = true))

        val patch = MemoryUpdateStore().apply { seenVersion = "0.5.0" }
        assertNull(manager("0.5.1", patch).whatsNew(upgraded = true))
    }

    @Test
    fun threadDraftsKeepTheirLaterPosts() {
        val d = Draft(id = "d1", text = "first", updatedAt = 1, more = listOf("second", "third"))
        assertEquals(listOf(d), social.hop.data.feed.FeedLocalCodec.decodeDrafts(social.hop.data.feed.FeedLocalCodec.encodeDrafts(listOf(d))))
        assertFalse(Draft(id = "d2", text = "", updatedAt = 1, more = listOf("x")).isEmpty)
    }
}
