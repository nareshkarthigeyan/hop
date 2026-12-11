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
