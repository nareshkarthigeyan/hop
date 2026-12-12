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
import social.hop.data.model.Profile
import social.hop.data.rust.RustBackend
import social.hop.platform.DesktopExit

/**
 * multi-device (#126), live: this computer links to an account on another device (an Android
 * emulator driven by scripts/e2e/desktop_link.py) through the desktop app's own start-up code
 * (DesktopApp) and the real core, with no window. Both directions run, as separate tests:
 *
 *  - [linkToAnotherDeviceThenGetSignedOut]: the phone shows a code and this computer is given it.
 *  - [scannedByAnotherDeviceThenGetSignedOut]: this computer shows a request code (`hopr1.…`) and
 *    waits to be dialed by the phone that scanned it, which is the path a computer with no camera
 *    actually takes.
 *
 * The script and this test talk through files in -Phop.live=DIR: pub, code → digits → linked →
 * posted → expect → seen → (revoked) → wiped. [Side] gives each direction its own names, so
 * neither direction can pass on a file the other left behind. Skipped without -Phop.live.
 */
class LiveLinkTest {
    private val dir = System.getProperty("hop.live").orEmpty().let(::File)

    /** Which direction is running: its exchange-file prefix, its data folder, its post. */
    private enum class Side(val p: String, val folder: String, val post: String) {
        GIVEN_A_CODE("", "computer", "From the computer"),
        SCANNED("r-", "computer-scanned", "From the scanned computer"),
    }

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

    @Test fun linkToAnotherDeviceThenGetSignedOut() = linkThenGetSignedOut(Side.GIVEN_A_CODE) { app ->
        // The new-device side of linking, as LinkThisDeviceViewModel does it with a pasted code.
        val code = read("code")
        val preview = app.container.backend.linkPrepare(code)
        write("digits", preview.confirmCode)
        withTimeout(300_000) {
            app.container.backend.linkThisDevice(code, social.hop.platform.thisDeviceName(), DeviceKind.DESKTOP, app.container.session.config())
        }
    }

    @Test fun scannedByAnotherDeviceThenGetSignedOut() = linkThenGetSignedOut(Side.SCANNED) { app ->
        // The other direction, as LinkThisDeviceViewModel does it with no camera on the phone's
        // side of the glass: show a code, then wait to be dialed by whoever scanned it.
        val request = app.container.backend.linkRequestCode()
        assertTrue("the request code is a hopr1. code: ${request.code}", request.code.startsWith("hopr1."))
        write("r-request", request.code)
        val dialedBy = CompletableDeferred<String>()
        // The app's own wait: one call for the whole life of the code it is showing, which is
        // what keeps the endpoint bound while the phone is being picked up and pointed. No
        // withTimeout around it, because the call does not come back until the core stops
        // waiting; the driver's own timeouts are what bound this step.
        val me = app.container.backend.linkAwaiting(
            name = social.hop.platform.thisDeviceName(),
            kind = DeviceKind.DESKTOP,
            waitMs = request.expiresMs - System.currentTimeMillis(),
            config = app.container.session.config(),
            onDialed = { account, digits ->
                // The account is not in the code: the core takes it from the QUIC identity
                // of whoever dialed, so this is the first moment this computer knows it.
                dialedBy.complete(account)
                write("r-digits", digits)
            },
        )
        assertEquals("dialed by the account it linked to", me.feed, dialedBy.await())
        me
    }

    /**
     * Everything the two directions share: this computer joins the throwaway pub, links through
     * [link], posts, is posted to, and is then signed out from the phone, which wipes it.
     */
    private fun linkThenGetSignedOut(side: Side, link: suspend (DesktopApp) -> Profile) = runBlocking {
        assumeTrue("live link test: -Phop.live=DIR", System.getProperty("hop.live").orEmpty().isNotEmpty())
        HopBuild.init("0.9.2-live", debug = true, store = "desktop", updater = false, demoAvailable = false, joinDefaultPubs = false, updateFeedUrl = "")
        val account = DeviceAccount.main(File(dir, side.folder).apply { deleteRecursively(); mkdirs() })
        val restarts = mutableListOf<String>()
        try {
            val pub = read("pub")
            var app = start(account, restarts)
            app.container.prefs.setPubs(listOf(pub))

            val me = link(app)
            app.container.prefs.setOnboardingDone(true)
            assertTrue(app.container.backend.isLinkedDevice())
            write("${side.p}linked", me.handle)

            // The app restarts after linking (DeviceEvents.restartApp): a new process opens the node.
            app.stop()
            app = start(account, restarts)
            val again = app.container.session.ensureOpen()
            assertEquals(me.feed, again?.feed)
            app.container.backend.start()
            app.refreshRole()
            assertEquals(DeviceAccount.Role.Linked, app.account.role)

            // A post from this computer: a request the main device publishes.
            val mine = "${side.post} ${read("marker")}"
            app.container.backend.post(mine)
            write("${side.p}posted", mine)

            // The main device's post reaches this computer.
            val theirs = read("${side.p}expect")
            val end = System.currentTimeMillis() + 300_000
            while (app.container.backend.postsBy(me.feed, 50).none { it.text == theirs }) {
                check(System.currentTimeMillis() < end) { "the main device's post never arrived" }
                Thread.sleep(2_000)
            }
            write("${side.p}seen", theirs)

            // Signed out from the main device: the core erases its keys and says Wiped; the app
            // marks the data folder and restarts, and the next start empties it.
            val wiped = CompletableDeferred<HopEvent.Wiped>()
            app.container.scope.launch { wiped.complete(app.container.backend.events.first { it is HopEvent.Wiped } as HopEvent.Wiped) }
            write("${side.p}ready-for-revoke", "1")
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
            write("${side.p}wiped", "${w.reason}; files left: ${left.size}")
        } catch (e: Throwable) {
            write("error", e.toString())
            throw e
        }
    }
}
