package social.hop.ui.profile

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.NudgeKind
import social.hop.data.fake.FakeBackend
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.theme.HopTheme

/** The nudge button on a friend's profile (0.6, #99), as two emulators showed it misbehaving. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ProfileNudgeTest {
    @get:Rule val rule = createComposeRule()

    private var now = 1_765_400_000_000L
    private val b = FakeBackend({ now }, startOnboarded = true)
    private val c = AppContainer(null, b, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now })
    private val maya = b.feedOf("maya")
    private val toasts = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun open() {
        CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) { c.toasts.collect { toasts += it } }
        rule.setContent {
            HopTheme(darkTheme = false, reducedMotion = true) {
                CompositionLocalProvider(LocalAppContainer provides c) {
                    val controller = rememberNavController()
                    val nav = remember(controller) { Navigator(controller) }
                    CompositionLocalProvider(LocalNavigator provides nav) { ProfileScreen(maya, null) }
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("nudge-button")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForButton(text: String) =
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("nudge-button") and hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitLine(): String? =
        rule.onAllNodes(hasTestTag("nudge-wait")).fetchSemanticsNodes().firstOrNull()?.let { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text }
        }

    /**
     * Maya answered my nudge, and the core takes my reply at once (a nudge war), but the button
     * said "Nudged" with "You can nudge again in 55 min" under it.
     */
    @Test
    fun aNudgeFromThemCanBeAnsweredAtOnce() {
        runBlocking { c.nudges.send(maya, NudgeKind.POKE) }
        now += 2 * 60_000
        b.simulateNudgeFrom(maya)
        open()
        waitForButton("Nudge")
        rule.onNodeWithTag("nudge-button").assertIsEnabled()
        assertEquals(null, waitLine())
    }

    /** A nudge sent with a kind (the long press, or the chat's "+") left the button ready to nudge again. */
    @Test
    fun aNudgeSentElsewhereStartsTheWait() {
        open()
        waitForButton("Nudge")
        runBlocking { c.nudges.send(maya, NudgeKind.WAVE) }
        waitForButton("Nudged")
        assertEquals("You can nudge again in 60 min", waitLine())
    }

    /** A tap answering Maya's nudge counted as a plain nudge: "You nudged Maya", not the war. */
    @Test
    fun aTapThatAnswersTheirNudgeCountsTheWar() {
        b.simulateNudgeFrom(maya)
        now += 20_000
        open()
        waitForButton("Nudge")
        rule.onNodeWithTag("nudge-button").performClick()
        rule.waitUntil(10_000) { toasts.isNotEmpty() }
        assertEquals(listOf("Nudge war: 2 🔥"), toasts.toList())
    }
}
