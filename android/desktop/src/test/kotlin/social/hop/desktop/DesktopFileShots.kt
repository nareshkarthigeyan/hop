package social.hop.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Assume.assumeTrue
import org.junit.Test
import social.hop.data.FileOfferCard
import social.hop.data.FileState
import social.hop.data.FileTransfer
import social.hop.data.FileTypes
import social.hop.ui.TestData
import social.hop.ui.avatar.Avatar
import social.hop.ui.components.HopTopBar
import social.hop.ui.files.FileAcceptBody
import social.hop.ui.files.FileCardBody
import social.hop.ui.files.FileRow
import social.hop.ui.files.FilesContent
import social.hop.ui.theme.HopTheme

/** Direct file transfer on the desktop: the phone's FileShots data, rendered headless. */
class DesktopFileShots {
    private val run = System.getProperty("hop.shots.run") == "true"
    private val maya = TestData.person("maya", "Maya")
    private val t0 = 1_765_400_000_000L
    private val day = 86_400_000L
    private fun id(n: Int) = n.toString().padStart(64, '0')

    private val video = FileOfferCard(id(1), "Goa sunset.mp4", 734_003_200, "video/mp4", maya.feed, null)
    private val pdf = FileOfferCard(id(2), "Tickets - Mumbai to Goa, return, all four of us.pdf", 412_160, "application/pdf", "me", null)
    private val apk = FileOfferCard(id(3), "cool-game-mod.apk", 68_234_496, "application/vnd.android.package-archive", maya.feed, null)
    private val photos = FileOfferCard(id(5), "Trip photos.zip", 1_288_490_188, "application/zip", "me", "accept")
    private val sheet = FileOfferCard(id(7), "Trip budget.xlsx", 88_320, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", maya.feed, null)

    private fun moving(o: FileOfferCard, incoming: Boolean, done: Long, bps: Long, direct: Boolean?, state: FileState = if (incoming) FileState.Receiving else FileState.Sending) =
        FileTransfer(o.id, maya.feed, "c" + o.id.takeLast(2), incoming, o.name, o.size, o.mime, done, bps, state, direct)

    private fun both(name: String, w: Int = 600, h: Int = 760, content: @Composable () -> Unit) {
        assumeTrue("set -Phop.shotsRun=true to render", run)
        for (dark in listOf(false, true)) {
            Headless.shot("desktop-$name-${if (dark) "dark" else "light"}", w, h, settleMs = 600) {
                androidx.compose.runtime.CompositionLocalProvider(social.hop.platform.LocalPlatformContext provides social.hop.platform.DesktopContext(java.nio.file.Files.createTempDirectory("hop-shot").toFile())) {
                HopTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(HopTheme.colors.background), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 600.dp)) { content() }
                    }
                }
                }
            }
        }
    }

    @Composable
    private fun Right(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) { content() }

    @Test
    fun cards() = both("files-cards") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FileCardBody(video, null, mine = false)
            Right { FileCardBody(photos, moving(photos, false, 457_179_136, 3_460_000, direct = true), mine = true) }
            FileCardBody(sheet, moving(sheet, true, 30_000, 0, direct = null, state = FileState.Paused), mine = false)
            Right { FileCardBody(pdf.copy(answer = "done"), null, mine = true) }
            FileCardBody(apk.copy(answer = "decline"), null, mine = false)
        }
    }

    @Test
    fun accept() = both("files-accept", h = 640) {
        val head = byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray()
        Column(Modifier.padding(top = 16.dp)) {
            FileAcceptBody(video, "Maya", { Avatar(maya, 40.dp) }, FileTypes.verdict(video.name, head), metered = false, folder = "Downloads/Hop", busy = false, {}, {}, {}, {})
        }
    }

    @Test
    fun screen() = both("files-screen") {
        val rows = listOf(
            FileRow("c01", video, false, moving(video, true, 220_200_960, 3_460_000, direct = true), t0),
            FileRow("c05", photos, true, moving(photos, false, 600_000_000, 0, null, FileState.Paused), t0 - 60_000),
            FileRow("c03", apk, false, null, t0 - 120_000),
            FileRow("c02", pdf.copy(answer = "done"), true, moving(pdf, false, pdf.size, 0, null, FileState.Done), t0 - day),
        )
        Column {
            HopTopBar("Files", onBack = {})
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FilesContent("Maya", rows, canSend = true, onPick = {}, onReview = {}, onAction = { _, _ -> }, now = t0 + 60_000, thumbs = { null })
            }
        }
    }
}
