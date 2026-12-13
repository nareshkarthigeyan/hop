package social.hop.ui.home

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import social.hop.data.OwnFeed
import social.hop.ui.theme.HopTheme

/** Backup words restored on a second device split the account: Home says so and fixes it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class OwnFeedBannerTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun aSplitAccountIsFixedFromHomeAfterSayingWhatGoes() {
        var state by mutableStateOf(OwnFeed.APART)
        var refetches = 0
        rule.setContent {
            HopTheme(darkTheme = false, reducedMotion = true) {
                OwnFeedBanner(state, onRefetch = { refetches++; state = OwnFeed.REFETCHING })
            }
        }
        rule.onNodeWithText("Your posts aren't reaching anyone").assertIsDisplayed()
        rule.onNodeWithTag("own-feed-fix").performClick()
        rule.onNodeWithText("Take back your posts from friends?").assertIsDisplayed()
        assertEquals("nothing happens before confirming", 0, refetches)
        rule.onNodeWithTag("own-feed-confirm").performClick()
        assertEquals(1, refetches)
        rule.onNodeWithText("Getting your posts back from friends…").assertIsDisplayed()
        rule.onNodeWithTag("own-feed-fix").assertDoesNotExist()
    }
}
