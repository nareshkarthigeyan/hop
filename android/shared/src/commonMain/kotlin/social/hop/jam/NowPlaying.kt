package social.hop.jam

/** #116: what other apps are playing, and a way to pause them. */
interface NowPlayingSource {
    /** Hop may read other apps' media sessions (Notification access is on). */
    fun hasAccess(): Boolean

    /** The other app playing now (never Hop itself), or null. */
    fun current(): NowPlaying?

    /** Pauses [packageName]'s player, so the song doesn't play twice. */
    fun pause(packageName: String)

    object None : NowPlayingSource {
        override fun hasAccess() = false
        override fun current(): NowPlaying? = null
        override fun pause(packageName: String) = Unit
    }
}
