package social.hop.ui.settings

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import social.hop.media.CropFrame
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * Square crop for a profile photo: drag to move, pinch to zoom. The circle shows
 * how it reads as an avatar; the whole square is what's encoded.
 */
@Composable
fun AvatarCrop(
    bitmap: Bitmap,
    working: Boolean,
    onCancel: () -> Unit,
    onUse: (FloatArray) -> Unit,
    caption: String = "Your photo is shrunk to a tiny square so it travels with your profile to every friend.",
) {
    val c = HopTheme.colors
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var current by remember(bitmap) { mutableStateOf<CropFrame?>(null) }
    Column(
        Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("avatar-crop"),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
            Text("Cancel", style = HopTheme.type.callout, color = c.secondary, modifier = Modifier.padding(vertical = 8.dp).then(Modifier.testTag("crop-cancel")).clickableNoRipple(onCancel))
            Text("Move and scale", style = HopTheme.type.headline, color = c.text, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Spacer(Modifier.padding(start = 48.dp))
        }
        Spacer(Modifier.weight(1f))
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Space.page).aspectRatio(1f)) {
            val side = with(LocalDensity.current) { maxWidth.toPx() }
            val frame = current?.takeIf { it.side == side } ?: CropFrame.initial(bitmap.width, bitmap.height, side).also { current = it }
            val scrim = c.background.copy(alpha = 0.72f)
            val ring = c.text.copy(alpha = 0.85f)
            Canvas(
                Modifier
                    .fillMaxSize()
                    .testTag("crop-viewport")
                    .pointerInput(bitmap, side) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            current = (current ?: frame).transform(pan.x, pan.y, zoom, centroid.x, centroid.y)
                        }
                    },
            ) {
                drawImage(
                    image,
                    dstOffset = IntOffset(frame.x.toInt(), frame.y.toInt()),
                    dstSize = IntSize((bitmap.width * frame.scale).toInt(), (bitmap.height * frame.scale).toInt()),
                )
                val circle = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset.Zero, Size(size.width, size.height))) }
                clipPath(circle, ClipOp.Difference) { drawRect(scrim) }
                drawCircle(ring, radius = size.minDimension / 2 - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                drawRect(Color.Black.copy(alpha = 0.06f), style = Stroke(1.dp.toPx()))
            }
        }
        Text(
            caption,
            style = HopTheme.type.caption,
            color = c.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = Space.l),
        )
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().padding(Space.page), horizontalArrangement = Arrangement.End) {
            PillButton(
                if (working) "Saving…" else "Use photo",
                { current?.let { onUse(it.cropRect()) } },
                enabled = !working,
                style = ButtonStyle.Ink,
                modifier = Modifier.testTag("crop-use"),
            )
        }
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(Modifier.clickable(onClick = onClick))
