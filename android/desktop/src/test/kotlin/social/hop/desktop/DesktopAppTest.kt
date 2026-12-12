package social.hop.desktop

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.platform.DesktopExit

class DesktopAppTest {
    @Test fun dataDirFollowsHopDesktopDataThenThePlatform() {
        assertEquals(File("/x/y"), DeviceAccount.defaultDataDir(env = { if (it == "HOP_DESKTOP_DATA") "/x/y" else null }, os = "Mac OS X", home = "/h"))
        assertEquals(File("/h/Library/Application Support/social.hop.desktop"), DeviceAccount.defaultDataDir(env = { null }, os = "Mac OS X", home = "/h"))
        assertEquals(File("C:\\R", "social.hop.desktop"), DeviceAccount.defaultDataDir(env = { if (it == "APPDATA") "C:\\R" else null }, os = "Windows 11", home = "C:\\h"))
        assertEquals(File("/h/.local/share/social.hop.desktop"), DeviceAccount.defaultDataDir(env = { null }, os = "Linux", home = "/h"))
        assertEquals(File("/d/social.hop.desktop"), DeviceAccount.defaultDataDir(env = { if (it == "XDG_DATA_HOME") "/d" else null }, os = "Linux", home = "/h"))
    }

    @Test fun theVideoPlayerIsKeptPerComputerUnlessItsOwnVariableMovesIt() {
        val cache = File("/h/Library/Caches/social.hop.desktop")
        // A second account for testing shares the download: it is big and it is not account data.
        assertEquals(cache, DeviceAccount.engineCacheDir(env = { if (it == "HOP_DESKTOP_DATA") "/x/y" else null }, os = "Mac OS X", home = "/h"))
        assertEquals(cache, DeviceAccount.engineCacheDir(env = { null }, os = "Mac OS X", home = "/h"))
        // Only this one moves it, so a first-time setup can be tried again from nothing.
        assertEquals(File("/tmp/engine"), DeviceAccount.engineCacheDir(env = { if (it == "HOP_JAM_ENGINE_DIR") "/tmp/engine" else null }, os = "Mac OS X", home = "/h"))
    }

    /**
     * A half-unpacked folder is not a video player. KCEF writes `install.lock` last and reads it
     * to decide whether it may skip the download, so Hop has to agree with it: counting any
     * non-empty folder as installed is what made a broken download look finished.
     */
    @Test fun theVideoPlayerCountsAsInstalledOnlyOnceItsLockIsWritten() {
        val engine = social.hop.jam.DesktopJamEngine
        val before = engine.baseDir
        try {
            val base = Files.createTempDirectory("hop-engine").toFile()
            engine.baseDir = base
            val bundle = File(base, "jam-player/${engine.RELEASE}/bundle")
            assertFalse("nothing downloaded yet", engine.installed())
            bundle.mkdirs()
            File(bundle, "part-of-chromium").writeText("x")
            assertFalse("the download stopped half way", engine.installed())
            File(bundle, "install.lock").writeText("")
            assertTrue("KCEF finished the install", engine.installed())
        } finally {
            engine.baseDir = before
        }
    }

    @Test fun theDesktopIsItsOwnMainDeviceForNow() {
        val a = DeviceAccount.main(File("/tmp/hop-x"))
        assertEquals(DeviceAccount.Role.Main, a.role)
        assertEquals(File("/tmp/hop-x/files/hop"), a.coreDir)
    }

    @Test fun aPendingSignOutWipesTheFolderOnTheNextStartOnly() {
        val dir = Files.createTempDirectory("hop-signout").toFile()
        File(dir, "files/hop").mkdirs()
        File(dir, "files/hop/identity").writeText("key")
        assertFalse("nothing pending", DesktopExit.applyPendingSignOut(dir))
        assertTrue(File(dir, "files/hop/identity").isFile)
        DesktopExit.markSignOut(dir)
        assertTrue(DesktopExit.applyPendingSignOut(dir))
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertFalse("marker cleared", DesktopExit.applyPendingSignOut(dir))
        assertTrue("the folder itself stays", dir.isDirectory)
    }
}
