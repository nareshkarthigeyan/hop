package social.hop.jam

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.HopBackend
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.JamInviteCard
import social.hop.ui.theme.HopTheme
import java.util.concurrent.atomic.AtomicInteger

/** A Jam's card in a chat, pressed. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class JamCardTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun openOnTheCardOfTheRoomTheCoreIsInBringsItUp() {
        val now = 1_765_190_000_000L
        val fake = FakeBackend({ now }, startOnboarded = true)
        val maya = fake.feedOf("maya")
        runBlocking { fake.jamStart(maya, "Friday") }
        // The app came back while the core restarted its network: it read no Jam, though the
        // core is in this one (and says nothing more until something changes).
        val reads = AtomicInteger()
        val b = object : HopBackend by fake {
            override suspend fun jamCurrent() = if (reads.getAndIncrement() == 0) null else fake.jamCurrent()
        }
        val c = AppContainer(null, b, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        compose.waitUntil(5_000) { reads.get() > 0 }
        assertNull(c.jam.jam.value)
        val item = runBlocking { JamChats.active(fake.chatMessages(maya, 60)) }!!
        val invite = item.jam!!
        assertTrue(invite.joined)

        compose.setContent {
            CompositionLocalProvider(LocalAppContainer provides c, LocalNow provides now) {
                HopTheme(reducedMotion = true) { JamInviteCard(item, invite) }
            }
        }
        compose.onNodeWithTag("jam-open").performClick()
        compose.waitUntil(5_000) { c.jam.jam.value?.room == invite.room }
    }
}
