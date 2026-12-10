package social.hop

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.ui.HopRoot

/**
 * Not a test of behaviour: renders the 0.2 screens on the demo network and saves
 * PNGs to the app's external files dir (shots/), in whatever night mode the device
 * is in. scripts/v02-screenshots.sh runs it in light and dark and pulls the files.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {

    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val mode: String
        get() = if ((context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) "dark" else "light"

    private fun shot(name: String) {
        rule.waitForIdle()
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(dir, "${mode}_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitTag(tag: String, timeout: Long = 15_000) = rule.waitUntilAtLeastOneExists(hasTestTag(tag), timeout)
    private fun waitText(text: String, timeout: Long = 15_000) = rule.waitUntilAtLeastOneExists(hasText(text, substring = true), timeout)
    private fun prefix(p: String) = SemanticsMatcher("tag starts with $p") { n ->
        n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith(p) == true
    }

    private lateinit var container: AppContainer

    private fun scene(i: Int): android.graphics.Bitmap {
        val scenes = social.hop.data.fake.FakeImages.Scene.entries
        val bytes = social.hop.data.fake.FakeImages.png(scenes[i % scenes.size], 960, 720, i)
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun start(onboarded: Boolean = true, release: social.hop.update.Release? = null): FakeBackend {
        val backend = FakeBackend(startOnboarded = onboarded)
        container = AppContainer(
            null, backend, MemoryPrefs(AppSettings(onboardingDone = onboarded)), isDemo = true,
            releaseSource = social.hop.update.FakeReleaseSource(release),
        )
        rule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                social.hop.ui.common.LocalTestImageSource provides social.hop.ui.common.TestImageSource { n -> List(n) { scene(it + 2) } },
            ) { HopRoot(container, reducedMotion = false) }
        }
        return backend
    }

    private fun imagePost(backend: FakeBackend, network: Boolean): social.hop.data.model.Post = kotlinx.coroutines.runBlocking {
        (if (network) backend.networkTimeline(100) else backend.homeTimeline(100))
            .first { it.images.isNotEmpty() && it.replyTo == null && it.repostedBy == null && (!network || it.author.hop == 2) }
    }

    /** The new onboarding, step by step: welcome, profile, first friend (choices, my code), celebration, guidelines. */
    @Test
    fun onboarding() {
        start(onboarded = false)
        waitTag("create-identity")
        rule.mainClock.advanceTimeBy(1_500)
        shot("19_welcome")
        rule.onNodeWithTag("create-identity").performClick()
        agreeIfAsked()
        waitTag("onboard-profile-continue")
        rule.mainClock.advanceTimeBy(2_000)
        shot("20_profile")
        rule.onNodeWithTag("onboard-profile-continue").performClick()
        waitTag("friend-show-code")
        rule.mainClock.advanceTimeBy(600)
        shot("21_first_friend")
        rule.onNodeWithTag("friend-show-code").performClick()
        waitTag("invite-qr")
        rule.mainClock.advanceTimeBy(600)
        shot("22_my_code")
        rule.onNodeWithTag("friend-other-ways").performScrollTo().performClick()
        waitTag("friend-paste")
        rule.onNodeWithTag("friend-paste").performClick()
        waitTag("demo-invite")
        rule.onNodeWithTag("demo-invite").performClick()
        rule.onNodeWithTag("invite-connect").performClick()
        waitTag("friend-made-continue")
        rule.mainClock.advanceTimeBy(2_000)
        shot("23_friend_made")
        rule.onNodeWithTag("friend-made-continue").performClick()
        waitTag("guidelines-done")
        rule.mainClock.advanceTimeBy(600)
        shot("24_guidelines")
    }

    @Test
    fun homeFoldAndImages() {
        val backend = start()
        waitTag("compose-fab")
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(1_500)
        shot("30_home_new_replies")
        rule.mainClock.advanceTimeBy(7_000)
        rule.mainClock.advanceTimeBy(1_500)
        rule.mainClock.autoAdvance = true
        shot("31_home_folded")
        val withImages = imagePost(backend, network = false)
        rule.onNodeWithTag("home-following").performScrollToKey(withImages.rowKey)
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("image-full-${withImages.images.first().hash}"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        shot("32_home_images")
        rule.onAllNodes(prefix("image-"), useUnmergedTree = true).onFirst().performClick()
        waitTag("image-viewer")
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("viewer-full"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(1_000)
        shot("33_image_viewer")
    }

    @Test
    fun networkImagesTapToLoad() {
        val backend = start()
        waitTag("compose-fab")
        rule.onNodeWithText("Network").performClick()
        waitTag("home-network")
        rule.onNodeWithTag("home-network").performScrollToKey(imagePost(backend, network = true).rowKey)
        rule.mainClock.advanceTimeBy(1_000)
        shot("34_network_tap_to_load")
    }

    @Test
    fun notifications() {
        start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-notifications").performClick()
        waitTag("notifications")
        rule.mainClock.advanceTimeBy(1_000)
        shot("40_notifications")
        rule.onNodeWithText("Mentions").performClick()
        rule.mainClock.advanceTimeBy(800)
        shot("41_notifications_mentions")
    }

    @Test
    fun updateCard() {
        start(release = social.hop.update.Release(
            "v0.3.0", "Hop 0.3.0",
            "## What's new\n- **Voice notes** in messages\n- Faster sync on slow networks\n- Quieter notifications at night",
            "hop-0.3.0.apk", "https://example.invalid/a.apk", 30_000_000, "https://example.invalid/SHA256SUMS", "https://example.invalid",
        ))
        waitTag("update-card")
        rule.mainClock.advanceTimeBy(800)
        shot("70_update_card")
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("open-settings")
        rule.onNodeWithTag("open-settings").performClick()
        waitTag("settings-updates")
        rule.onNodeWithTag("settings-updates").performScrollTo()
        rule.mainClock.advanceTimeBy(600)
        shot("71_settings_update")
    }

    @Test
    fun storage() {
        start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("open-settings")
        rule.onNodeWithTag("open-settings").performClick()
        waitTag("settings-section-network")
        rule.onNodeWithTag("settings-section-network").performClick()
        waitTag("settings-storage")
        rule.onNodeWithTag("settings-storage").performScrollTo().performClick()
        waitTag("storage-total")
        rule.mainClock.advanceTimeBy(1_000)
        shot("50_storage")
    }

    /** Settings: the top level, search, and each category. `scripts/v02-screenshots.sh settings` */
    @Test
    fun settings() {
        start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("open-settings")
        rule.onNodeWithTag("open-settings").performClick()
        waitTag("settings-section-account")
        rule.mainClock.advanceTimeBy(800)
        shot("80_settings")
        rule.onNodeWithTag("settings-search").performTextInput("dark")
        waitTag("settings-result-theme")
        shot("81_settings_search")
        rule.onNodeWithTag("settings-search").performTextClearance()
        for ((i, key) in listOf("account", "privacy", "notifications", "appearance", "network", "about", "advanced").withIndex()) {
            waitTag("settings-section-$key")
            rule.onNodeWithTag("settings-section-$key").performScrollTo().performClick()
            waitTag("settings-$key".replace("settings-network", "settings-network-data"))
            if (key == "account") {
                rule.onNodeWithTag("show-words").performScrollTo().performClick()
                waitTag("word-grid")
            }
            rule.mainClock.advanceTimeBy(800)
            shot("8${i + 2}_settings_$key")
            rule.onNodeWithContentDescription("Back").performClick()
        }
    }

    @Test
    fun profilePhoto() {
        start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("edit-profile")
        rule.onNodeWithTag("edit-profile").performClick()
        waitTag("choose-photo")
        rule.mainClock.advanceTimeBy(600)
        shot("51_edit_profile")
        rule.onNodeWithTag("choose-photo").performClick()
        waitTag("avatar-crop")
        rule.mainClock.advanceTimeBy(600)
        shot("52_avatar_crop")
        rule.onNodeWithTag("crop-use").performClick()
        waitTag("remove-photo")
        rule.mainClock.advanceTimeBy(800)
        shot("53_edit_profile_photo")
    }

    @Test
    fun composerImages() {
        start()
        waitTag("compose-fab")
        rule.onNodeWithTag("compose-fab").performClick()
        waitTag("compose-field")
        rule.onNodeWithTag("compose-field").performTextInput("Kiln opened this morning. Three bowls survived.")
        rule.onNodeWithTag("add-images").performClick()
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("send-post") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.mainClock.advanceTimeBy(600)
        shot("54_composer_images")
    }

    @Test
    fun groups() {
        val backend = start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-messages").performClick()
        rule.waitUntilAtLeastOneExists(prefix("group-row-"), 15_000)
        rule.mainClock.advanceTimeBy(600)
        shot("60_messages_with_groups")
        rule.onNodeWithTag("new-group").performClick()
        val maya = kotlinx.coroutines.runBlocking { backend.profile(backend.feedOf("maya")) }
        val theo = kotlinx.coroutines.runBlocking { backend.profile(backend.feedOf("theo")) }
        waitTag("pick-${maya.handle}")
        rule.onNodeWithTag("pick-${maya.handle}").performClick()
        rule.onNodeWithTag("pick-${theo.handle}").performClick()
        rule.mainClock.advanceTimeBy(600)
        shot("61_new_group_pick")
        rule.onNodeWithTag("group-next").performClick()
        waitTag("group-name")
        rule.onNodeWithTag("group-name").performTextInput("Allotment")
        rule.mainClock.advanceTimeBy(400)
        shot("62_new_group_name")
        rule.onNodeWithTag("group-create").performClick()
        waitTag("group-chat")
        rule.onNodeWithTag("chat-field").performTextInput("Seeds on Saturday? I'll bring the trays.")
        rule.onNodeWithTag("chat-send").performClick()
        val g = kotlinx.coroutines.runBlocking { backend.groups() }.first { it.name == "Allotment" }
        backend.simulateGroupMessage(g.id, "maya", "Count me in. Bringing the good trowel.")
        backend.simulateGroupMessage(g.id, "maya", "And coffee.")
        backend.simulateGroupMessage(g.id, "theo", "Saturday works. Ten?")
        waitText("Saturday works")
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent 111").close()
        rule.mainClock.advanceTimeBy(800)
        shot("63_group_chat")
        rule.onNodeWithTag("group-info").performClick()
        waitTag("group-info-screen")
        rule.mainClock.advanceTimeBy(600)
        shot("64_group_info")
    }

    @Test
    fun calls() {
        val backend = start()
        waitTag("compose-fab")
        val maya = kotlinx.coroutines.runBlocking { backend.profile(backend.feedOf("maya")) }
        kotlinx.coroutines.runBlocking { container.calls.place(maya, video = false) }
        waitTag("call-screen")
        rule.mainClock.advanceTimeBy(1_200)
        shot("80_call_outgoing")
        rule.waitUntil(15_000) { container.calls.state.value?.state == social.hop.data.model.CallState.Active }
        rule.waitUntil(5_000) { container.calls.state.value?.stats != null }
        rule.mainClock.advanceTimeBy(600)
        shot("81_call_active")
        rule.onNodeWithTag("call-minimize").performClick()
        waitTag("return-to-call")
        rule.mainClock.advanceTimeBy(600)
        shot("82_call_minimized")
        rule.onNodeWithTag("return-to-call").performClick()
        rule.onNodeWithTag("call-end").performClick()
        rule.waitUntil(10_000) { container.calls.state.value == null }
        backend.simulateIncomingCall("theo", video = false)
        waitTag("call-accept")
        rule.mainClock.advanceTimeBy(1_200)
        shot("83_call_incoming")
        rule.onNodeWithTag("call-decline").performClick()
        rule.waitUntil(10_000) { container.calls.state.value == null }
        backend.simulateIncomingCall("ines", video = true)
        waitTag("call-accept-voice")
        rule.mainClock.advanceTimeBy(1_200)
        shot("84_call_incoming_video")
        rule.onNodeWithTag("call-decline").performClick()
    }

    @Test
    fun profileHeader() {
        val backend = start()
        waitTag("compose-fab")
        rule.onNodeWithTag("tab-me").performClick()
        waitTag("edit-profile")
        rule.mainClock.advanceTimeBy(800)
        shot("60_profile_me")
        // Someone else's profile, opened from their avatar in the feed. Posts is the first tab.
        rule.onNodeWithTag("tab-home").performClick()
        waitTag("compose-fab")
        val author = kotlinx.coroutines.runBlocking {
            backend.homeTimeline(40).first { !it.author.isMe && it.repostedBy == null && it.replyTo == null }.author
        }
        rule.onAllNodesWithContentDescription(social.hop.ui.components.ProfileTap.label(author)).onFirst().performClick()
        waitTag("follow-button")
        rule.mainClock.advanceTimeBy(800)
        shot("61_profile_friend")
    }

    /** The consent step after "Get started": tick all five points and agree (skipped if already agreed). */
    private fun agreeIfAsked() {
        val asked = runCatching { rule.waitUntilAtLeastOneExists(androidx.compose.ui.test.hasTestTag("consent-agree"), 5_000) }.isSuccess
        if (!asked) return
        for (tag in social.hop.ui.onboarding.Consent.POINTS.map { it.tag }) {
            rule.onNodeWithTag(tag).performScrollTo().performClick()
        }
        rule.onNodeWithTag("consent-agree").performClick()
    }
}
