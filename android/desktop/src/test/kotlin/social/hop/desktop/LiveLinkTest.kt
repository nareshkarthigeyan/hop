package social.hop.desktop

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.HopBuild
import social.hop.data.DeviceKind
import social.hop.data.model.HopEvent
import social.hop.data.rust.RustBackend
import social.hop.platform.DesktopExit

/**
 * multi-device (#126), live: this computer links to an account on another device (an Android
 * emulator driven by scripts/e2e/desktop_link.py) through the desktop app's own start-up code
 * (DesktopApp) and the real core, with no window. The script and this test talk through files in
 * -Phop.live=DIR: pub, code → digits → linked → posted → expect → seen → (revoked) → wiped.
 * Skipped without -Phop.live.
 */
class LiveLinkTest {
    private val dir = System.getProperty("hop.live").orEmpty().let(::File)

    private fun read(name: String, timeoutMs: Long = 600_000): String {
        val f = File(dir, name)
        val end = System.currentTimeMillis() + timeoutMs
        while (!f.isFile) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $name" }
            Thread.sleep(500)
        }
        Thread.sleep(200)
        return f.readText().trim()
    }

    private fun write(name: String, text: String) {
        File(dir, "$name.tmp").apply { writeText(text) }.renameTo(File(dir, name))
        println("live: $name = $text")
    }

    /** A fresh app process, as the desktop's relaunch would start: restart requests are recorded. */
    private fun start(account: DeviceAccount, restarts: MutableList<String>): DesktopApp =
        DesktopApp.start(account).also { DesktopExit.onRestart = { restarts += "restart" } }

    @Test fun linkToAnotherDeviceThenGetSignedOut() = runBlocking {
        assumeTrue("live link test: -Phop.live=DIR", System.getProperty("hop.live").orEmpty().isNotEmpty())
        HopBuild.init("0.9.2-live", debug = true, store = "desktop", updater = false, demoAvailable = false, joinDefaultPubs = false, updateFeedUrl = "")
        val account = DeviceAccount.main(File(dir, "computer").apply { deleteRecursively(); mkdirs() })
        val restarts = mutableListOf<String>()
        try {
            val pub = read("pub")
            var app = start(account, restarts)
            app.container.prefs.setPubs(listOf(pub))

            // The new-device side of linking, as LinkThisDeviceViewModel does it.
            val code = read("code")
            val preview = app.container.backend.linkPrepare(code)
            write("digits", preview.confirmCode)
            val me = withTimeout(300_000) {
                app.container.backend.linkThisDevice(code, social.hop.platform.thisDeviceName(), DeviceKind.DESKTOP, app.container.session.config())
            }
            app.container.prefs.setOnboardingDone(true)
            assertTrue(app.container.backend.isLinkedDevice())
            write("linked", me.handle)

            // The app restarts after linking (DeviceEvents.restartApp): a new process opens the node.
            app.stop()
            app = start(account, restarts)
            val again = app.container.session.ensureOpen()
            assertEquals(me.feed, again?.feed)
            app.container.backend.start()
            app.refreshRole()
            assertEquals(DeviceAccount.Role.Linked, app.account.role)

            // A post from this computer: a request the main device publishes.
            val mine = "From the computer ${read("marker")}"
            app.container.backend.post(mine)
            write("posted", mine)

            // The main device's post reaches this computer.
            val theirs = read("expect")
            val end = System.currentTimeMillis() + 300_000
            while (app.container.backend.postsBy(me.feed, 50).none { it.text == theirs }) {
                check(System.currentTimeMillis() < end) { "the main device's post never arrived" }
                Thread.sleep(2_000)
            }
            write("seen", theirs)

            // Signed out from the main device: the core erases its keys and says Wiped; the app
            // marks the data folder and restarts, and the next start empties it.
            val wiped = CompletableDeferred<HopEvent.Wiped>()
            app.container.scope.launch { wiped.complete(app.container.backend.events.first { it is HopEvent.Wiped } as HopEvent.Wiped) }
            write("ready-for-revoke", "1")
            val w = withTimeout(300_000) { wiped.await() }
            val endRestart = System.currentTimeMillis() + 30_000
            while (restarts.isEmpty() && System.currentTimeMillis() < endRestart) Thread.sleep(200)
            assertTrue("the app restarts after being wiped", restarts.isNotEmpty())
            app.stop()
            app = start(account, restarts)
            assertFalse("no account after the restart", app.container.backend.hasIdentity())
            val left = account.dataDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(account.dataDir).path }.toList()
            assertTrue("the old account's store is gone: $left", left.none { it.startsWith("files/hop/") && (it.contains("identity") || it.endsWith(".db") || it.contains("store")) })
            app.stop()
            assertFalse((app.container.backend as? RustBackend)?.let { RustBackend(account.coreDir).hasIdentity() } ?: false)
            write("wiped", "${w.reason}; files left: ${left.size}")
        } catch (e: Throwable) {
            write("error", e.toString())
            throw e
        }
    }
}
