package social.hop.account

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import social.hop.data.fake.FakeBackend
import social.hop.data.model.BackupWords
import social.hop.ui.settings.DeleteAccountState
import social.hop.ui.settings.DeleteAccountViewModel
import social.hop.ui.settings.DeleteStep

/** account: Settings → Account → Delete account, step by step, on the demo network. */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var backend: FakeBackend
    private var wiped = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        backend = FakeBackend({ 1_765_190_000_000L }, dispatcher = dispatcher, startOnboarded = true)
        wiped = 0
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm() = DeleteAccountViewModel(backend, { wiped++ }, waitSecs = 0)

    @Test
    fun wordsAreNormalisedAndCounted() {
        assertEquals("a b c", BackupWords.normalise("  A\n b\tC  "))
        assertEquals(0, BackupWords.count("   "))
        assertEquals(3, BackupWords.count("a  b c"))
    }

    @Test
    fun theStepsGoForwardAndBack() = runTest(dispatcher) {
        val vm = vm()
        assertEquals(DeleteStep.Explain, vm.state.value.step)
        assertFalse("back from the first step closes the screen", vm.back())
        vm.start()
        assertEquals(DeleteStep.Words, vm.state.value.step)
        assertTrue(vm.back())
        assertEquals(DeleteStep.Explain, vm.state.value.step)
    }

    @Test
    fun wrongOrIncompleteWordsStopAtStepTwo() = runTest(dispatcher) {
        val vm = vm()
        vm.start()
        vm.onWords("only a few words")
        assertFalse(vm.state.value.canCheckWords)
        vm.checkWords()
        assertEquals(DeleteStep.Words, vm.state.value.step)
        assertNotNull(vm.state.value.error)

        // 24 words, but not this account's.
        vm.onWords(List(24) { "abandon" }.joinToString(" "))
        assertNull(vm.state.value.error)
        vm.checkWords()
        advanceUntilIdle()
        assertEquals(DeleteStep.Words, vm.state.value.step)
        assertNotNull(vm.state.value.error)
        assertEquals(0, wiped)
        assertTrue(backend.hasIdentity())
    }

    @Test
    fun theRightWordsAndDeleteRemoveTheAccount() = runTest(dispatcher) {
        val me = backend.me().feed
        val words = backend.exportMnemonic()
        backend.post("goodbye")
        val following = backend.following(me).size
        assertTrue(following > 0)

        val vm = vm()
        vm.start()
        // Pasted from a password manager: different case and spacing still match.
        vm.onWords("  " + words.uppercase().replace(" ", "\n") + " ")
        vm.checkWords()
        advanceUntilIdle()
        assertEquals(DeleteStep.Confirm, vm.state.value.step)

        // The last step needs the word typed.
        vm.onConfirm("del")
        assertFalse(vm.state.value.canDelete)
        vm.delete()
        assertEquals(DeleteStep.Confirm, vm.state.value.step)
        vm.onConfirm(" ${DeleteAccountState.CONFIRM_WORD} ")
        assertTrue(vm.state.value.canDelete)

        vm.delete()
        advanceUntilIdle()
        assertEquals(1, wiped)
        assertFalse(backend.hasIdentity())
        assertEquals("", vm.state.value.words)
        // The posts are gone for everyone on the demo network.
        assertTrue(backend.postsBy(me, 50).none { it.text != null })
    }

    @Test
    fun aFailedDeletionGoesBackToTheLastStepAndKeepsTheAccount() = runTest(dispatcher) {
        val failing = object : social.hop.data.HopBackend by backend {
            override suspend fun deleteAccount(words: String, waitSecs: Int): social.hop.data.model.AccountDeletion =
                throw social.hop.data.model.HopException.Unavailable("Hop hasn't started yet.")
        }
        val vm = DeleteAccountViewModel(failing, { wiped++ }, waitSecs = 0)
        vm.start()
        vm.onWords(backend.exportMnemonic())
        vm.checkWords()
        advanceUntilIdle()
        vm.onConfirm(DeleteAccountState.CONFIRM_WORD)
        vm.delete()
        advanceUntilIdle()
        assertEquals(DeleteStep.Confirm, vm.state.value.step)
        assertEquals("Hop hasn't started yet.", vm.state.value.error)
        assertEquals(0, wiped)
        assertTrue(backend.hasIdentity())
    }
}
