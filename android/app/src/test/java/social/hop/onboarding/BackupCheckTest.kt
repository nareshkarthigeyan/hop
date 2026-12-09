package social.hop.onboarding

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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.backup.BackupCheck
import social.hop.ui.backup.BackupStage
import social.hop.ui.backup.BackupViewModel
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class BackupCheckTest {
    private val words = (1..24).map { "word$it".replace(Regex("\\d")) { m -> ('a' + m.value.toInt()).toString() } }

    @Test
    fun picksThreeDistinctPositionsInOrder() {
        repeat(200) { seed ->
            val p = BackupCheck.positions(24, Random(seed))
            assertEquals(3, p.size)
            assertEquals(3, p.toSet().size)
            assertEquals(p.sorted(), p)
            assertTrue(p.all { it in 0 until 24 })
        }
        // Different runs ask different words.
        val seen = (0 until 50).map { BackupCheck.positions(24, Random(it)) }.toSet()
        assertTrue(seen.size > 10)
    }

    @Test
    fun answersIgnoreCaseAndSpacesButNotSpelling() {
        val positions = listOf(0, 5, 23)
        val right = positions.map { words[it] }
        assertTrue(BackupCheck.passes(words, positions, right))
        assertTrue(BackupCheck.passes(words, positions, right.map { "  ${it.uppercase()} " }))
        val oneWrong = right.toMutableList().also { it[1] = "nope" }
        assertFalse(BackupCheck.passes(words, positions, oneWrong))
        assertEquals(listOf(1), BackupCheck.wrong(words, positions, oneWrong))
        // Missing answers are wrong, and so is an empty check.
        assertEquals(listOf(2), BackupCheck.wrong(words, positions, right.take(2)))
        assertFalse(BackupCheck.passes(words, emptyList(), emptyList()))
        assertEquals("Word 1", BackupCheck.label(0))
    }

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun theChecklistTicksOnlyAfterThreeCorrectWords() = runTest(dispatcher) {
        val backend = FakeBackend({ 1L }, dispatcher = dispatcher, startOnboarded = true)
        val container = AppContainer(null, backend, MemoryPrefs(), isDemo = true)
        val vm = BackupViewModel(container, Random(7))
        vm.showWords()
        advanceUntilIdle()
        val mine = backend.exportMnemonic().split(" ")
        assertEquals(BackupStage.Words, vm.state.value.stage)
        assertEquals(mine, vm.state.value.words)
        vm.reveal()
        vm.startCheck()
        val s = vm.state.value
        assertEquals(BackupStage.Check, s.stage)
        assertEquals(3, s.positions.size)
        // A wrong word: not done, and the wrong one is marked.
        s.positions.forEachIndexed { i, pos -> vm.onAnswer(i, if (i == 0) "wrong" else mine[pos]) }
        assertFalse(vm.check())
        assertEquals(listOf(0), vm.state.value.wrong)
        advanceUntilIdle()
        assertFalse(container.starter.current().backupChecked)
        // Typing fixes the mark; the right words finish it.
        vm.onAnswer(0, mine[s.positions[0]].uppercase())
        assertTrue(vm.state.value.wrong.isEmpty())
        assertTrue(vm.check())
        advanceUntilIdle()
        assertEquals(BackupStage.Done, vm.state.value.stage)
        assertNull(vm.state.value.words)
        assertTrue(container.starter.current().backupChecked)
    }
}
