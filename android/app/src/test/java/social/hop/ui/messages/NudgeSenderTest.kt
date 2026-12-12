package social.hop.ui.messages

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.HopBackend
import social.hop.data.MemoryPrefs
import social.hop.data.NudgeKind
import social.hop.data.fake.FakeBackend
import social.hop.data.model.FeedId
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NudgeSenderTest {
    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    /** The core takes a moment to send a nudge, as it does on a phone. */
    private class SlowNudges(private val b: FakeBackend) : HopBackend by b {
        override suspend fun nudgeWith(feed: FeedId, kind: Int, data: String): Long {
            delay(300)
            return b.nudgeWith(feed, kind, data)
        }
    }

    /**
     * Picking a kind in the chat's "+" closes the sheet that asked for the sender. The nudge went
     * out, but its sender saw "Cancelled." (and the war and the day's "Wake up" went unrecorded).
     */
    @Test
    fun aNudgePickedInASheetThatClosesStillSaysItWasSent() {
        val fake = FakeBackend({ now }, startOnboarded = true)
        val maya = fake.feedOf("maya")
        val c = AppContainer(null, SlowNudges(fake), MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
        val toasts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val collecting = CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { c.toasts.collect { toasts += it } }
        rule.setContent {
            CompositionLocalProvider(LocalAppContainer provides c) {
                var sheet by remember { mutableStateOf(true) }
                if (sheet) {
                    val send = rememberNudgeSender()
                    LaunchedEffect(Unit) {
                        sheet = false
                        send(maya, "Maya", NudgeKind.WAVE)
                    }
                }
            }
        }
        rule.waitUntil(5_000) { toasts.isNotEmpty() }
        collecting.cancel()
        assertEquals(listOf("You waved at Maya"), toasts.toList())
        assertNotNull(runBlocking { fake.lastNudgeSent(maya) })
    }

    /** The chat's nudge sheet offered every kind during the hour's wait, then toasted the wait after a pick. */
    @Test
    fun theKindSheetSaysHowLongToWait() {
        val picked = mutableListOf<NudgeKind>()
        rule.setContent {
            HopTheme(darkTheme = false, reducedMotion = true) {
                NudgeKindSheet("Maya", wakeUsed = false, wait = 59 * 60_000L, onPick = { picked += it }, onDismiss = {})
            }
        }
        rule.onNodeWithTag("nudge-kinds-note").assertTextEquals("You can nudge again in 59 min")
        rule.onNodeWithTag("nudge-kind-wave").assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<NudgeKind>(), picked)
    }
}
