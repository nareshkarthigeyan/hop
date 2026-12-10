package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.data.FileOfferCard
import social.hop.data.FileState
import social.hop.data.FileTransfer
import social.hop.data.FileTypes
import social.hop.ui.TestData
import social.hop.ui.components.HopTopBar
import social.hop.ui.files.FileAcceptBody
import social.hop.ui.files.FileCardBody
import social.hop.ui.files.FileRow
import social.hop.ui.files.FilesContent
import social.hop.ui.theme.HopTheme

/** money lane (#94): direct file transfer, rendered without an emulator. */
class FileShots : ScreenshotTest() {
    private val maya = TestData.person("maya", "Maya")
    private val t0 = 1_765_400_000_000L
    private fun id(n: Int) = n.toString().padStart(64, '0')

    private val video = FileOfferCard(id(1), "Goa sunset.mp4", 734_003_200, "video/mp4", maya.feed, null)
    private val pdf = FileOfferCard(id(2), "Tickets - Mumbai to Goa.pdf", 412_160, "application/pdf", "me", null)
    private val apk = FileOfferCard(id(3), "cool-game-mod.apk", 68_234_496, "application/vnd.android.package-archive", maya.feed, null)
    private val fake = FileOfferCard(id(4), "beach.jpg", 3_145_728, "image/jpeg", maya.feed, null)
    private val photos = FileOfferCard(id(5), "Trip photos.zip", 1_288_490_188, "application/zip", "me", "accept")

    private fun moving(o: FileOfferCard, incoming: Boolean, done: Long, bps: Long, direct: Boolean?, state: FileState = if (incoming) FileState.Receiving else FileState.Sending) =
        FileTransfer(o.id, maya.feed, "c" + o.id.takeLast(2), incoming, o.name, o.size, o.mime, done, bps, state, direct)

    @Test
    fun cards() = shots("files-cards") {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FileCardBody(video, null, mine = false, risky = false) {}
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                FileCardBody(photos, moving(photos, false, 457_179_136, 3_460_000, direct = true), mine = true, risky = true) {}
            }
            FileCardBody(video, moving(video, true, 220_200_960, 1_240_000, direct = false), mine = false, risky = false) {}
            FileCardBody(video, moving(video, true, 220_200_960, 0, direct = null, state = FileState.Paused), mine = false, risky = false) {}
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                FileCardBody(pdf.copy(answer = "done"), null, mine = true, risky = false) {}
            }
            FileCardBody(apk.copy(answer = "decline"), null, mine = false, risky = true) {}
        }
    }

    @Test
    fun acceptNormal() = shots("files-accept") {
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(
                video, "Maya", FileTypes.verdict(video.name, byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray()),
                metered = false, folder = "Downloads/Hop", busy = false, {}, {}, {}, {},
            )
        }
    }

    @Test
    fun acceptRiskyOnMobileData() = shots("files-accept-risky") {
        val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + "AndroidManifest.xml".toByteArray()
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(apk, "Maya", FileTypes.verdict(apk.name, head), metered = true, folder = "Downloads/Hop", busy = false, {}, {}, {}, {})
        }
    }

    @Test
    fun acceptMismatch() = shots("files-accept-mismatch") {
        val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + "AndroidManifest.xml".toByteArray()
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(fake, "Maya", FileTypes.verdict(fake.name, head), metered = false, folder = "Hop files", busy = false, {}, {}, {}, {})
        }
    }

    @Test
    fun filesTab() = shots("files-tab") {
        Column {
            HopTopBar("Maya", onBack = {})
            FilesContent(
                listOf(
                    FileRow("c01", video, false, moving(video, true, 220_200_960, 1_240_000, direct = true), t0),
                    FileRow("c05", photos, true, moving(photos, false, 1_288_490_188, 0, null, FileState.Paused).copy(done = 600_000_000), t0 - 1),
                    FileRow("c03", apk, false, null, t0 - 2),
                    FileRow("c02", pdf.copy(answer = "done"), true, moving(pdf, false, pdf.size, 0, null, FileState.Done), t0 - 3),
                ),
                canSend = true, onSend = {}, onReview = {}, onAction = { _, _ -> },
            )
        }
    }

    @Test
    fun filesTabEmpty() = shots("files-tab-empty") {
        Column {
            HopTopBar("Maya", onBack = {})
            FilesContent(emptyList(), canSend = true, onSend = {}, onReview = {}, onAction = { _, _ -> })
        }
    }
}
