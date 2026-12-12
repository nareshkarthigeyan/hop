package social.hop.platform

/** The app's window (set by the desktop app): what the Jam's video is laid into. */
object DesktopWindow {
    @Volatile var current: javax.swing.JFrame? = null
}
