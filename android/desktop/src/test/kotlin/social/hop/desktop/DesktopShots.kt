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

    private fun screen(name: String, route: String? = null, width: Int = W, onboarded: Boolean = true, consented: Boolean = onboarded, then: ((AppContainer, FakeBackend) -> Unit)? = null, pick: ((FakeBackend) -> String)? = null) {
        for (dark in listOf(false, true)) {
            val (container, backend) = app(dark, onboarded, consented)
            val link = pick?.invoke(backend) ?: route
            // Deep links to Invite open only with an invite pending (an empty one: no code typed).
            if (link == Routes.INVITE) container.pendingInvite.value = ""
            Headless.shot("desktop-$name-${if (dark) "dark" else "light"}", width, H, then = then?.let { t -> { t(container, backend) } }) {
                CompositionLocalProvider(LocalPlatformContext provides container.context!!) {
                    HopRoot(container, deepLink = link, reducedMotion = true, frame = RootFrame.Desktop)
                }
            }
        }
    }

    @Test fun home() = screen("home")
    @Test fun discover() = screen("discover", Routes.DISCOVER)
    @Test fun notifications() = screen("notifications", Routes.NOTIFICATIONS)
    @Test fun messages() = screen("messages", Routes.MESSAGES)
    @Test fun me() = screen("me", Routes.ME)
    @Test fun settings() = screen("settings", Routes.SETTINGS)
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
