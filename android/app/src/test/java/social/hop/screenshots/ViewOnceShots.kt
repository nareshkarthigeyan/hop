package social.hop.screenshots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.junit.Test
import social.hop.data.model.ChatItem
import social.hop.data.model.Profile
import social.hop.ui.messages.ViewOnceBubble
import social.hop.ui.messages.ViewOnceLook
import social.hop.ui.messages.ViewOncePreview
import social.hop.ui.messages.ViewOnceViewer
import social.hop.ui.theme.HopTheme

/** chat lane (#121): view-once photos: the composer toggle, the card before and after, and the viewer. */
class ViewOnceShots : ScreenshotTest() {
    private val now = System.currentTimeMillis()

    private fun profile(feed: String, name: String, isMe: Boolean) = Profile(
        feed, name.lowercase() + ".k4a3", name, name, null, ByteArray(32) { (it * 7 + name.length).toByte() }, if (isMe) 0 else 1,
        3, 3, 4, isMe = isMe, iFollow = true, followsMe = true, blocked = false,
    )

    private val me = profile("@me.ed25519", "You", true)
    private val maya = profile("@maya.ed25519", "Maya", false)

    private fun item(fromMe: Boolean, ago: Long, text: String = "📷 Photo · view once\nUpdate Hop to open it") =
        ChatItem(id = "m$ago", author = if (fromMe) me else maya, fromMe = fromMe, ts = now - ago, text = text, appCard = 34)

    /** A trail photo: dusk sky, sun, two ridges and a lake. */
    private fun photo(): Bitmap {
        val w = 900
        val h = 1200
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.7f, intArrayOf(0xFF2E3A6B.toInt(), 0xFFE2755A.toInt(), 0xFFF6C27A.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFE3A3.toInt()
        c.drawCircle(w * 0.62f, h * 0.5f, 90f, p)
        fun ridge(y: Float, amp: Float, color: Int) {
            val path = Path().apply {
                moveTo(0f, h.toFloat())
                lineTo(0f, y)
                var x = 0f
                while (x <= w) { lineTo(x, y - amp * kotlin.math.sin(x / 140f).toFloat() - amp * 0.4f * kotlin.math.cos(x / 53f).toFloat()); x += 10f }
                lineTo(w.toFloat(), h.toFloat())
                close()
            }
            p.color = color
            c.drawPath(path, p)
        }
        ridge(h * 0.6f, 60f, 0xFF5B3F5E.toInt())
        ridge(h * 0.7f, 40f, 0xFF2F2A3F.toInt())
        p.shader = LinearGradient(0f, h * 0.78f, 0f, h.toFloat(), intArrayOf(0xFF3B4C7A.toInt(), 0xFF1C2238.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.78f, w.toFloat(), h.toFloat(), p)
        return b
    }

    @Composable
    private fun Thread(content: @Composable () -> Unit) {
        Column(
            Modifier.fillMaxSize().background(HopTheme.colors.background).padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { content() }
    }

    @Composable
    private fun Said(text: String, mine: Boolean) {
        val c = HopTheme.colors
        Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
            Text(
                text,
                style = HopTheme.type.body,
                color = if (mine) c.background else c.text,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(if (mine) c.text else c.raised).padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }

    @Composable
    private fun Card(i: ChatItem, look: ViewOnceLook, openers: List<String> = emptyList(), total: Int = 1, captured: List<String> = emptyList()) {
        Box(Modifier.fillMaxWidth(), contentAlignment = if (i.fromMe) Alignment.CenterEnd else Alignment.CenterStart) {
            ViewOnceBubble(i, look, openers, total, captured) {}
        }
    }

    @Test fun composerToggle() = shots("121-composer-toggle") {
        val c = HopTheme.colors
        val pic = photo()
        Box(Modifier.fillMaxSize().background(c.scrim)) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(c.background)
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) { ViewOncePreview(pic, {}) }
        }
    }

    @Test fun bubbles() = shots("121-view-once-bubble") {
        Thread {
            Said("How was the hike?", mine = true)
            Said("Unreal. Don't show anyone 🙈", mine = false)
            Card(item(false, 60_000), ViewOnceLook.Ready)
            Said("Sending you one back", mine = true)
            Card(item(true, 30_000), ViewOnceLook.Sent)
        }
    }

    @Test fun opened() = shots("121-opened") {
        Thread {
            Said("Unreal. Don't show anyone 🙈", mine = false)
            Card(item(false, 60_000), ViewOnceLook.Opened)
            Said("That sunset!! 😍", mine = true)
            Card(item(true, 30_000), ViewOnceLook.SentOpened)
            Card(item(true, 10_000), ViewOnceLook.Sent, openers = listOf("Maya"), total = 3, captured = listOf("Kenji"))
        }
    }

    @Test fun viewer() = shot("121-viewer", dark = true) {
        ViewOnceViewer(photo(), "Maya", null) {}
    }
}
