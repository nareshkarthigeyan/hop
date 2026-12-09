package social.hop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.compose.ComposeMode
import social.hop.ui.compose.ComposeViewModel
import social.hop.ui.compose.Reorder

@OptIn(ExperimentalCoroutinesApi::class)
class MediaComposeTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var backend: FakeBackend
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
        container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { 1_765_190_000_000L })
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun theComposerSwitchesBetweenPostAndMediaKeepingTheText() = runTest(dispatcher) {
        val vm = ComposeViewModel(container, null, null)
        advanceUntilIdle()
        assertEquals(ComposeMode.Post, vm.state.value.mode)
        assertTrue(vm.state.value.switchable)
        vm.onText("Golden hour")
        vm.setMode(ComposeMode.Media)
        val s = vm.state.value
        assertEquals(ComposeMode.Media, s.mode)
        assertEquals("Golden hour", s.text)
        // A media post needs a photo; the text alone is a caption waiting for one.
        assertFalse(s.canSend)
        assertFalse(s.canThread)
        assertEquals(0, s.leftBehind(ComposeMode.Post))
        vm.setMode(ComposeMode.Post)
        assertEquals("Golden hour", vm.state.value.text)
        assertTrue(vm.state.value.canSend)
    }

    @Test
    fun shareMediaOpensInMediaModeAndRepliesStayPosts() = runTest(dispatcher) {
        val media = ComposeViewModel(container, null, null, startInMedia = true)
        advanceUntilIdle()
        assertEquals(ComposeMode.Media, media.state.value.mode)

        val target = backend.homeTimeline(5).first { it.repostedBy == null }
        val reply = ComposeViewModel(container, target.id, null, startInMedia = true)
        advanceUntilIdle()
        assertEquals(ComposeMode.Post, reply.state.value.mode)
        assertFalse(reply.state.value.switchable)
        reply.setMode(ComposeMode.Media)
        assertEquals(ComposeMode.Post, reply.state.value.mode)
    }

    @Test
    fun aMediaCaptionDoesNotFlowIntoAThread() = runTest(dispatcher) {
        val vm = ComposeViewModel(container, null, null, startInMedia = true)
        advanceUntilIdle()
        vm.onText("x".repeat(520))
        assertTrue(vm.state.value.more.isEmpty())
        assertEquals(520, vm.state.value.text.length)
    }

    @Test
    fun reorderMovesOneItemAndKeepsTheRest() {
        val l = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), Reorder.moved(l, 0, 2))
        assertEquals(listOf("d", "a", "b", "c"), Reorder.moved(l, 3, 0))
        assertEquals(l, Reorder.moved(l, 1, 1))
        assertEquals(listOf("b", "c", "d", "a"), Reorder.moved(l, 0, 99))
        assertEquals(emptyList<String>(), Reorder.moved(emptyList<String>(), 0, 1))
    }

    @Test
    fun aDragSwapsPastHalfAStepAndKeepsTheRemainderUnderTheFinger() {
        assertEquals(0 to 30f, Reorder.step(0, 4, 30f, 80f))
        assertEquals(1 to -30f, Reorder.step(0, 4, 50f, 80f))
        assertEquals(1 to 30f, Reorder.step(2, 4, -50f, 80f))
        // Not past the ends.
        assertEquals(3 to 70f, Reorder.step(3, 4, 70f, 80f))
        assertEquals(0 to -70f, Reorder.step(0, 4, -70f, 80f))
    }
}
