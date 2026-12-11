package social.hop.media

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap as composeImageBitmap
import java.io.ByteArrayOutputStream

actual typealias Bitmap = android.graphics.Bitmap

actual val Bitmap.width: Int get() = getWidth()
actual val Bitmap.height: Int get() = getHeight()

actual fun Bitmap.asImageBitmap(): ImageBitmap = composeImageBitmap()

actual fun ImageBitmap.asBitmap(): Bitmap = asAndroidBitmap()

actual fun Bitmap.recycle() = recycle()

actual fun Bitmap.encodeForStorage(): ByteArray =
    ByteArrayOutputStream().also { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
