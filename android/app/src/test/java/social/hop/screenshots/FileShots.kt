package social.hop.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.robolectric.annotation.Config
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
import social.hop.ui.files.GroupEntry
import social.hop.ui.files.GroupedFilesCard
import social.hop.ui.theme.HopTheme

/** money lane (#94): direct file transfer, rendered without an emulator. */
class FileShots : ScreenshotTest() {
    private val maya = TestData.person("maya", "Maya")
    private val t0 = 1_765_400_000_000L
    private val day = 86_400_000L
    private fun id(n: Int) = n.toString().padStart(64, '0')

    private val video = FileOfferCard(id(1), "Goa sunset.mp4", 734_003_200, "video/mp4", maya.feed, null)
    private val pdf = FileOfferCard(id(2), "Tickets - Mumbai to Goa, return, all four of us.pdf", 412_160, "application/pdf", "me", null)
    private val apk = FileOfferCard(id(3), "cool-game-mod.apk", 68_234_496, "application/vnd.android.package-archive", maya.feed, null)
    private val fake = FileOfferCard(id(4), "beach.jpg", 3_145_728, "image/jpeg", maya.feed, null)
    private val photos = FileOfferCard(id(5), "Trip photos.zip", 1_288_490_188, "application/zip", "me", "accept")
    private val beach = FileOfferCard(id(6), "IMG_2041.jpg", 4_404_019, "image/jpeg", maya.feed, "done")
    private val sheet = FileOfferCard(id(7), "Trip budget.xlsx", 88_320, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", maya.feed, null)
    private val song = FileOfferCard(id(8), "our song (live).mp3", 9_120_000, "audio/mpeg", maya.feed, null)

    private fun moving(o: FileOfferCard, incoming: Boolean, done: Long, bps: Long, direct: Boolean?, state: FileState = if (incoming) FileState.Receiving else FileState.Sending) =
        FileTransfer(o.id, maya.feed, "c" + o.id.takeLast(2), incoming, o.name, o.size, o.mime, done, bps, state, direct)

    /** A stand-in photo: a sunset gradient. */
    private fun sunset(): ImageBitmap {
        val w = 320
        val h = 200
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0xFF2B4C7E.toInt(), 0xFFE98A5B.toInt(), 0xFFF6C177.toInt()), null, android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        canvas.drawCircle(w * 0.62f, h * 0.62f, 26f, android.graphics.Paint().apply { color = 0xFFFFE6A8.toInt() })
        canvas.drawRect(0f, h * 0.72f, w.toFloat(), h.toFloat(), android.graphics.Paint().apply { color = 0xFF1F3550.toInt() })
        return bmp.asImageBitmap()
    }

    @Composable
    private fun Right(content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) { content() }

