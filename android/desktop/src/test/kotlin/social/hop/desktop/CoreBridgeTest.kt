package social.hop.desktop

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.data.model.NodeConfig
import social.hop.data.rust.RustBackend

/**
 * The real hop-core through JNA on this computer, offline (no pubs, networking never started):
 * the same uniffi bindings and RustBackend the phone uses. Skipped when libhop_core isn't built
 * (`cargo build -p hop-core --release`).
 */
class CoreBridgeTest {
    private fun coreAvailable(): Boolean = runCatching { uniffi.hop.hasIdentity(Files.createTempDirectory("hop-probe").toString()); true }.getOrElse { false }

    @Test fun createPostReadBackAndRestoreFromTheWords() = runBlocking {
        assumeTrue("libhop_core not on jna.library.path", coreAvailable())
        val dir = Files.createTempDirectory("hop-core-a").toFile()
        val a = RustBackend(dir)
        assertFalse(a.hasIdentity())
        val me = a.createIdentity(NodeConfig())
        assertTrue(a.hasIdentity())
        assertTrue(me.handle.isNotBlank())
        val post = a.post("Hello from the desktop")
        assertEquals("Hello from the desktop", a.thread(post.id).post.text)
        assertTrue(a.homeTimeline(20).any { it.id == post.id })
        val words = a.exportMnemonic()
        assertEquals(24, words.trim().split(Regex("\\s+")).size)
        a.close()

        // The same words on another "device" give the same account.
        val b = RustBackend(Files.createTempDirectory("hop-core-b").toFile())
        val restored = b.restoreIdentity(words, NodeConfig())
        assertEquals(me.feed, restored.feed)
        b.close()
    }

    /** Files go by path on the desktop (Windows has no descriptors): the call reaches the core. */
    @Test fun filesByPathReachTheCore() = runBlocking {
        assumeTrue("libhop_core not on jna.library.path", coreAvailable())
        val a = RustBackend(Files.createTempDirectory("hop-core-f").toFile())
        a.createIdentity(NodeConfig())
        val stranger = RustBackend(Files.createTempDirectory("hop-core-g").toFile())
        val them = stranger.createIdentity(NodeConfig()).feed
        val f = Files.createTempFile("hop", ".txt").toFile().apply { writeText("hello") }
        val e = runCatching { a.fileOfferPath(them, f.absolutePath, f.name, "text/plain") }.exceptionOrNull()
        // Not friends: the core says so (an old core or a missing binding would say "newer Hop core").
        assertTrue("got $e", e != null && e.message.orEmpty().contains("friends"))
        assertTrue(runCatching { a.fileReopenPath("00".repeat(32), f.absolutePath) }.isFailure)
        a.close()
        stranger.close()
    }
}
