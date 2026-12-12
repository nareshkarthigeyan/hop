@file:Suppress("StateFlowValueCalledInComposition") // screenshot fixtures: fixed state, read once

package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.roborazziSystemPropertyOutputDirectory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.data.model.ChatSend
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.data.model.Profile
import social.hop.jam.JamArt
import social.hop.jam.JamMode
import social.hop.ui.LocalNavigator
import social.hop.ui.Navigator
import social.hop.ui.TestData
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.LocalNow
import social.hop.ui.jam.JamFullPlayer
import social.hop.ui.jam.rememberJamPlayerMotion
import social.hop.ui.settings.SettingsSectionScreen
import social.hop.ui.theme.HopPalette
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.ThemeMode

/**
 * Themes (#98): the Appearance picker (light, dark, a fixed-mode theme, and a 360 dp phone at
 * font scale 1.3), then for every new theme Home, a DM, the Jam player and Settings in each
 * mode it has: `themes98-<theme>-<mode>-<screen>.png`.
 * Run: `./gradlew :app:recordRoborazziDebug --tests 'social.hop.screenshots.ThemePickerShots'`.
 */
class ThemePickerShots : ScreenshotTest() {
    private companion object {
        /** Tall enough for the whole Appearance page in one picture. */
        const val TALL = "w412dp-h2000dp-port-420dpi"
        const val SMALL_TALL = "w360dp-h2600dp-port-420dpi"
    }

    @get:Rule val rule = createComposeRule()

    private val now = 1_765_400_000_000L

    private fun container(): Pair<AppContainer, FakeBackend> {
        val backend = FakeBackend({ now }, startOnboarded = true)
        return AppContainer(null, backend, MemoryPrefs(AppSettings(onboardingDone = true)), isDemo = true, clock = { now }) to backend
    }

    /**
     * Renders [content] the way HopRoot does: the theme follows the container's stored palette
     * and mode, so tapping a card in the picker restyles the shot. [width] x [height] dp
     * (null: the 1080 x 2400 phone), at [fontScale].
     */
    /** What is on screen; the rule allows one setContent per test, so later shots swap this. */
    private class Shot(
        val container: AppContainer,
        val width: Int?,
        val height: Int?,
        val fontScale: Float,
        val content: @Composable () -> Unit,
    )

    private val current = androidx.compose.runtime.mutableStateOf<Shot?>(null)

    @OptIn(ExperimentalRoborazziApi::class)
    private fun render(
        name: String,
        container: AppContainer,
        width: Int? = null,
        height: Int? = null,
        fontScale: Float = 1f,
        then: () -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        val first = current.value == null
        current.value = Shot(container, width, height, fontScale, content)
        if (first) rule.setContent { current.value?.let { shot -> androidx.compose.runtime.key(shot) { Show(shot) } } }
        settle()
        then()
        settle()
        rule.onRoot().captureRoboImage("${roborazziSystemPropertyOutputDirectory()}/themes98-$name.png")
    }

    /**
     * [shot] the way HopRoot draws: the theme follows the container's stored palette and mode,
     * so tapping a card in the picker restyles it. [Shot.width] x [Shot.height] dp (null: the
     * 1080 x 2400 phone), at [Shot.fontScale].
     */
    @Composable
    private fun Show(shot: Shot) {
        val container = shot.container
        val look by container.feedLocal.state.collectAsStateWithLifecycle()
        HopTheme(darkTheme = look.themeMode == ThemeMode.Dark, reducedMotion = true, palette = look.palette) {
            CompositionLocalProvider(LocalAppContainer provides container, LocalNow provides now) {
                val controller = rememberNavController()
                val nav = remember(controller) { Navigator(controller) }
                val d = LocalDensity.current
                CompositionLocalProvider(LocalNavigator provides nav, LocalDensity provides Density(d.density, shot.fontScale)) {
                    val px = with(d) { { n: Int -> n.toDp() } }
                    val size = if (shot.width != null) Modifier.size(shot.width.dp, (shot.height ?: 915).dp) else Modifier.size(px(Phone.WIDTH_PX), px(Phone.HEIGHT_PX))
                    Box(size.background(HopTheme.colors.background)) { shot.content() }
                }
            }
        }
    }

    private fun settle() {
        repeat(12) {
            Thread.sleep(120)
            rule.mainClock.advanceTimeBy(150)
            rule.waitForIdle()
        }
    }

    private fun AppContainer.look(p: HopPalette, mode: ThemeMode): AppContainer = apply {
        feedLocal.setPalette(p)
        feedLocal.setThemeMode(mode)
    }

    // ---- The picker -------------------------------------------------------------------------

    @Composable private fun Appearance() = SettingsSectionScreen("appearance")

    @Config(qualifiers = TALL) @Test fun pickerLight() = render("picker-light", container().first.look(HopPalette.Hop, ThemeMode.Light), 412, 2000) { Appearance() }

    @Config(qualifiers = TALL) @Test fun pickerDark() = render("picker-dark", container().first.look(HopPalette.Hop, ThemeMode.Dark), 412, 2000) { Appearance() }

