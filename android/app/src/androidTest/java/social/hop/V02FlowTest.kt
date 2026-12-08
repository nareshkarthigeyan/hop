package social.hop

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.MemorySeenStore
import social.hop.data.fake.FakeBackend
import social.hop.data.model.CallState
import social.hop.data.model.Limits
import social.hop.ui.HopRoot
import social.hop.ui.common.LocalTestImageSource
import social.hop.ui.common.TestImageSource
import social.hop.ui.home.FeedFolding

/** The 0.2 features, driven through the real UI against the demo network. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class V02FlowTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var backend: FakeBackend
    private lateinit var container: AppContainer

    /** A photo-like gradient, so encoders have something real to squeeze. */
    private fun photo(i: Int): Bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val p = Paint().apply { shader = LinearGradient(0f, 0f, 1600f, 1200f, 0xFF2F6F8F.toInt() + i * 0x101010, 0xFFE8C9A0.toInt(), Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, 1600f, 1200f, p)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5B2E.toInt() }
        for (k in 0 until 40) c.drawCircle((k * 97 % 1600).toFloat(), (k * 61 % 1200).toFloat(), 20f + k % 7 * 6, dot)
    }

    private fun start(reduced: Boolean = true, release: social.hop.update.Release? = null) {
        // Calls ask for these; grant them up front so no system dialog appears.
        val ins = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        listOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA, android.Manifest.permission.POST_NOTIFICATIONS).forEach {
            runCatching { ins.uiAutomation.grantRuntimePermission(ins.targetContext.packageName, it) }
        }
        backend = FakeBackend(startOnboarded = true)
        container = AppContainer(
            null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, seenStore = MemorySeenStore(),
            releaseSource = social.hop.update.FakeReleaseSource(release),
        )
        rule.setContent {
            CompositionLocalProvider(LocalTestImageSource provides TestImageSource { n -> List(n) { photo(it) } }) {
                HopRoot(container, reducedMotion = reduced)
            }
        }
        waitTag("compose-fab", 20_000)
    }

    private fun waitTag(tag: String, timeout: Long = 10_000) = rule.waitUntilAtLeastOneExists(hasTestTag(tag), timeout)
    private fun waitText(text: String, timeout: Long = 10_000) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)
    private fun prefix(p: String) = SemanticsMatcher("tag starts with $p") { n ->
        n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(p) == true
    }
    private fun gone(tag: String, timeout: Long = 10_000) = rule.waitUntil(timeout) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    @Test
    fun newReplyFoldsIntoItsParentAfterSixSecondsOnScreen() {
        start()
        val me = runBlocking { backend.me() }
        val mine = runBlocking { backend.postsBy(me.feed, 20) }.first { it.replyTo == null }
        val reply = runBlocking { backend.thread(mine.id).replies }.first { !it.author.isMe }
        rule.onNodeWithTag("home-following").performScrollToNode(hasTestTag("thread-${mine.id}"))
        waitTag("reply-row-${reply.id}")
        rule.mainClock.autoAdvance = false
        // Five seconds in: still shown in full.
        rule.mainClock.advanceTimeBy(5_000)
        rule.onNodeWithTag("reply-row-${reply.id}").assertExistsCompat()
        assertTrue(rule.onAllNodesWithTag("fold-${mine.id}").fetchSemanticsNodes().isEmpty())
        // Past six: it folds into the summary row under its parent.
        rule.mainClock.advanceTimeBy(FeedFolding.FOLD_DELAY_MS)
        rule.mainClock.autoAdvance = true
        waitTag("fold-${mine.id}")
        assertTrue(reply.id in container.seen.seen.value)
        waitText("${reply.author.name.substringBefore(' ')} replied")
        // Tapping the summary opens the replies inline again.
        rule.onNodeWithTag("fold-${mine.id}").performClick()
        waitTag("reply-row-${reply.id}")
    }

    @Test
    fun aNewerReleaseShowsACalmCardThatLaterDismisses() {
        start(release = social.hop.update.Release(
            "v0.3.0", "Hop 0.3.0", "## What's new\n- **Faster** sync\n- Quieter notifications", "hop-0.3.0.apk",
            "https://example.invalid/hop-0.3.0.apk", 12_000_000, "https://example.invalid/SHA256SUMS", "https://example.invalid",
        ))
        waitTag("update-card")
        waitText("Hop 0.3.0 is ready")
        waitText("Faster sync")
        rule.onNodeWithTag("update-later").performClick()
        gone("update-card")
        // Settings still offers it, and the Settings icon carries a dot.
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("update-dot")
        rule.onNodeWithTag("open-settings").performClick()
        waitTag("settings-section-about")
        rule.onNodeWithTag("settings-section-about").performClick()
        waitTag("settings-updates")
        rule.onNodeWithTag("settings-updates").performScrollTo()
        waitText("Hop 0.3.0 is available")
    }

    @Test
    fun noCardWhenUpToDate() {
        start(release = social.hop.update.Release("v0.2.0", "Hop 0.2.0", "", "hop-0.2.0.apk", "u", 1, null, "p"))
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("update-card").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun notificationsAreSortedIntoSectionsByPriority() {
        start()
        rule.onNodeWithTag("tab-notifications").performClick()
        waitTag("section-New")
        rule.waitUntilAtLeastOneExists(prefix("notification-card-Reply"), 10_000)
        rule.waitUntilAtLeastOneExists(prefix("notification-quiet-Like"), 10_000)
        waitText("others liked your post")
        // Mentions: conversation only, no quiet rows.
        rule.onNodeWithText("Mentions").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(prefix("notification-quiet-")).fetchSemanticsNodes().isEmpty() }
        rule.onAllNodes(prefix("notification-card-")).onFirst().assertExistsCompat()
    }

    @Test
    fun setAndRemoveAProfilePhoto() {
        start()
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("edit-profile")
        rule.onNodeWithTag("edit-profile").performClick()
        waitTag("choose-photo")
        rule.onNodeWithTag("choose-photo").performClick()
        waitTag("avatar-crop")
        rule.onNodeWithTag("crop-use").performClick()
        rule.waitUntil(15_000) { runBlocking { backend.me().avatarImage } != null }
        val bytes = runBlocking { backend.me().avatarImage }!!
        assertTrue("avatar is ${bytes.size} bytes", bytes.size <= Limits.AVATAR_MAX_BYTES)
        waitText("It travels with your profile")
        rule.onNodeWithTag("remove-photo").performClick()
        rule.waitUntil(10_000) { runBlocking { backend.me().avatarImage } == null }
    }

    @Test
    fun postWithFourImages() {
        start()
        rule.onNodeWithTag("compose-fab").performClick()
        waitTag("compose-field")
        rule.onNodeWithTag("add-images").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("attachment").fetchSemanticsNodes().size == 4 }
        rule.onNodeWithTag("compose-field").performTextInput("Four from the harbour")
        // Sending waits for every image to finish encoding.
        rule.waitUntil(30_000) { rule.onAllNodes(hasTestTag("send-post") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("send-post").performClick()
        val me = runBlocking { backend.me() }
        rule.waitUntil(15_000) { runBlocking { backend.postsBy(me.feed, 5) }.any { it.text == "Four from the harbour" } }
        val post = runBlocking { backend.postsBy(me.feed, 5) }.first { it.text == "Four from the harbour" }
        assertEquals(4, post.images.size)
        assertTrue(post.images.all { it.preview.size <= Limits.PREVIEW_MAX_BYTES })
        assertTrue(post.images.all { maxOf(it.width, it.height) <= Limits.IMAGE_LONG_EDGE })
        // Post rows merge their children's semantics, so look in the unmerged tree.
        rule.waitUntil(25_000) { rule.onAllNodesWithTag("images-${post.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Regression: a reply under a post with images made the feed measure the images'
     *  BoxWithConstraints intrinsically (thread connector rows) and crashed the app. */
    @Test
    fun replyUnderAPostWithImagesDoesNotCrashTheFeed() {
        start()
        rule.onNodeWithTag("compose-fab").performClick()
        waitTag("compose-field")
        rule.onNodeWithTag("add-images").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("attachment").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("compose-field").performTextInput("Pictures, then a reply")
        rule.waitUntil(30_000) { rule.onAllNodes(hasTestTag("send-post") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("send-post").performClick()
        val me = runBlocking { backend.me() }
        rule.waitUntil(15_000) { runBlocking { backend.postsBy(me.feed, 5) }.any { it.text == "Pictures, then a reply" } }
        val post = runBlocking { backend.postsBy(me.feed, 5) }.first { it.text == "Pictures, then a reply" }
        waitTag("compose-fab", 15_000)
        rule.onNodeWithTag("reply-${post.id}", useUnmergedTree = true).performClick()
        waitTag("compose-field")
        rule.onNodeWithTag("compose-field").performTextInput("And a reply under it")
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("send-post") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("send-post").performClick()
        // Home now shows the post with its reply below: the row with images is measured intrinsically.
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("thread-${post.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("images-${post.id}", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun createAGroupAndSendAMessage() {
        start()
        val maya = runBlocking { backend.profile(backend.feedOf("maya")) }
        val theo = runBlocking { backend.profile(backend.feedOf("theo")) }
        rule.onNodeWithTag("tab-messages").performClick()
        waitTag("new-group")
        rule.onNodeWithTag("new-group").performClick()
        waitTag("pick-${maya.handle}")
        rule.onNodeWithTag("pick-${maya.handle}").performClick()
        rule.onNodeWithTag("people-search").performTextInput("theo")
        waitTag("pick-${theo.handle}")
        rule.onNodeWithTag("pick-${theo.handle}").performClick()
        rule.onNodeWithTag("group-next").performClick()
        waitTag("group-name")
        rule.onNodeWithTag("group-name").performTextInput("Allotment")
        rule.onNodeWithTag("group-create").performClick()
        waitTag("group-chat")
        rule.onNodeWithTag("chat-field").performTextInput("Seeds on Saturday?")
        rule.onNodeWithTag("chat-send").performClick()
        waitTag("bubble-me")
        val g = runBlocking { backend.groups() }.first { it.name == "Allotment" }
        assertEquals(3, g.members.size)
        assertTrue(runBlocking { backend.groupMessages(g.id, 20) }.any { it.text == "Seeds on Saturday?" })
        // Someone answers: their name shows over the bubble.
        backend.simulateGroupMessage(g.id, "maya", "Count me in.")
        waitTag("sender-name", 15_000)
        // Group info lists the members.
        rule.onNodeWithTag("group-info").performClick()
        waitTag("member-${maya.handle}")
    }

    @Test
    fun placeMuteAndEndACall() {
        start()
        val maya = runBlocking { backend.profile(backend.feedOf("maya")) }
        rule.onNodeWithTag("tab-messages").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("conversation-${maya.handle}"), 10_000)
        rule.onNodeWithTag("conversation-${maya.handle}").performClick()
        waitTag("chat-call")
        rule.onNodeWithTag("chat-call").performClick()
        waitTag("call-screen")
        waitText("Calling")
        rule.waitUntil(15_000) { container.calls.state.value?.state == CallState.Active }
        rule.onNodeWithTag("call-mute").performClick()
        rule.waitUntil(5_000) { backend.currentCallMuted() }
        rule.onNodeWithTag("call-end").performClick()
        rule.waitUntil(5_000) { backend.currentCallId() == null }
        waitText("Call ended")
        gone("call-screen")
    }

    @Test
    fun receiveAndAnswerACall() {
        start()
        backend.simulateIncomingCall("theo")
        waitTag("call-screen")
        waitText("Incoming call")
        rule.onNodeWithTag("call-accept").performClick()
        rule.waitUntil(10_000) { container.calls.state.value?.state == CallState.Active }
        // Tuck it away and come back.
        rule.onNodeWithTag("call-minimize").performClick()
        waitTag("return-to-call")
        rule.onNodeWithTag("return-to-call").performClick()
        waitTag("call-end")
        backend.simulateRemoteHangup()
        gone("call-screen")
    }

    /** Is a node with this text laid out inside the visible part of the screen? */
    private fun onScreen(text: String): Boolean {
        val nodes = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes()
        return nodes.any { n -> n.boundsInRoot.height > 0f && n.boundsInRoot.bottom > 0f && n.layoutInfo.isPlaced && n.boundsInWindow.top >= 0f }
    }

    @Test
    fun someoneElsesNewPostShowsAtTheTopOrBehindANewPostsPill() {
        start()
        waitTag("home-following")
        rule.waitForIdle()
        // Reading at the top: a live post from someone else appears in view (it used to land just
        // above the viewport, because LazyColumn keeps the first visible item anchored).
        backend.simulateIncomingPost("maya", "Fresh at the top 1")
        rule.waitUntil(10_000) { onScreen("Fresh at the top 1") }
        assertEquals(0, rule.onAllNodesWithTag("new-posts-pill").fetchSemanticsNodes().size)

        // Scrolled down: the post must not yank the list; a "New posts" pill appears instead.
        rule.onNodeWithTag("home-following").performScrollToIndex(6)
        rule.waitForIdle()
        backend.simulateIncomingPost("theo", "Fresh while scrolled 2")
        waitTag("new-posts-pill")
        assertTrue(!onScreen("Fresh while scrolled 2"))
        rule.onNodeWithTag("new-posts-pill").performClick()
        rule.waitUntil(10_000) { onScreen("Fresh while scrolled 2") }
        gone("new-posts-pill")
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsCompat() = assertExists()

