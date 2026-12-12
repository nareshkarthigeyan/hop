package social.hop.desktop

import androidx.compose.runtime.CompositionLocalProvider
import java.nio.file.Files
import org.junit.BeforeClass
import org.junit.Test
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.MemoryPrefs
import social.hop.data.fake.FakeBackend
import social.hop.platform.DesktopContext
import social.hop.platform.LocalPlatformContext
import social.hop.ui.HopRoot
import social.hop.ui.RootFrame
import social.hop.ui.Routes
import social.hop.ui.theme.ThemeMode

/**
 * The desktop app's screens on the demo backend, light and dark, rendered headless. Run with
 * `./gradlew :desktop:test --tests '*DesktopShots*' -Photshots=<dir>`; PNGs go to build/shots.
 */
class DesktopShots {
    companion object {
        const val W = 1180
        const val H = 820
        private val now = 1_765_400_000_000L

        @BeforeClass @JvmStatic fun only() {
            social.hop.HopBuild.init("0.9.1", debug = false, store = "desktop", updater = false, demoAvailable = true, joinDefaultPubs = false, updateFeedUrl = "")
            org.junit.Assume.assumeTrue("set -Dhop.shots.run=true (gradle -Phop.shotsRun) to render", System.getProperty("hop.shots.run") == "true")
        }
    }

    private fun app(dark: Boolean, onboarded: Boolean = true, consented: Boolean = onboarded): Pair<AppContainer, FakeBackend> {
        val dir = Files.createTempDirectory("hop-desktop-shot").toFile()
        val backend = FakeBackend({ now }, startOnboarded = onboarded)
        val prefs = MemoryPrefs(AppSettings(onboardingDone = onboarded, consentVersion = if (consented) social.hop.ui.onboarding.Consent.VERSION else 0))
        val container = AppContainer(DesktopContext(dir), backend, prefs, isDemo = true, clock = { now })
        container.feedLocal.setThemeMode(if (dark) ThemeMode.Dark else ThemeMode.Light)
        return container to backend
    }

    private fun screen(name: String, route: String? = null, width: Int = W, height: Int = H, onboarded: Boolean = true, consented: Boolean = onboarded, then: ((AppContainer, FakeBackend) -> Unit)? = null, pick: ((FakeBackend) -> String)? = null) {
        for (dark in listOf(false, true)) {
            val (container, backend) = app(dark, onboarded, consented)
            val link = pick?.invoke(backend) ?: route
            // Deep links to Invite open only with an invite pending (an empty one: no code typed).
            if (link == Routes.INVITE) container.pendingInvite.value = ""
            Headless.shot("desktop-$name-${if (dark) "dark" else "light"}", width, height, then = then?.let { t -> { t(container, backend) } }) {
                CompositionLocalProvider(LocalPlatformContext provides container.context!!) {
                    HopRoot(container, deepLink = link, reducedMotion = true, frame = RootFrame.Desktop)
                }
            }
        }
    }

    @Test fun home() = screen("home")
    @Test fun discover() = screen("discover", Routes.DISCOVER)
    /**
     * profile (#97): "People you may know" on the desktop, where it sits below the fold, so the
     * window is tall enough to hold it. The second shot is after the X: the section goes, heading
     * and all, and what follows moves up.
     */
    @Test fun discoverPeople() = screen("discover-people", Routes.DISCOVER, height = 2200)

    @Test fun discoverPeopleHidden() =
        screen("discover-people-hidden", Routes.DISCOVER, height = 2200, then = { c, _ -> c.feedLocal.hidePeopleSection(emptyList(), now) })

    @Test fun notifications() = screen("notifications", Routes.NOTIFICATIONS)
    @Test fun messages() = screen("messages", Routes.MESSAGES)
    @Test fun me() = screen("me", Routes.ME)
    @Test fun settings() = screen("settings", Routes.SETTINGS)

    // ---- Themes (#98): the picker, and the shell in a few of them ----

    @Test fun appearance() = screen("settings-appearance", "settings/appearance")

    private fun themed(p: social.hop.ui.theme.HopPalette, route: String?, screen: String) = screen("theme-${p.name.lowercase()}-$screen", route, then = { c, _ -> c.feedLocal.setPalette(p) })

