package social.hop.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.fake.FakeBackend
import social.hop.data.model.HopEvent
import social.hop.service.MemoryKeyWrap
import social.hop.service.ViewOnceCenter
import java.io.File
import java.nio.file.Files

/** chat lane (#121): view-once keys are wrapped on arrival, destroyed before display, and it opens once. */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewOnceTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_765_190_000_000L
    private val hash = "ab".repeat(32)

    private fun dir(): File = Files.createTempDirectory("vo").toFile()

    @Test
    fun keysAreWrappedAndSpentOnce() {
        val d = dir()
        val wrap = MemoryKeyWrap()
        val vault = ViewOnceVault(d, wrap) { now }
        val key = ByteArray(32) { (it + 1).toByte() }
        val copy = key.copyOf()
        assertEquals(ViewOnceVault.State.Waiting, vault.state(hash))
        vault.received(hash, key)
        assertTrue("the caller's copy is zeroed", key.all { it.toInt() == 0 })
        assertEquals(ViewOnceVault.State.Ready, vault.state(hash))
        val onDisk = File(d, "$hash.k").readBytes()
        assertFalse("never stored in the clear", onDisk.contentEquals(copy))
        assertEquals(1, wrap.keys.size)

        assertArrayEquals(copy, vault.take(hash))
        assertEquals(ViewOnceVault.State.Opened, vault.state(hash))
        assertFalse("wrapped key gone", File(d, "$hash.k").exists())
        assertTrue("keystore entry gone", wrap.keys.isEmpty())
        assertNull("a second open is refused", vault.take(hash))
        // A late copy of the key can't bring it back.
        vault.received(hash, copy.copyOf())
        assertEquals(ViewOnceVault.State.Opened, vault.state(hash))
        assertNull(vault.take(hash))
        // Bad names never reach the file system.
        vault.received("../../etc", copy.copyOf())
        assertNull(vault.take("../../etc"))
    }

    @Test
    fun sentCopiesExpireAfterFourteenDays() {
        val vault = ViewOnceVault(dir(), MemoryKeyWrap()) { now }
        vault.sent(hash)
        assertEquals(ViewOnceVault.State.Sent, vault.state(hash))
        now += ViewOnce.KEEP_MS - 1
        assertTrue(vault.expiredSent().isEmpty())
        now += 1
        assertEquals(listOf(hash), vault.expiredSent())
        vault.markOpened(hash)
        assertTrue(vault.expiredSent().isEmpty())
    }

    @Test
    fun recordBytesBecomeJson() {
        val bytes = ByteArray(32) { 7 } + ByteArray(32) { 0x1f } + byteArrayOf(0x10, 0x27, 0, 0) + """{"t":"photo","w":3,"h":4}""".toByteArray()
        val card = ViewOnce.parse(ViewOnce.recordJson(bytes))!!
        assertEquals("1f".repeat(32), card.hash)
        assertEquals(10_000, card.size)
        assertArrayEquals(ByteArray(32) { 7 }, card.key)
        assertEquals(3, card.width)
        // A stored record (key zeroed) has no key.
        val stored = ByteArray(32) + bytes.copyOfRange(32, bytes.size)
        assertNull(ViewOnce.parse(ViewOnce.recordJson(stored))!!.key)
        assertNull(ViewOnce.parse("{}"))
    }

    @Test
    fun opensOnceThenTheCiphertextAndKeyAreGone() = runTest(dispatcher) {
        val backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val wrap = MemoryKeyWrap()
        val d = dir()
        val center = ViewOnceCenter(container, ViewOnceVault(d, wrap) { now })
        val maya = backend.feedOf("maya")
        val photo = ByteArray(5000) { (it % 251).toByte() }
        val event = async { backend.events.filterIsInstance<HopEvent.ChatApp>().first { it.kind == ViewOnce.KIND } }
        runCurrent()
        val id = backend.simulateViewOnce(maya, maya, photo.copyOf(), ViewOnce.details(ViewOnce.PHOTO, 50, 100))
        val e = event.await()
        center.onEvent(e)
        val item = backend.chatMessages(maya, 50).first { it.id == id }
        val card = ViewOnce.of(item)!!
        assertNull("the stored card has no key", card.key)
        assertEquals(ViewOnceVault.State.Ready, center.vault.state(card.hash))
        assertTrue(backend.viewOnceHeld(card.hash))

        val opened = center.open(maya, item)
        assertTrue(opened is ViewOnceCenter.Opened.Photo)
        assertArrayEquals(photo, (opened as ViewOnceCenter.Opened.Photo).bytes)
        assertFalse("ciphertext deleted", backend.viewOnceHeld(card.hash))
        assertFalse("wrapped key deleted", File(d, "${card.hash}.k").exists())
        assertTrue(wrap.keys.isEmpty())
        assertEquals(ViewOnceCenter.Opened.Gone, center.open(maya, item))
        // Decrypting again fails even with the original key: there's nothing left to decrypt.
        val key = ViewOnce.parse(e.data)!!.key!!
        assertNull(backend.viewOnceOpen(card.hash, key))
        // The sender hears it was opened.
        val after = backend.chatMessages(maya, 50).first { it.id == id }
        assertTrue(ViewOnce.openedBy(after.apps).isNotEmpty())
    }

    @Test
    fun notDownloadedYetKeepsTheKey() = runTest(dispatcher) {
        val backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val container = AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val center = ViewOnceCenter(container, ViewOnceVault(dir(), MemoryKeyWrap()) { now })
        val maya = backend.feedOf("maya")
        val event = async { backend.events.filterIsInstance<HopEvent.ChatApp>().first { it.kind == ViewOnce.KIND } }
        runCurrent()
        val id = backend.simulateViewOnce(maya, maya, ByteArray(100) { 1 }, ViewOnce.details(ViewOnce.PHOTO, 1, 1), held = false)
        center.onEvent(event.await())
        val item = backend.chatMessages(maya, 50).first { it.id == id }
        assertEquals(ViewOnceCenter.Opened.NotYet, center.open(maya, item))
        assertEquals(ViewOnceVault.State.Ready, center.vault.state(ViewOnce.of(item)!!.hash))
    }

    @Test
    fun leftOutOfForwardSearchAndMedia() = runTest(dispatcher) {
        val backend = FakeBackend({ now }, dispatcher = dispatcher, startOnboarded = true, activityDispatcher = dispatcher)
        val maya = backend.feedOf("maya")
        val sent = backend.viewOnceSend(maya, ByteArray(300) { 3 }, ViewOnce.details(ViewOnce.PHOTO, 10, 10))
        assertTrue(ViewOnce.isViewOnce(sent))
        assertNotNull(ViewOnce.of(sent))
        assertNull("the sender keeps no key", ViewOnce.of(sent)!!.key)
        assertFalse(ChatForward.canForward(sent))
        assertTrue(social.hop.ui.messages.info.ChatShared.of(listOf(sent)).photos.isEmpty())
        val state = social.hop.ui.messages.ChatThreadState(items = listOf(sent), query = "view once")
        assertTrue(state.matches.isEmpty())
    }
}