    @Config(qualifiers = SMALL_TALL) @Test fun pickerSmallLargeText() =
        render("picker-small-1.3", container().first.look(HopPalette.Hop, ThemeMode.Light), 360, 2600, fontScale = 1.3f) { Appearance() }

    /** A tap on a card switches the theme at once; a dark-only theme greys out Light / Dark / System. */
    @Config(qualifiers = TALL) @Test fun pickerTapsBlazeAndTheModeSwitchGreysOut() {
        val (c, _) = container()
        c.look(HopPalette.Hop, ThemeMode.Light)
        render("picker-blaze-picked", c, 412, 2000, then = {
            rule.onNodeWithTag("palette-Blaze").performScrollTo().performClick()
        }) { Appearance() }
        assertEquals(HopPalette.Blaze, c.feedLocal.state.value.palette)
        // The mode the user chose is kept for later.
        assertEquals(ThemeMode.Light, c.feedLocal.state.value.themeMode)
        rule.onNodeWithTag("theme-Light").assertIsNotEnabled()
    }

    // Devices and Jam have rows of their own on the top level of Settings.
    @Config(qualifiers = TALL) @Test fun settingsHome() = render("settings-home", container().first.look(HopPalette.Hop, ThemeMode.Light), 412, 1300) { social.hop.ui.settings.SettingsScreen() }

    @Config(qualifiers = TALL) @Test fun settingsJam() = render("settings-jam", container().first.look(HopPalette.Hop, ThemeMode.Dark), 412, 1000) { SettingsSectionScreen("jam") }

    @Config(qualifiers = TALL) @Test fun pickerLightOnlyTheme() = render("picker-gameboy", container().first.look(HopPalette.GameBoy, ThemeMode.Dark), 412, 2000) { Appearance() }

    // ---- Every new theme on four screens -----------------------------------------------------

    private val newThemes = listOf(
        HopPalette.Desktop, HopPalette.Blaze, HopPalette.Invert, HopPalette.Terminal, HopPalette.GameBoy,
        HopPalette.Bubblegum, HopPalette.Vapor, HopPalette.Lemon, HopPalette.Newsprint, HopPalette.Amoled,
    )

    private fun modes(p: HopPalette): List<ThemeMode> = when (p.fixedDark) {
        null -> listOf(ThemeMode.Light, ThemeMode.Dark)
        true -> listOf(ThemeMode.Dark)
        false -> listOf(ThemeMode.Light)
    }

    private fun each(screen: String, setUp: (AppContainer, FakeBackend) -> Unit = { _, _ -> }, content: @Composable (FakeBackend) -> Unit) {
        for (p in newThemes) for (m in modes(p)) {
            val (c, b) = container()
            c.look(p, m)
            setUp(c, b)
            render("${p.name.lowercase()}-${m.name.lowercase()}-$screen", c) { content(b) }
        }
    }

    @Test fun home() = each("home") { social.hop.ui.home.HomeScreen() }

    @Test fun dm() = each("dm", setUp = { _, b ->
        val maya = b.feedOf("maya")
        kotlinx.coroutines.runBlocking {
            b.chatSend(maya, ChatSend(text = "Are we still on for tonight?"))
        }
    }) { b -> social.hop.ui.messages.ChatScreen(b.feedOf("maya")) }

    @Test fun jam() = each("jam", setUp = { c, _ -> jamOn(c) }) {
        val c = LocalAppContainer.current
        JamFullPlayer(c.jam, c.jam.jam.value!!, null, c.jam.mode.value, now, active = false, motion = rememberJamPlayerMotion(), fraction = 1f)
    }

    @Test fun settings() = each("settings") { social.hop.ui.settings.SettingsScreen() }

    // ---- A Jam to show ------------------------------------------------------------------------

    private val names = listOf("You", "Maya Fern", "Kenji Oak", "Aria Stone")
    private fun person(i: Int): Profile =
        TestData.person(names[i].substringBefore(' ').lowercase(), names[i], hop = if (i == 0) 0 else 1)
            .copy(avatarSeed = ByteArray(32) { ((it * 37 + i * 71 + 13) and 0xFF).toByte() })

    private val songs = listOf(
        Triple("kJQP7kiw5Fk", "Despacito", "Luis Fonsi"),
        Triple("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen"),
        Triple("09R8_2nJtjg", "Sugar", "Maroon 5"),
        Triple("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars"),
    )

    private fun jamOn(c: AppContainer) {
        songs.forEachIndexed { i, (id, _, _) ->
            val bmp = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888)
            val colors = listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A, 0xFF6B4E2E)
            Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 480f, 360f, colors[i].toInt(), 0xFFE8A87C.toInt(), Shader.TileMode.CLAMP) })
            JamArt.put(id, bmp)
        }
        val j = Jam(
            room = "room1", chat = "@maya.ed25519", title = "Friday night", host = person(0), amHost = true,
            members = List(4) { person(it) },
            queue = songs.mapIndexed { i, (id, title, artist) -> JamTrack(i + 1, id, title, artist, 215_000L, person(i % 4)) },
            current = 1, playing = true, positionMs = 84_000, atMs = now, rev = 1, connected = true,
        )
        c.jam.preview(j)
        c.jam.mode.value = JamMode.Music
    }
}
