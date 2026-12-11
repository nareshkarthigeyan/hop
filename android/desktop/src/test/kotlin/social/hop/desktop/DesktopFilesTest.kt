package social.hop.desktop

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import social.hop.ui.files.FileTransfers

class DesktopFilesTest {
    @Test
    fun namesAreSafeAndUnique() {
        val dir = Files.createTempDirectory("hop-files").toFile()
        assertEquals("a_b", FileTransfers.safeName("a/b"))
        assertEquals("hidden", FileTransfers.safeName("..hidden"))
        assertEquals("file", FileTransfers.safeName("  "))
        assertEquals("trip.pdf", FileTransfers.unique(dir, "trip.pdf").name)
        File(dir, "trip.pdf").writeText("x")
        assertEquals("trip (1).pdf", FileTransfers.unique(dir, "trip.pdf").name)
        File(dir, "trip (1).pdf.part").writeText("x") // a download in progress holds its name
        assertEquals("trip (2).pdf", FileTransfers.unique(dir, "trip.pdf").name)
        dir.deleteRecursively()
    }

    @Test
    fun opensDescriptorsForTheCore() {
        val f = File.createTempFile("hop", ".bin").apply { writeText("hello") }
        assertNotNull(FileTransfers.openFd(f, write = false))
        assertNotNull(FileTransfers.openFd(f, write = true))
        f.delete()
    }
}
