package social.hop.ui.mascot

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.security.MessageDigest
import social.hop.ui.avatar.Avatar
import social.hop.ui.avatar.MascotAvatarSpec
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * Debug builds only (Settings > About & support > Mascot gallery): every pose, head
 * counts, accessories and 40 generated avatars, for checking the mascot by eye.
 * The screenshot tests render the same sections (MascotShots).
 */
@Composable
fun MascotGalleryScreen(onBack: () -> Unit) {
    var animate by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().background(HopTheme.colors.background).testTag("mascot-gallery")) {
        HopTopBar("Mascot gallery", onBack = onBack) {
            Text(
                if (animate) "Still" else "Animate",
                style = HopTheme.type.label,
                color = HopTheme.colors.accentText,
                modifier = Modifier.clickable { animate = !animate }.padding(horizontal = Space.page, vertical = Space.s),
            )
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            GalleryHeader("Poses")
            MascotPoseGrid(animate = animate)
            GalleryHeader("Heads")
            MascotCountRow(animate = animate)
            GalleryHeader("Accessories")
            MascotAccessoryRow()
            GalleryHeader("Default avatars")
            MascotAvatarGrid()
            GalleryHeader("Avatar sizes: 24, 32, 48, 64 dp")
            MascotAvatarSizes()
            Spacer(Modifier.height(Space.xxl))
        }
    }
}

@Composable
private fun GalleryHeader(text: String) {
    Text(
        text,
        style = HopTheme.type.label,
        color = HopTheme.colors.secondary,
        modifier = Modifier.padding(start = Space.page, end = Space.page, top = Space.xl, bottom = Space.s),
    )
}

/** Every pose in a two-column grid, each in its own card with its name. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MascotPoseGrid(modifier: Modifier = Modifier, animate: Boolean = false, cell: Dp = 176.dp) {
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        for (pose in MascotPose.entries) {
            val count = when (pose) {
                MascotPose.Lonely -> 1
                MascotPose.Waving, MascotPose.Celebrating -> 3
                else -> 2
            }
            GalleryCard(pose.title, cell) {
                Mascot(pose, width = cell - 16.dp, height = (cell - 16.dp) * 0.72f, count = count, animate = animate)
            }
        }
    }
}

/** One to ten friends, two-tone and in avatar colours. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MascotCountRow(modifier: Modifier = Modifier, animate: Boolean = false, counts: List<Int> = listOf(1, 2, 3, 5, 7, 10), avatarColours: Boolean = true) {
    Column(modifier.fillMaxWidth().padding(horizontal = Space.page), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        for (n in counts) {
            GalleryCard(if (n > MascotLimits.MAX_HEADS) "$n (7 and '+${n - MascotLimits.MAX_HEADS}')" else "$n", null) {
                Mascot(MascotPose.Headphones, width = 320.dp, height = 120.dp, count = n, animate = animate)
            }
        }
        if (!avatarColours) return@Column
        val colors = MascotAvatarSpec.PAIRS.map { it.head }
        GalleryCard("Per-head colours", null) {
            Mascot(MascotPose.Friends, width = 320.dp, height = 120.dp, count = 5, colors = listOf(colors[0], colors[7], colors[2], colors[14], colors[10]), animate = animate)
        }
    }
}

/** Each accessory on one avatar-coloured head. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MascotAccessoryRow(modifier: Modifier = Modifier) {
    val pairs = MascotAvatarSpec.PAIRS
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        MascotAccessory.entries.forEachIndexed { i, accessory ->
            val pair = pairs[(i * 5 + 3) % pairs.size]
            GalleryCard(accessory.name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " "), 84.dp) {
                Box(Modifier.width(68.dp).height(68.dp).background(androidx.compose.ui.graphics.Color(pair.background), RoundedCornerShape(30))) {
                    androidx.compose.foundation.Canvas(Modifier.width(68.dp).height(68.dp)) {
                        val s = size.minDimension
                        drawMascotHead(
                            androidx.compose.ui.geometry.Offset(s / 2, s * 0.58f), s * 0.3f,
                            MascotHead(pair.head, faceFor(pair.head), accessory = accessory, accessoryColor = pair.accessory),
                        )
                    }
                }
            }
        }
    }
}

/** [count] generated avatars from fixed seeds. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MascotAvatarGrid(modifier: Modifier = Modifier, count: Int = 40, size: Dp = 64.dp) {
    FlowRow(
        modifier.fillMaxWidth().padding(horizontal = Space.page),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        for (i in 0 until count) Avatar(gallerySeed(i), size)
    }
}

/** The same eight people at list, chip and header sizes: faces simplify below 32 dp. */
@Composable
fun MascotAvatarSizes(modifier: Modifier = Modifier) {
    Column(modifier.padding(horizontal = Space.page), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        for (size in listOf(24.dp, 32.dp, 48.dp, 64.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                for (i in 0 until if (size > 48.dp) 5 else 8) Avatar(gallerySeed(i), size)
            }
        }
    }
}

@Composable
private fun GalleryCard(title: String, width: Dp?, content: @Composable () -> Unit) {
    val c = HopTheme.colors
    Column(
        (if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
            .border(1.dp, c.hairline, RoundedCornerShape(16.dp))
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        content()
        Text(title, style = HopTheme.type.caption, color = c.secondary, maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A fixed, made-up `avatar_seed` for gallery person [i]: SHA-256 of "hop-gallery-i". */
fun gallerySeed(i: Int): ByteArray = MessageDigest.getInstance("SHA-256").digest("hop-gallery-$i".toByteArray())
