package social.hop.jam

/**
 * Follows the app to the front and back (a session ends after 30 minutes away). Debug
 * builds also take a fake session over adb ([DebugNowPlaying]).
 */
actual fun watchContinueJam(context: android.content.Context?, c: ContinueJam) {
    if (context == null) return
    android.os.Handler(android.os.Looper.getMainLooper()).post {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = c.foreground()
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) = c.background()
        })
        val src = c.source as? AndroidNowPlaying
        if (social.hop.HopBuild.debug && src != null) DebugNowPlaying.register(context, src) { c.check() }
    }
}
