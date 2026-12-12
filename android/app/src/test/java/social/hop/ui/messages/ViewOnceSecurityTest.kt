package social.hop.ui.messages

import android.app.Application
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File

/** chat lane (#121): the viewer's window is secure, and the photo never goes through a disk-caching loader. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ViewOnceSecurityTest {
    @Test
    fun viewerWindowIsSecure() {
        val intent = ViewOnceActivity.intent(ApplicationProvider.getApplicationContext(), "@x", "id", "Maya")
        val activity = Robolectric.buildActivity(ViewOnceActivity::class.java, intent).create().get()
        val flags = activity.window.attributes.flags
        assertTrue("FLAG_SECURE", flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }

    private fun source(name: String): String {
        val f = listOf("androidMain", "commonMain").flatMap { listOf("../shared/src/$it/kotlin/social/hop/ui/messages/$name", "shared/src/$it/kotlin/social/hop/ui/messages/$name") }.map(::File).first { it.exists() }
        return f.readText()
    }

    @Test
    fun viewOnceDecodesInMemoryOnly() {
        val viewer = source("ViewOnceActivity.kt")
        val ui = source("ViewOnceUi.kt")
        for (s in listOf(viewer, ui)) {
            for (banned in listOf("coil", "AsyncImage", "ImageRequest", "diskCache", "cacheDir", "FileOutputStream", "MediaStore", "chatPhoto(", "images.")) {
                assertFalse("view-once code must not use $banned", s.contains(banned))
            }
        }
        // Decoded straight from the bytes, which are zeroed after.
        assertTrue(viewer.contains("BitmapFactory.decodeByteArray(bytes"))
        assertTrue(viewer.contains("bytes.fill(0)"))
        assertTrue(viewer.contains("p.recycle()"))
    }
}
