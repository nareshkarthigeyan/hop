package social.hop

/**
 * The Android app's Application: copies this build's `BuildConfig` into [HopBuild] (shared code
 * cannot see `BuildConfig`), then starts Hop as [HopApp] does.
 */
class HopAndroidApp : HopApp() {
    override fun onCreate() {
        HopBuild.init(
            versionName = BuildConfig.VERSION_NAME,
            debug = BuildConfig.DEBUG,
            store = BuildConfig.STORE,
            updater = BuildConfig.UPDATER,
            demoAvailable = BuildConfig.DEMO_AVAILABLE,
            joinDefaultPubs = BuildConfig.JOIN_DEFAULT_PUBS,
            updateFeedUrl = BuildConfig.UPDATE_FEED_URL,
        )
        super.onCreate()
    }
}
