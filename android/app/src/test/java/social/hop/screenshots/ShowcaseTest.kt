package social.hop.screenshots

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.ui.components.EmptyState
import social.hop.ui.components.HopTopBar
import social.hop.ui.jam.JamLogo

/**
 * The pattern for showing a screen or component without an emulator: one test
 * per state, fake data inline, [shots] for light and dark. Copy this file for
 * your own screens (docs/E2E.md, "Screenshots without an emulator").
 */
class ShowcaseTest : ScreenshotTest() {

    @Test
    fun emptyState() = shots("showcase-empty-state") {
        Column {
            HopTopBar("Home")
            EmptyState("Nothing here yet", "Posts from your friends show up here.")
        }
    }

    @Test
    fun jamLogo() = shots("showcase-jam-logo", Frame.Component) {
        JamLogo(96.dp)
    }
}
