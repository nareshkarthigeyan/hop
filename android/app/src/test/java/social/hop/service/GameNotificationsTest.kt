package social.hop.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #124: pings on a game fold into the game's one notification, which counts up. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class GameNotificationsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val nm get() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun titles() = shadowOf(nm).allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) }

    @Test
    fun pingsOnAGameAreOneNotificationThatCountsUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        GameNotifications.cancel(app, "%card1")
        repeat(3) { GameNotifications.showPing(app, "@maya", "%card1", "Maya", "Chess", 1_000L + it, anyone = false) }
        assertEquals(listOf("Maya pinged you 3 times"), titles())
        // Another game keeps its own.
        GameNotifications.showPing(app, "%group", "%card2", "Theo", "Connect Four", 2_000L, anyone = true)
        assertEquals(setOf("Maya pinged you 3 times", "Theo asked for a player"), titles().toSet())
        // A move replaces it and starts the count again.
        GameNotifications.show(app, "@maya", "%card1", "Maya", "Chess", 3_000L)
        GameNotifications.showPing(app, "@maya", "%card1", "Maya", "Chess", 4_000L, anyone = false)
        assertEquals(setOf("Maya pinged you", "Theo asked for a player"), titles().toSet())
        GameNotifications.cancel(app, "%card1")
        GameNotifications.cancel(app, "%card2")
        assertEquals(0, shadowOf(nm).allNotifications.size)
    }
}
