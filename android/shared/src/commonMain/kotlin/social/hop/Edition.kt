package social.hop

/**
 * Which edition of Hop this is, and what differs between them: one place instead of
 * `BuildConfig` checks spread over the app. The GitHub release and F-Droid builds carry the
 * full feature set; the Google Play build (`playRelease`) a reduced one, to fit Play's policies.
 *
 * The values come from `BuildConfig` (set per build type in `app/build.gradle.kts`) through
 * [HopBuild], which the app fills in at start-up, so this also works in shared code.
 * [forStore] gives the same flags for any store, for tests and docs (docs/PLAY_STORE.md,
 * "Builds and editions").
 */
object Edition {
    /** Where this build is installed from: "github", "fdroid" or "play". */
    val store: String get() = HopBuild.store

    /** The Google Play build. */
    val isPlay: Boolean get() = HopBuild.store == STORE_PLAY

    /**
     * In-app updates from GitHub Releases (download, verify, install). Only in the GitHub
     * build: F-Droid and Play install updates themselves, and Play forbids self-updating apps
     * (no `REQUEST_INSTALL_PACKAGES` there).
     */
    val updater: Boolean get() = HopBuild.updater

    /**
     * A Jam keeps playing with the app in the background or the screen locked, like a music
     * app (a media-playback foreground service and lock-screen controls). Off on Play: YouTube's
     * embedded-player terms don't allow playing a video nobody can see, so there the Jam
     * pauses on this phone when hidden and picture-in-picture is the way to keep watching.
     * Audio mode never opens picture-in-picture, so on Play leaving the app in audio mode
     * pauses the Jam on this phone; elsewhere it plays on behind the media notification.
     */
    val jamBackgroundPlay: Boolean get() = HopBuild.store != STORE_PLAY

    /** Who installs updates when [updater] is off, for Settings ("Updates come from …"). */
    val updatesFrom: String? get() = forStore(HopBuild.store).updatesFrom

    /** The flags of an edition; [forStore] of [store] matches the getters above. */
    data class Flags(
        val store: String,
        val isPlay: Boolean,
        val updater: Boolean,
        val jamBackgroundPlay: Boolean,
        val updatesFrom: String?,
    )

    fun forStore(store: String): Flags = Flags(
        store = store,
        isPlay = store == STORE_PLAY,
        updater = store == STORE_GITHUB,
        jamBackgroundPlay = store != STORE_PLAY,
        updatesFrom = when (store) {
            STORE_PLAY -> "Google Play"
            STORE_FDROID -> "F-Droid"
            STORE_DESKTOP -> "Hop's GitHub releases (download the new installer)"
            else -> null
        },
    )

    const val STORE_GITHUB = "github"
    const val STORE_FDROID = "fdroid"
    const val STORE_PLAY = "play"

    /** The desktop app (docs/DESKTOP.md): installers from GitHub Releases, no self-update yet. */
    const val STORE_DESKTOP = "desktop"
}
