package social.hop.ui.settings

/**
 * The shape of Settings: the categories on the top-level screen and an index of every row
 * inside them, which the search box at the top of Settings filters. Plain Kotlin, so the
 * hierarchy and the search are unit-tested (SettingsIndexTest).
 *
 * When you add a row to a sub-screen, add an [SettingsEntry] for it here too.
 */
enum class SettingsSection(val key: String, val title: String, val summary: String) {
    Account("account", "Account", "Profile, backup words, delete account"),
    Devices("devices", "Devices", "Use Hop on a computer, tablet or another phone"), // multi-device (#126)
    Privacy("privacy", "Privacy & safety", "Read receipts, link previews, blocked accounts, muted words"),
    Notifications("notifications", "Notifications", "Permission, calls, sounds, muted chats"),
    Appearance("appearance", "Appearance", "Theme, light or dark, chat wallpaper"),
    Jam("jam", "Jam", "Who sees your Jams, Keep it going, playing in the background"),
    Network("network", "Network & data", "Sync, pubs, reach, storage"),
    About("about", "About & support", "Version, support, privacy policy, credits, licences"),
    Advanced("advanced", "Advanced", "Node id, connection details, developer tools"),
    ;

    companion object {
        fun fromKey(key: String?): SettingsSection? = entries.firstOrNull { it.key == key }
    }
}

/** When a row is shown. Search only offers rows the phone would actually show. */
enum class SettingsGate {
    /** Android 13+: the notification permission. */
    Api33,

    /** Android 14+: the full-screen intent permission. */
    Api34,

    /** Debug builds, where demo mode exists. */
    DemoBuild,

    /** Running on the demo network. */
    DemoOn,

    /** jam: builds where a Jam may play in the background (not Play: [social.hop.Edition.jamBackgroundPlay]). */
    JamBackground,
}

/**
 * One searchable row. [route]: open this screen directly instead of the section's sub-screen
 * (rows such as Bookmarks that sit on the top-level screen). [keywords]: other words people
 * might type for it.
 */
data class SettingsEntry(
    val id: String,
    val title: String,
    val section: SettingsSection,
    val keywords: List<String> = emptyList(),
    val route: String? = null,
    val gates: Set<SettingsGate> = emptySet(),
) {
    /** Shown under the title in search results: where the row lives. */
    val breadcrumb: String get() = if (route != null) "Settings" else section.title
}

object SettingsIndex {

    /** The top-level screen, in order: each inner list is one group, separated by a hairline. */
    val groups: List<List<SettingsSection>> = listOf(
        listOf(SettingsSection.Account, SettingsSection.Devices, SettingsSection.Privacy, SettingsSection.Notifications),
        listOf(SettingsSection.Appearance, SettingsSection.Jam, SettingsSection.Network),
        // Bookmarks and Drafts sit between these two groups as direct rows (SettingsScreen).
        listOf(SettingsSection.About, SettingsSection.Advanced),
    )

