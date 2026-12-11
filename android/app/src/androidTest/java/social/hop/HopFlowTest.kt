package social.hop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.HopRoot

/**
 * The whole first session, driven through the real UI against the demo network:
 * onboard, post, like, reply, read the thread, send a DM, follow from Discover.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HopFlowTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var backend: FakeBackend

    @Before
    fun setUp() {
        backend = FakeBackend()
        val container = AppContainer(null, backend, MemoryPrefs(), isDemo = true)
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                social.hop.ui.common.LocalTestImageSource provides social.hop.ui.common.TestImageSource { n ->
                    List(n) {
                        val bytes = social.hop.data.fake.FakeImages.png(social.hop.data.fake.FakeImages.Scene.entries[0], 400, 400, it)
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                },
            ) { HopRoot(container, reducedMotion = true) }
        }
    }

    private fun waitForTag(tag: String, timeout: Long = 10_000) =
        rule.waitUntilAtLeastOneExists(hasTestTag(tag), timeout)

    private fun waitForText(text: String, timeout: Long = 10_000) =
        rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)

    private fun tagPrefix(prefix: String) = SemanticsMatcher("testTag starts with $prefix") { node ->
        node.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(prefix) == true
    }

    /** Get started, then the profile step left as it is (generated name, drawn avatar). */
    private fun startAndKeepProfile() {
        waitForTag("create-identity")
        rule.onNodeWithTag("create-identity").performClick()
        passTheme()
        agreeIfAsked()
        waitForTag("onboard-profile-continue")
        rule.onNodeWithTag("onboard-profile-continue").performClick()
    }

    /** The guidelines card, the last step: one button. */
    private fun passGuidelines() {
        waitForTag("guidelines")
        rule.onNodeWithText("Three things to know").assertExists()
        rule.onNodeWithTag("guidelines-done").performClick()
    }

    /** First friend from a pasted invite: the celebration, then on. */
    private fun onboard() {
        startAndKeepProfile()
        waitForTag("friend-paste")
        rule.onNodeWithTag("friend-paste").performClick()
        waitForTag("demo-invite")
        rule.onNodeWithTag("demo-invite").performClick()
        rule.onNodeWithTag("invite-connect").performClick()
        waitForTag("friend-made-continue")
        waitForText("are now friends")
        rule.onNodeWithTag("friend-made-continue").performClick()
        passGuidelines()
        waitForTag("compose-fab", 15_000)
    }

    @Test
    fun onboardPostLikeReplyThreadDmFollow() {
        onboard()
        val me = runBlocking { backend.me() }

        // Post from the composer; it lands at the top of Following.
        rule.onNodeWithTag("compose-fab").performClick()
        waitForTag("compose-field")
        rule.onNodeWithTag("compose-field").performTextInput("Hello from the harbour")
        rule.onNodeWithTag("send-post").performClick()
        waitForText("Hello from the harbour")
        val mine = runBlocking { backend.postsBy(me.feed, 5) }.first { it.text == "Hello from the harbour" }

        // Like it. The heart is optimistic and the backend agrees.
        waitForTag("like-${mine.id}")
        rule.onNodeWithTag("like-${mine.id}").performClick()
        rule.waitUntil(10_000) { runBlocking { backend.thread(mine.id).post.likedByMe } }

        // Reply to it.
        rule.onNodeWithTag("reply-${mine.id}").performClick()
        waitForTag("compose-field")
        rule.onNodeWithTag("compose-field").performTextInput("And a reply to myself")
        rule.onNodeWithTag("send-post").performClick()
        waitForTag("compose-fab")

        // Open the thread: the focal post and the reply are both there.
        rule.onNodeWithTag("post-${mine.id}").performClick()
        waitForTag("thread")
        waitForTag("focal-${mine.id}")
        waitForText("And a reply to myself")
        rule.onNodeWithTag("focal-like").assertExistsCompat()

        // Back to the feed, then send a direct message from the first conversation.
        rule.onNodeWithContentDescription("Back").performClick()
        waitForTag("tab-messages")
        rule.onNodeWithTag("tab-messages").performClick()
        rule.waitUntilAtLeastOneExists(tagPrefix("conversation-"), 10_000)
        rule.onAllNodes(tagPrefix("conversation-")).onFirst().performClick()
        waitForTag("chat-field")
        rule.onNodeWithTag("chat-field").performTextInput("See you at the tram stop")
        rule.onNodeWithTag("chat-send").performClick()
        waitForText("See you at the tram stop")
        val sent = runBlocking { backend.conversations() }.any { it.lastText == "See you at the tram stop" }
        assertTrue("DM reached the backend", sent)

        // Follow someone from Discover.
        val before = runBlocking { backend.following(me.feed).size }
        rule.onNodeWithContentDescription("Back").performClick()
        waitForTag("tab-discover")
        rule.onNodeWithTag("tab-discover").performClick()
        rule.waitUntilAtLeastOneExists(tagPrefix("follow-"), 10_000)
        rule.onAllNodes(tagPrefix("follow-")).onFirst().performScrollTo().performClick()
        rule.waitUntil(10_000) { runBlocking { backend.following(me.feed).size } == before + 1 }
        assertEquals(before + 1, runBlocking { backend.following(me.feed).size })
    }

    @Test
    fun skippingTheInviteLandsOnAnEmptyHome() {
        startAndKeepProfile()
        waitForTag("skip-invite")
        rule.onNodeWithTag("skip-invite").performClick()
        passGuidelines()
        waitForTag("compose-fab")
        rule.onNodeWithText("Friends").assertExistsCompat()
        // The starter checklist is on Home, with the friend item still to do.
        waitForTag("starter-card")
        rule.onNodeWithText("of 5 done", substring = true).assertExistsCompat()
    }

    @Test
    fun theProfilePhotoIsKeptWhenTheNameIsLeftBlank() {
        waitForTag("create-identity")
        rule.onNodeWithTag("create-identity").performClick()
        passTheme()
        agreeIfAsked()
        waitForTag("onboard-choose-photo")
        rule.onNodeWithTag("onboard-choose-photo").performClick()
        waitForTag("crop-use")
        rule.onNodeWithTag("crop-use").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("crop-use")).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("onboard-profile-continue").performClick()
        waitForTag("skip-invite")
        val me = runBlocking { backend.me() }
        assertTrue("photo saved", me.avatarImage != null)
        assertEquals(null, me.displayName)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = assertExists()

    /** The theme step after "Get started": skip the tour and keep the theme as it is. */
    private fun passTheme() {
        waitForTag("theme-tour-choose")
        rule.onNodeWithTag("theme-tour-choose").performClick()
        waitForTag("theme-continue")
        rule.onNodeWithTag("theme-continue").performClick()
    }

    /** The consent step after the theme: tick all five points and agree (skipped if already agreed). */
    private fun agreeIfAsked() {
        val asked = runCatching { rule.waitUntilAtLeastOneExists(androidx.compose.ui.test.hasTestTag("consent-agree"), 5_000) }.isSuccess
        if (!asked) return
        for (tag in social.hop.ui.onboarding.Consent.POINTS.map { it.tag }) {
            rule.onNodeWithTag(tag).performScrollTo().performClick()
        }
        rule.onNodeWithTag("consent-agree").performClick()
    }
}
