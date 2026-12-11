package social.hop.jam

import social.hop.AppContainer
import social.hop.data.model.Jam
import social.hop.data.model.JamChatLine

/** Headless screenshots of the desktop app (the :desktop tests): Jam state without a network. */
object DesktopPreviews {
    fun jam(container: AppContainer, jam: Jam?, lines: List<JamChatLine> = emptyList()) = container.jam.preview(jam, lines)

    fun engine(status: DesktopJamEngine.Status) = DesktopJamEngine.preview(status)
}
