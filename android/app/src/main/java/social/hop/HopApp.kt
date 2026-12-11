package social.hop

import android.app.Application
import androidx.work.Configuration
import social.hop.data.DataStorePrefs
import social.hop.data.HopBackend
import social.hop.data.UnavailableBackend
import social.hop.data.fake.FakeBackend
import social.hop.data.rust.RustBackendFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class HopApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Debug builds without the native core default to the demo network.
        val prefs = DataStorePrefs(this, demoDefault = BuildConfig.DEMO_AVAILABLE && !RustBackendFactory.AVAILABLE)
        // Only builds with the demo network need the settings before the first frame,
        // to pick the backend: release builds skip this blocking read.
        val settings = if (BuildConfig.DEMO_AVAILABLE) runBlocking { prefs.settings.first() } else null
        val demo = settings?.demoMode == true
        val backend: HopBackend = when {
            // The demo network lives in memory; after onboarding once it comes back joined.
            demo -> FakeBackend(simulateActivity = true, startOnboarded = settings?.onboardingDone == true, peerMedia = social.hop.call.SyntheticPeerMedia())
            else -> RustBackendFactory.create(this)
                ?: UnavailableBackend("This build of Hop doesn't include the Hop core.")
        }
        container = AppContainer(this, backend, prefs, isDemo = demo)
        container.notifier?.start()
        container.sync?.start()
        social.hop.jam.JamPlayback.start(this, container) // jam: the player, outside any screen
        social.hop.data.DeviceEvents.start(this, container) // multi-device (#126)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.INFO).build()
}
