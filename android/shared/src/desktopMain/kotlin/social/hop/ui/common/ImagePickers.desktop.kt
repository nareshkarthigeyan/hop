package social.hop.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.media.Bitmap
import social.hop.media.ImageCodec
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Pictures from a file dialog. The desktop has no camera step: photos are taken on the phone. */
@Composable
actual fun rememberImagePickers(
    maxEdge: Int,
    onImages: (List<Bitmap>) -> Unit,
    onError: (String) -> Unit,
    onAnimated: ((ByteArray) -> Unit)?,
): ImagePickers {
    val test = LocalTestImageSource.current
    val scope = rememberCoroutineScope()
    return remember(test) {
        if (test != null) {
            ImagePickers(pick = { n -> onImages(test.images(n)) }, takePhoto = { onImages(test.images(1)) })
        } else {
            ImagePickers(
                pick = { max ->
                    val files = chooseImages(max)
                    if (files.isNotEmpty()) scope.launch {
                        val moving = ArrayList<ByteArray>()
                        val stills = withContext(Dispatchers.IO) {
                            files.mapNotNull { f ->
                                val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@mapNotNull null
                                if (onAnimated != null && isAnimatedWebp(bytes)) {
                                    moving += bytes
                                    null
                                } else {
                                    ImageCodec.decodeBytes(bytes, maxEdge)
                                }
                            }
                        }
                        moving.forEach { onAnimated?.invoke(it) }
                        if (stills.isNotEmpty()) onImages(stills) else if (moving.isEmpty()) onError("Couldn't open that image")
                    }
                },
                takePhoto = { onError("Take photos with your phone, or pick one from this computer.") },
            )
        }
    }
}

/** An animated WebP is sent as it is; GIFs go as stills on the desktop for now. */
private fun isAnimatedWebp(b: ByteArray): Boolean =
    b.size >= 21 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" &&
        String(b, 12, 4, Charsets.ISO_8859_1) == "VP8X" && (b[20].toInt() and 0x02) != 0

/** The system file dialog, pictures only, up to [max] files. */
fun chooseImages(max: Int): List<File> {
    val dialog = FileDialog(null as Frame?, "Choose pictures", FileDialog.LOAD)
    dialog.isMultipleMode = max > 1
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp") }
    dialog.isVisible = true
    return dialog.files.orEmpty().take(max.coerceAtLeast(1))
}
