package social.hop.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.Stroke
import social.hop.data.feed.Draft
import social.hop.data.feed.DoodleDrafts
import social.hop.data.feed.FeedLocalCodec
import social.hop.data.fake.FakeBackend
import social.hop.ui.compose.ComposeViewModel

/** #124: a doodle on a post: drawn, changed, removed, kept with the draft, posted as a picture. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DoodlePostTest {
    private val now = 1_765_190_000_000L
    private lateinit var backend: FakeBackend
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        backend = FakeBackend({ now }, startOnboarded = true)
        container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun doodle(color: Int = 0xFFE8453C.toInt()) = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!what() && System.currentTimeMillis() < until) {
            Thread.sleep(20)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
        assertTrue(what())
    }

    @Test
    fun aDoodleIsOnePictureThatCanBeChangedOrRemoved() {
        val vm = ComposeViewModel(container, null, null)
        assertTrue(vm.state.value.canDoodle)
        vm.openDoodle()
        assertTrue(vm.state.value.doodling)
        vm.doodleHistory.add(Stroke(listOf(0.1f to 0.1f, 0.5f to 0.5f), 0xFFE8453C, 0.01f, false))
        vm.setDoodle(doodle())
        assertFalse(vm.state.value.doodling)
        waitFor { vm.state.value.images.singleOrNull()?.input != null }
        val first = vm.state.value.doodle!!
        assertTrue(vm.state.value.canSend)
        // Opened again and changed: still one picture, in the same place.
        vm.openDoodle()
        vm.setDoodle(doodle(0xFF2E7D3A.toInt()))
        assertEquals(1, vm.state.value.images.size)
        assertEquals(first.key, vm.state.value.doodle?.key)
        // Closing the canvas without Done takes back what was drawn since it opened.
        vm.openDoodle()
        vm.doodleHistory.add(Stroke(listOf(0.2f to 0.2f), 0xFF000000, 0.01f, false))
        vm.closeDoodle()
        assertEquals(1, vm.doodleHistory.size)
        // Removed: the strokes go with it.
        vm.removeImage(first.key)
        assertNull(vm.state.value.doodle)
        assertEquals(0, vm.doodleHistory.size)
        // Not with a poll.
        vm.togglePoll()
        assertFalse(vm.state.value.canDoodle)
    }

    @Test
    fun theDraftKeepsTheDoodle() {
        val vm = ComposeViewModel(container, null, null)
        vm.onText("Made this on the train")
        vm.setDoodle(doodle())
        assertEquals("Saved to drafts", vm.keepDraft())
        val d = container.feedLocal.state.value.drafts.single()
        assertTrue(d.doodle)
        assertEquals(listOf(d), FeedLocalCodec.decodeDrafts(FeedLocalCodec.encodeDrafts(listOf(d))))
        // A doodle alone is worth keeping.
        assertFalse(Draft("x", "", updatedAt = 1, doodle = true).isEmpty)
    }

    @Test
    fun doodleFilesComeBackAndStaleOnesGo() {
        val dir = java.io.File(ApplicationProvider.getApplicationContext<Application>().filesDir, "dd-test")
        val store = DoodleDrafts(dir)
        store.save("d1", doodle(), keep = emptyList())
        assertNotNull(store.load("d1"))
        store.save("d2", doodle(), keep = listOf("d2"))
        assertNull(store.load("d1"))
        assertNotNull(store.load("d2"))
        store.delete("d2")
        assertNull(store.load("d2"))
        assertNull(DoodleDrafts(null).load("d2"))
    }

    @Test
    fun aPostedDoodleIsAPicture() {
        val vm = ComposeViewModel(container, null, null)
        vm.onText("Doodle of the day")
        vm.setDoodle(doodle())
        waitFor { vm.state.value.images.singleOrNull()?.input != null }
        vm.send()
        waitFor { vm.state.value.sent }
        val post = kotlinx.coroutines.runBlocking { backend.thread(container.justPosted.value!!).post }
        assertEquals(1, post.images.size)
    }
}