    @Test fun themeBlazeHome() = themed(social.hop.ui.theme.HopPalette.Blaze, null, "home")
    // A light-only palette whose bar is a strong colour: the rail has to carry it (docs/DESKTOP.md).
    @Test fun themeGameBoyHome() = themed(social.hop.ui.theme.HopPalette.GameBoy, null, "home")
    @Test fun themeDesktopMessages() = themed(social.hop.ui.theme.HopPalette.Desktop, Routes.MESSAGES, "messages")
    @Test fun themeTerminalHome() = themed(social.hop.ui.theme.HopPalette.Terminal, null, "home")
    @Test fun themeNewsprintSettings() = themed(social.hop.ui.theme.HopPalette.Newsprint, Routes.SETTINGS, "settings")
    @Test fun editProfile() = screen("edit-profile", Routes.EDIT_PROFILE)
    @Test fun invite() = screen("invite", Routes.INVITE)
    @Test fun compose() = screen("compose", Routes.compose())
    @Test fun chat() = screen("chat") { social.hop.ui.Routes.chat(it.feedOf("maya")) }
    @Test fun chatNarrow() = screen("chat-narrow", width = 760) { social.hop.ui.Routes.chat(it.feedOf("maya")) }
    @Test fun profile() = screen("profile") { social.hop.ui.Routes.profile(it.feedOf("maya")) }
    @Test fun onboarding() = screen("onboarding", onboarded = false)
    /** The consent screen, as an older install sees it before going on (the same screen as in onboarding). */
    @Test fun consent() = screen("consent", consented = false)
    @Test fun backupWords() = screen("backup-words", Routes.BACKUP_WORDS)
    @Test fun post() = screen("post") { social.hop.ui.Routes.thread(it.simulateIncomingPost("maya", "Kiln night went well. Two bowls survived, one became a very honest ashtray.")) }

    /** A group with game cards and pings: readable on the desktop (playing comes in phase 2). */
    @Test fun groupGames() = screen("group-games") { b ->
        val (group, myFeed) = kotlinx.coroutines.runBlocking { b.groups().first { it.iAmMember }.id to b.me().feed }
        val maya = b.feedOf("maya")
        val chess = b.simulateChatCard(group, maya, social.hop.data.model.ChatAppKind.GAME, social.hop.data.GameType.CHESS.fallback("Maya"), social.hop.data.GameCard(social.hop.data.GameType.CHESS).encode())
        b.simulateChatApp(group, maya, chess, social.hop.data.model.ChatAppKind.GAME_MOVE, org.json.JSONObject().put("m", "e2e4").put("ply", 0).toString())
        repeat(2) { b.simulateChatApp(group, maya, chess, social.hop.data.model.ChatAppKind.GAME_MOVE, social.hop.data.GameRecords.ping(social.hop.data.GameType.CHESS, myFeed).toString()) }
        social.hop.ui.Routes.group(group)
    }

    @Test fun callIncoming() = screen("call-incoming", then = { _, b -> b.simulateIncomingCall("maya", video = true, skipFollowCheck = true) })
    @Test fun callActive() = screen("call-active", then = { c, b ->
        b.simulateIncomingCall("maya", skipFollowCheck = true)
        Thread.sleep(600)
        c.calls.accept(false)
    })

    // ---- Jam (the player's picture is its thumbnail here: no Chromium in headless renders) ----

    private val songs = listOf(
        Triple("kJQP7kiw5Fk", "Despacito", "Luis Fonsi"),
        Triple("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen"),
        Triple("09R8_2nJtjg", "Sugar", "Maroon 5"),
        Triple("OPf0YbXqDm0", "Uptown Funk", "Mark Ronson ft. Bruno Mars"),
    )

