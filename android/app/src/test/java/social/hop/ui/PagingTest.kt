package social.hop.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.common.PagedBody
import social.hop.ui.common.PagedState
import social.hop.ui.common.PostPager

@OptIn(ExperimentalCoroutinesApi::class)
class PagingTest {
    private val maya = TestData.person("maya")
    private fun posts(tag: String, n: Int) = (n downTo 1).map { TestData.post("$tag$it", maya, it.toLong()) }

    @Test
    fun aResetNeverShowsTheCancelledLoadAsAnError() = runTest(StandardTestDispatcher()) {
        var source = "old"
        val gate = CompletableDeferred<Unit>()
        val pager = PostPager(this) { _, _ ->
            if (source == "old") gate.await()
            posts(source, 3)
        }
        pager.start()
        advanceUntilIdle() // the first load is stuck
        source = "new"
        pager.retry()
        advanceUntilIdle()
        val s = pager.state.value
        assertNull(s.error)
        assertFalse(s.loading)
        assertEquals(listOf("new3", "new2", "new1"), s.items.map { it.id })
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals("new3", pager.state.value.items.first().id)
    }

    @Test
    fun aRefreshDuringALoadDoesNotEndInAnError() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        var first = true
        val pager = PostPager(this) { _, _ ->
            if (first) { first = false; gate.await() }
            posts("p", 2)
        }
        pager.start()
        advanceUntilIdle()
        pager.refresh(minDurationMs = 0)
        advanceUntilIdle()
        assertNull(pager.state.value.error)
        assertEquals(2, pager.state.value.items.size)
    }

    @Test
    fun aStuckRefreshLetsGoOfTheIndicatorButStillLands() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val pager = PostPager(this) { _, _ ->
            calls++
            if (calls == 2) gate.await() // the refresh hangs (a busy store)
            posts("p$calls", 2)
        }
        pager.start()
        advanceUntilIdle()
        pager.refresh(minDurationMs = 0, maxIndicatorMs = 1_000)
        runCurrent()
        assertTrue(pager.state.value.refreshing)
        advanceTimeBy(1_001)
        assertFalse("the indicator gives up", pager.state.value.refreshing)
        assertEquals(listOf("p12", "p11"), pager.state.value.items.map { it.id })
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("p22", "p21"), pager.state.value.items.map { it.id })
        assertFalse(pager.state.value.refreshing)
    }

    @Test
    fun aQuickRefreshNeverTripsTheTimeout() = runTest(StandardTestDispatcher()) {
        var calls = 0
        val pager = PostPager(this) { _, _ -> calls++; posts("p$calls", 2) }
        pager.start()
        advanceUntilIdle()
        pager.refresh(minDurationMs = 0, maxIndicatorMs = 1_000)
        advanceUntilIdle()
        assertFalse(pager.state.value.refreshing)
        assertEquals("p22", pager.state.value.items.first().id)
        // A second pull right away is taken.
        pager.refresh(minDurationMs = 0, maxIndicatorMs = 1_000)
        advanceUntilIdle()
        assertEquals("p32", pager.state.value.items.first().id)
    }

    @Test
    fun aSilentReloadStartedBeforeARetryNeverLandsAfterIt() = runTest(StandardTestDispatcher()) {
        var source = "a"
        val slow = CompletableDeferred<Unit>()
        var calls = 0
        val pager = PostPager(this) { _, _ ->
            calls++
            val mine = source
            if (calls == 2) slow.await() // the silent reload, still on the old source
            posts(mine, 2)
        }
        pager.start()
        advanceUntilIdle()
        pager.reloadSilently()
        advanceUntilIdle()
        source = "b"
        pager.retry()
        advanceUntilIdle()
        slow.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("b2", "b1"), pager.state.value.items.map { it.id })
    }

    @Test
    fun aSilentReloadIsSkippedWhileALoadIsRunning() = runTest(StandardTestDispatcher()) {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val pager = PostPager(this) { _, _ -> calls++; gate.await(); posts("p", 1) }
        pager.start()
        advanceUntilIdle()
        pager.reloadSilently()
        advanceUntilIdle()
        assertEquals(1, calls)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, pager.state.value.items.size)
    }

    @Test
    fun aRefreshKeepsThePostsOnScreenUntilTheNewOnesLand() = runTest(StandardTestDispatcher()) {
        var source = "old"
        var gate: CompletableDeferred<Unit>? = null
        val pager = PostPager(this) { _, _ ->
            gate?.await()
            posts(source, 3)
        }
        pager.start()
        advanceUntilIdle()
        gate = CompletableDeferred()
        source = "new"
        pager.refresh(minDurationMs = 0)
        runCurrent()
        val during = pager.state.value
        assertTrue(during.refreshing)
        assertFalse(during.loading)
        assertEquals(PagedBody.Items, during.body)
        assertEquals(listOf("old3", "old2", "old1"), during.items.map { it.id })
        gate!!.complete(Unit)
        advanceUntilIdle()
        val after = pager.state.value
        assertFalse(after.refreshing)
        assertEquals(PagedBody.Items, after.body)
        assertEquals(listOf("new3", "new2", "new1"), after.items.map { it.id })
    }

    @Test
    fun postsOnScreenWinOverTheLoaderErrorAndEmptyState() {
        val some = posts("p", 2)
        assertEquals(PagedBody.Loading, PagedState().body)
        assertEquals(PagedBody.Items, PagedState(items = some, loading = true).body)
        assertEquals(PagedBody.Items, PagedState(items = some, loading = false, error = "offline").body)
        assertEquals(PagedBody.Error, PagedState(loading = false, error = "offline").body)
        assertEquals(PagedBody.Empty, PagedState(loading = false).body)
    }
}