    @Test
    fun cards() = shots("files-cards") {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FileCardBody(video, null, mine = false)
            Right { FileCardBody(photos, moving(photos, false, 457_179_136, 3_460_000, direct = true), mine = true) }
            FileCardBody(video, moving(video, true, 220_200_960, 1_240_000, direct = false), mine = false, thumb = sunset())
            FileCardBody(sheet, moving(sheet, true, 30_000, 0, direct = null, state = FileState.Paused), mine = false)
            Right { FileCardBody(pdf.copy(answer = "done"), null, mine = true) }
            FileCardBody(beach, moving(beach, true, beach.size, 0, null, FileState.Done), mine = false, thumb = sunset())
            FileCardBody(apk.copy(answer = "decline"), null, mine = false)
        }
    }

    @Test
    fun groupedCards() = shots("files-cards-grouped") {
        val entries = listOf(
            GroupEntry("c06", beach, moving(beach, true, beach.size, 0, null, FileState.Done)),
            GroupEntry("c01", video, moving(video, true, 300_000_000, 2_900_000, direct = true)),
            GroupEntry("c08", song, null),
        )
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GroupedFilesCard(entries, mine = false)
            GroupedFilesCard(entries, mine = false, expandedAtFirst = true)
            Right {
                GroupedFilesCard(
                    listOf(GroupEntry("c02", pdf, null), GroupEntry("c07", sheet.copy(sender = "me"), null), GroupEntry("c05", photos.copy(answer = null), null)),
                    mine = true,
                )
            }
        }
    }

    private val avatar: @Composable () -> Unit = { Avatar(maya, 40.dp) }

    @Test
    fun acceptNormal() = shots("files-accept") {
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(
                video, "Maya", avatar, FileTypes.verdict(video.name, byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray()),
                metered = false, folder = "Downloads/Hop", busy = false, {}, {}, {}, {},
            )
        }
    }

    @Test
    fun acceptRiskyOnMobileData() = shots("files-accept-risky") {
        val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + "AndroidManifest.xml".toByteArray()
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(apk, "Maya", avatar, FileTypes.verdict(apk.name, head), metered = true, folder = "Downloads/Hop", busy = false, {}, {}, {}, {})
        }
    }

    @Test
    fun acceptMismatch() = shots("files-accept-mismatch") {
        val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + "AndroidManifest.xml".toByteArray()
        Column(Modifier.fillMaxWidth().background(HopTheme.colors.surface).padding(16.dp)) {
            FileAcceptBody(fake, "Maya", avatar, FileTypes.verdict(fake.name, head), metered = false, folder = "Hop files", busy = false, {}, {}, {}, {})
        }
    }

    private fun rows() = listOf(
        FileRow("c01", video, false, moving(video, true, 220_200_960, 3_460_000, direct = true), t0),
        FileRow("c05", photos, true, moving(photos, false, 600_000_000, 0, null, FileState.Paused), t0 - 60_000),
        FileRow("c03", apk, false, null, t0 - 120_000),
        FileRow("c06", beach, false, moving(beach, true, beach.size, 0, null, FileState.Done), t0 - 3_600_000),
        FileRow("c02", pdf.copy(answer = "done"), true, moving(pdf, false, pdf.size, 0, null, FileState.Done), t0 - day),
        FileRow("c07", sheet.copy(answer = "decline"), false, null, t0 - 3 * day),
    )

    @Composable
    private fun Screen(rows: List<FileRow>) = Column {
        HopTopBar("Files", onBack = {})
        Column(Modifier.verticalScroll(rememberScrollState())) {
            FilesContent(
                "Maya", rows, canSend = true, onPick = {}, onReview = {}, onAction = { _, _ -> }, now = t0 + 60_000,
                thumbs = { t -> if (t?.mime?.startsWith("image/") == true && t.state == FileState.Done) sunset() else null },
            )
        }
    }

    @Test
    fun filesScreen() = shots("files-screen") { Screen(rows()) }

    @Test
    fun filesScreenEmpty() = shots("files-screen-empty") { Screen(emptyList()) }

    /** The screen, a few cards and the prompt on a small phone (320 dp wide). */
    @Test
    @Config(qualifiers = "w320dp-h640dp-port-xhdpi")
    fun smallPhone() {
        shot("files-small-screen", frame = Frame.Component) { Box(Modifier.size(320.dp, 640.dp)) { Screen(rows()) } }
        shot("files-small-cards", frame = Frame.Component) {
            Column(Modifier.size(320.dp, 640.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FileCardBody(video, null, mine = false)
                Right { FileCardBody(photos, moving(photos, false, 457_179_136, 3_460_000, direct = true), mine = true) }
                GroupedFilesCard(listOf(GroupEntry("c06", beach, null), GroupEntry("c01", video, null), GroupEntry("c08", song, null)), mine = false)
            }
        }
        shot("files-small-accept", frame = Frame.Component) {
            val head = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(26) + "AndroidManifest.xml".toByteArray()
            Column(Modifier.size(320.dp, 640.dp).background(HopTheme.colors.surface).padding(16.dp)) {
                FileAcceptBody(apk, "Maya", avatar, FileTypes.verdict(apk.name, head), metered = true, folder = "Downloads/Hop", busy = false, {}, {}, {}, {})
            }
        }
    }
}