    private fun jamOf(c: AppContainer): social.hop.data.model.Jam {
        val me = kotlinx.coroutines.runBlocking { c.backend.me() }
        val friends = kotlinx.coroutines.runBlocking { c.backend.friends(me.feed) }.take(3)
        val people = listOf(me) + friends
        for ((i, s) in songs.withIndex()) {
            val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(480, 360)
            val colors = intArrayOf(listOf(0xFF2B3A55, 0xFF7A3E48, 0xFF3E6B5A, 0xFF6B4E2E)[i].toInt(), 0xFFE8A87C.toInt())
            surface.canvas.drawPaint(org.jetbrains.skia.Paint().apply { shader = org.jetbrains.skia.Shader.makeLinearGradient(0f, 0f, 480f, 360f, colors) })
            social.hop.jam.JamArt.put(s.first, social.hop.media.Bitmap(surface.makeImageSnapshot()))
        }
        val now = System.currentTimeMillis()
        return social.hop.data.model.Jam(
            room = "room1", chat = friends.first().feed, title = "Friday night", host = me, amHost = true, members = people,
            queue = songs.mapIndexed { i, (id, title, artist) -> social.hop.data.model.JamTrack(i + 1, id, title, artist, 215_000L, people[i % people.size]) },
            current = 2, playing = true, positionMs = 84_000, atMs = now, rev = 1, connected = true,
        )
    }

    private fun jamScreen(name: String, mode: social.hop.jam.JamMode, engine: social.hop.jam.DesktopJamEngine.Status) = screen(name, then = { c, _ ->
        social.hop.jam.DesktopPreviews.engine(engine)
        social.hop.jam.DesktopPreviews.jam(c, jamOf(c))
        c.jam.mode.value = mode
        c.jam.expanded.value = true
    })

    /** First Jam on this computer: the video player is downloading; "Open in browser" meanwhile. */
    @Test fun jamDownloading() = jamScreen("jam-video-downloading", social.hop.jam.JamMode.Video, social.hop.jam.DesktopJamEngine.Status.Downloading(42))

    @Test fun jamMusic() = jamScreen("jam-music", social.hop.jam.JamMode.Music, social.hop.jam.DesktopJamEngine.Status.Ready)

    /** Without Chromium (it couldn't be set up): the Jam works, the video opens in the browser. */
    @Test fun jamNoPlayer() = jamScreen("jam-video-no-player", social.hop.jam.JamMode.Video, social.hop.jam.DesktopJamEngine.Status.Failed("offline"))

    /** The mini-player over Messages while a Jam plays. */
    @Test fun jamMini() = screen("jam-mini", route = Routes.MESSAGES, then = { c, _ ->
        social.hop.jam.DesktopPreviews.engine(social.hop.jam.DesktopJamEngine.Status.Ready)
        social.hop.jam.DesktopPreviews.jam(c, jamOf(c))
        c.jam.mode.value = social.hop.jam.JamMode.Music
    })

    /** Keyboard shortcuts drive the same navigator: Cmd+4 Messages, then Cmd+K search. */
    @Test fun shortcutSearch() = screen("shortcut-search", then = { _, _ ->
        check(social.hop.ui.DesktopLayout.shortcut(social.hop.ui.DesktopLayout.Shortcut.Tab(3)))
        check(social.hop.ui.DesktopLayout.shortcut(social.hop.ui.DesktopLayout.Shortcut.Search))
    })

    /** The real hop-core (no pubs): a brand-new account's Home, Messages and profile, with their empty states. */
    @Test fun realCore() {
        org.junit.Assume.assumeTrue("libhop_core not built", runCatching { uniffi.hop.hasIdentity(Files.createTempDirectory("p").toString()); true }.getOrElse { false })
        for (dark in listOf(false, true)) {
            for ((name, route) in listOf("home" to null, "messages" to Routes.MESSAGES, "me" to Routes.ME)) {
                val dir = Files.createTempDirectory("hop-real").toFile()
                val core = social.hop.data.rust.RustBackend(java.io.File(dir, "files/hop"))
                kotlinx.coroutines.runBlocking { core.createIdentity(social.hop.data.model.NodeConfig()) }
                val prefs = MemoryPrefs(AppSettings(onboardingDone = true, consentVersion = social.hop.ui.onboarding.Consent.VERSION, pubs = emptyList()))
                val container = AppContainer(DesktopContext(dir), core, prefs, isDemo = false)
                container.feedLocal.setThemeMode(if (dark) ThemeMode.Dark else ThemeMode.Light)
                Headless.shot("desktop-real-$name-${if (dark) "dark" else "light"}", W, H) {
                    CompositionLocalProvider(LocalPlatformContext provides container.context!!) {
                        HopRoot(container, deepLink = route, reducedMotion = true, frame = RootFrame.Desktop)
                    }
                }
                kotlinx.coroutines.runBlocking { core.close() }
            }
        }
    }
}