    val entries: List<SettingsEntry> = listOf(
        // Account
        SettingsEntry(
            "edit-profile", "Edit profile", SettingsSection.Account,
            listOf("name", "photo", "avatar", "bio", "picture", "layout", "grid", "media first", "hide likes", "hide replies", "profile"),
            route = social.hop.ui.Routes.EDIT_PROFILE,
        ),
        SettingsEntry("albums", "Albums", SettingsSection.Account, listOf("album", "media", "photos", "pages", "profile"), route = social.hop.ui.profile.ProfileRoutes.ALBUMS),
        SettingsEntry("archive", "Archived media", SettingsSection.Account, listOf("archive", "hidden", "restore", "photos", "media"), route = social.hop.ui.profile.ProfileRoutes.ARCHIVE),
        SettingsEntry("links", "Profile links", SettingsSection.Account, listOf("link", "website", "github", "instagram", "social", "url", "profile"), route = social.hop.ui.profile.ProfileRoutes.LINKS),
        SettingsEntry("backup-words", "Show backup words", SettingsSection.Account, listOf("recovery", "phrase", "mnemonic", "24 words", "key", "backup", "seed", "restore")),
        SettingsEntry("handle", "Handle", SettingsSection.Account, listOf("username", "@")),
        SettingsEntry("devices", "Devices", SettingsSection.Devices, listOf("link", "computer", "desktop", "laptop", "tablet", "another phone", "sign out", "main device", "qr", "scan")), // multi-device (#126)
        SettingsEntry("delete-account", "Delete account", SettingsSection.Account, listOf("remove", "erase", "close", "deactivate", "data deletion", "leave hop"), route = SettingsRoutes.DELETE_ACCOUNT),
        // Privacy & safety
        SettingsEntry("read-receipts", "Read receipts", SettingsSection.Privacy, listOf("seen", "ticks", "chat", "messages")),
        SettingsEntry("typing-indicator", "Send typing indicator", SettingsSection.Privacy, listOf("typing", "chat", "messages")),
        SettingsEntry("link-previews", "Link previews", SettingsSection.Privacy, listOf("links", "youtube", "embed", "preview", "browser")),
        SettingsEntry("exchange-rates", "Exchange rates", SettingsSection.Privacy, listOf("currency", "money", "splits", "convert", "frankfurter")), // money lane (#95)
        SettingsEntry("block-screenshots", "Block screenshots of media", SettingsSection.Privacy, listOf("screenshot", "screen", "capture", "record", "secure", "photos", "media")),
        SettingsEntry("who-can-call", "Who can call you", SettingsSection.Privacy, listOf("calls", "mutual", "follow")),
        SettingsEntry("muted-words", "Muted words", SettingsSection.Privacy, listOf("filter", "hide", "mute")),
        SettingsEntry("show-deleted", "Show deleted posts", SettingsSection.Privacy, listOf("deleted", "removed", "tombstone", "hide")),
        SettingsEntry("blocked", "Blocked accounts", SettingsSection.Privacy, listOf("block", "people", "unblock")),
        // Notifications
        SettingsEntry("notifications", "Notifications", SettingsSection.Notifications, listOf("permission", "alerts", "messages", "replies", "mentions"), gates = setOf(SettingsGate.Api33)),
        SettingsEntry("sounds", "Sounds", SettingsSection.Notifications, listOf("ringtone", "ringback", "notification sound", "8-bit", "tone", "ring")),
        SettingsEntry("incoming-calls", "Incoming calls", SettingsSection.Notifications, listOf("full screen", "lock screen", "ring", "calls"), gates = setOf(SettingsGate.Api34)),
        SettingsEntry("muted-chats", "Muted chats", SettingsSection.Notifications, listOf("mute", "silence", "chat", "messages")),
        // Appearance
        SettingsEntry(
            "theme", "Theme", SettingsSection.Appearance,
            listOf("dark", "light", "colours", "colors", "palette", "accent", "paper", "surprise") +
                social.hop.ui.theme.HopPalette.entries.map { it.title.lowercase() },
        ),
        SettingsEntry("palette", "Light or dark", SettingsSection.Appearance, listOf("dark", "light", "system", "mode", "night")),
        SettingsEntry("chat-wallpaper", "Chat wallpaper", SettingsSection.Appearance, listOf("background", "chat", "messages", "gradient", "pattern")),
        // Network & data
        SettingsEntry("sync", "Sync", SettingsSection.Network, listOf("full relay", "light", "always on", "battery", "background")),
        SettingsEntry("background", "Run in the background", SettingsSection.Network, listOf("battery", "optimisation", "optimization", "sleep")),
        SettingsEntry("pubs", "Pubs", SettingsSection.Network, listOf("server", "relay", "invite", "add pub", "always on")),
        SettingsEntry("auto-pubs", "Use community pubs automatically", SettingsSection.Network, listOf("pubs", "auto")),
        SettingsEntry("reach", "How reachable am I", SettingsSection.Network, listOf("network", "peers", "reach", "health")),
        SettingsEntry("jam-show-friends", "Show my Jams to friends", SettingsSection.Jam, listOf("jam", "music", "video", "friends", "watching", "presence", "live")),
        SettingsEntry("jam-continue", "Offer to Jam what I'm playing", SettingsSection.Jam, listOf("jam", "music", "spotify", "youtube", "now playing", "continue", "notification access")),
        SettingsEntry("jam-background", "Keep playing in the background", SettingsSection.Jam, listOf("jam", "music", "lock screen", "screen off", "youtube", "play", "notification"), gates = setOf(SettingsGate.JamBackground)),
        SettingsEntry("storage", "Storage", SettingsSection.Network, listOf("cache", "images", "space", "download", "wi-fi", "data")),
        // Rows on the top-level screen itself ([section] only groups them for search).
        SettingsEntry("bookmarks", "Bookmarks", SettingsSection.Privacy, listOf("saved", "posts"), route = social.hop.ui.Routes.BOOKMARKS),
        SettingsEntry("drafts", "Drafts", SettingsSection.Privacy, listOf("unsent", "posts"), route = social.hop.ui.Routes.DRAFTS),
        SettingsEntry("music", "Jam library", SettingsSection.Privacy, listOf("music", "songs", "videos", "playlists", "library", "saved", "jam", "recently played"), route = social.hop.ui.jam.MusicRoutes.LIBRARY),
        // About & support
        SettingsEntry("guidelines", "How Hop works", SettingsSection.About, listOf("guidelines", "rules", "community", "help")),
        SettingsEntry("support", "Get support", SettingsSection.About, listOf("help", "issues", "bug", "report", "problem", "contact", "feedback")),
        SettingsEntry("privacy-policy", "Privacy policy", SettingsSection.About, listOf("privacy", "data", "policy", "deletion", "gdpr")),
        SettingsEntry("website", "Website", SettingsSection.About, listOf("site", "web", "homepage", "docs")),
        SettingsEntry("github", "Source code", SettingsSection.About, listOf("github", "source", "code", "repo", "contribute", "open source")),
        SettingsEntry("host-pub", "Host a pub", SettingsSection.About, listOf("run", "server", "support", "pub")),
        SettingsEntry("credits", "Credits", SettingsSection.About, listOf("contributors", "thanks", "people", "github")),
        SettingsEntry(
            "licences", "Licences", SettingsSection.About,
            listOf(
                "licence", "license", "licenses", "apache", "font", "inter", "open source", "gpl", "attribution", "credit",
                "trivia", "open trivia db", "opentdb", "cc by-sa", "creative commons", "sharealike", "share alike",
                "word list", "hop words", "scowl", "ukacd", "cryptics",
            ),
            route = SettingsRoutes.LICENCES,
        ),
        // Advanced
        SettingsEntry("node-id", "Node id", SettingsSection.Advanced, listOf("identity", "public key", "feed id", "copy")),
        SettingsEntry("this-node", "This node", SettingsSection.Advanced, listOf("status", "peers", "feeds", "messages stored", "online")),
        SettingsEntry("relay", "Relay", SettingsSection.Advanced, listOf("connection", "iroh", "server")),
        SettingsEntry("demo", "Demo network", SettingsSection.Advanced, listOf("fake", "sample", "debug"), gates = setOf(SettingsGate.DemoBuild)),
        SettingsEntry("demo-ring", "Incoming call", SettingsSection.Advanced, listOf("ring", "test call", "simulate"), gates = setOf(SettingsGate.DemoBuild, SettingsGate.DemoOn)),
    )

