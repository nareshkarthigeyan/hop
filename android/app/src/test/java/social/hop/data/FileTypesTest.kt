package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** money lane (#94): a file's real type comes from its bytes, and a lying name is flagged. */
class FileTypesTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private fun zipWith(entry: String) = bytes(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + entry.toByteArray()

    private val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10, 0x4A, 0x46)
    private val apk = zipWith("AndroidManifest.xml")

    @Test
    fun aPhotoIsAPhoto() {
        val v = FileTypes.verdict("beach.jpg", jpeg)
        assertEquals("JPEG photo", v.label)
        assertFalse(v.risky)
        assertFalse(v.mismatch)
        assertTrue(v.checked)
    }

    @Test
    fun aJpgThatIsReallyAnApkIsFlagged() {
        val v = FileTypes.verdict("beach.jpg", apk)
        assertEquals("Android app (APK)", v.label)
        assertTrue(v.risky)
        assertTrue(v.mismatch)
    }

    @Test
    fun riskyKindsGetTheStrongWarning() {
        assertTrue(FileTypes.verdict("app.apk", apk).risky)
        assertFalse(FileTypes.verdict("app.apk", apk).mismatch)
        assertTrue(FileTypes.verdict("setup.exe", bytes(0x4D, 0x5A, 0x90, 0)).risky)
        assertTrue(FileTypes.verdict("run.sh", "#!/bin/sh\necho hi".toByteArray()).risky)
        assertTrue(FileTypes.verdict("photos.zip", zipWith("a.jpg")).risky)
        assertTrue(FileTypes.verdict("budget.xlsm", zipWith("xl/vbaProject.bin")).risky)
        assertFalse(FileTypes.verdict("report.docx", zipWith("[Content_Types].xml")).risky)
        assertFalse(FileTypes.verdict("report.docx", zipWith("[Content_Types].xml")).mismatch)
        assertTrue(FileTypes.verdict("old.doc", bytes(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)).risky)
    }

    @Test
    fun beforeTheContentsArriveTheNameDecides() {
        val v = FileTypes.verdict("thing.apk", null)
        assertTrue(v.risky)
        assertFalse(v.checked)
        assertFalse(FileTypes.verdict("notes.pdf", null).risky)
    }

    @Test
    fun commonKinds() {
        assertEquals(FileTypes.PDF, FileTypes.detect("%PDF-1.7".toByteArray()))
        assertEquals(FileTypes.PNG, FileTypes.detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A)))
        assertEquals(FileTypes.MP4, FileTypes.detect(bytes(0, 0, 0, 0x20) + "ftypisom".toByteArray()))
        assertEquals(FileTypes.HEIC, FileTypes.detect(bytes(0, 0, 0, 0x18) + "ftypheic".toByteArray()))
        assertEquals(FileTypes.TEXT, FileTypes.detect("hello, world\n".toByteArray()))
        assertEquals(null, FileTypes.detect(bytes(0, 1, 2, 3, 4)))
        assertFalse(FileTypes.verdict("notes.txt", "hello".toByteArray()).mismatch)
        assertTrue(FileTypes.verdict("movie.mp4", "%PDF-1.4".toByteArray()).mismatch)
    }
}
