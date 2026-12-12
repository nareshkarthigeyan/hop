package social.hop.jam

import android.app.Activity
import android.app.Application
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.ui.TestData

/** Picture-in-picture for a playing Jam, on Android 12+ (auto-enter). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class JamPipTest {
    /** An activity that keeps the picture-in-picture settings it is given. */
    class Recording : Activity() {
        var autoEnter: Boolean? = null

        override fun setPictureInPictureParams(params: PictureInPictureParams) {
            autoEnter = params.isAutoEnterEnabled
        }
    }

    private val me = TestData.person("me", "You", hop = 0)
    private val playing = Jam(
        room = "room1", chat = "", title = "Jam", host = me, amHost = true, members = listOf(me),
        queue = listOf(JamTrack(1, "kJQP7kiw5Fk", "Despacito", "Luis Fonsi", 229_000, me)), current = 1, playing = true,
        positionMs = 0, atMs = 0, rev = 1, connected = true,
    )

    @Test
    fun aRecreatedActivityStillShrinksIntoAWindow() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        JamPip.invalidate()
        val first = Robolectric.buildActivity(Recording::class.java).setup().get()
        JamPip.sync(first, playing, JamMode.Video)
        assertEquals(true, first.autoEnter)

        // Turned sideways (or the theme changed): Android makes a new activity, with no settings.
        val again = Robolectric.buildActivity(Recording::class.java).setup().get()
        JamPip.sync(again, playing, JamMode.Video)
        assertEquals("the new activity shrinks into a window too", true, again.autoEnter)
    }
}