    /**
     * Rows matching [query]: every word of the query must appear in the row's title, keywords or
     * section name (case-insensitive). Rows whose title starts with the query come first, then
     * rows whose title contains it, then matches on keywords only; ties keep index order.
     */
    fun search(query: String, open: Set<SettingsGate>): List<SettingsEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val words = q.split(Regex("\\s+"))
        return entries
            .asSequence()
            .filter { open.containsAll(it.gates) }
            .filter { e ->
                val hay = (listOf(e.title, e.breadcrumb) + e.keywords).joinToString(" ").lowercase()
                words.all { it in hay }
            }
            .sortedBy { e ->
                val t = e.title.lowercase()
                when {
                    t.startsWith(q) -> 0
                    q in t -> 1
                    words.all { it in t } -> 2
                    else -> 3
                }
            }
            .toList()
    }

    /** Where a search result leads. */
    fun routeOf(entry: SettingsEntry): String = entry.route ?: SettingsRoutes.section(entry.section)
}

/** Settings routes. Registered in HopRoot (marked `// settings`). */
object SettingsRoutes {
    const val SECTION = "settings/{section}"
    fun section(s: SettingsSection) = "settings/${s.key}"

    /** Everyone in Credits, when there are more than fit on the About screen. */
    const val CONTRIBUTORS = "settingsContributors"

    /** Every work Hop bundles from someone else, and the licence text each one ships under. */
    const val LICENCES = "settingsLicences"

    /** multi-device (#126): Account → Devices. */
    const val DEVICES = "settingsDevices"

    /** account: Account → Delete account. */
    const val DELETE_ACCOUNT = "settingsDeleteAccount"

    /** mascot: About → Mascot gallery, debug builds only. */
    const val MASCOT_GALLERY = "settingsMascotGallery"
    const val CONSENT = "settingsConsent"
}
