package social.hop

/**
 * What differs between builds: on Android the values of `BuildConfig` (set per build type in
 * app/build.gradle.kts and copied here by the app's Application class before anything reads
 * them), on the desktop the desktop build's. Shared code reads this instead of `BuildConfig`,
 * which only the app module has. Until [init] runs (unit tests) the values are those of a
 * debug GitHub build.
 */
object HopBuild {
    var versionName: String = "0.0.0"
        private set
    var debug: Boolean = false
        private set
    /** Where this build is installed from: "github", "fdroid", "play" or "desktop". */
    var store: String = "github"
        private set
    var updater: Boolean = true
        private set
    var demoAvailable: Boolean = true
        private set
    var joinDefaultPubs: Boolean = false
        private set
    /** Empty: GitHub Releases. */
    var updateFeedUrl: String = ""
        private set

    fun init(
        versionName: String,
        debug: Boolean,
        store: String,
        updater: Boolean,
        demoAvailable: Boolean,
        joinDefaultPubs: Boolean,
        updateFeedUrl: String,
    ) {
        this.versionName = versionName
        this.debug = debug
        this.store = store
        this.updater = updater
        this.demoAvailable = demoAvailable
        this.joinDefaultPubs = joinDefaultPubs
        this.updateFeedUrl = updateFeedUrl
    }
}
