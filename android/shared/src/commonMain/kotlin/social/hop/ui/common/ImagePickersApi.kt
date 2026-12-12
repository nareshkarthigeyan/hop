package social.hop.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import social.hop.media.Bitmap

/**
 * Where pictures come from. The app uses the system Photo Picker and camera; UI
 * tests provide their own source so they never leave the app.
 */
fun interface TestImageSource {
    fun images(count: Int): List<Bitmap>
}

val LocalTestImageSource = staticCompositionLocalOf<TestImageSource?> { null }

/** Launchers for picking from the gallery (up to [max]) and taking a photo. */
class ImagePickers(val pick: (max: Int) -> Unit, val takePhoto: () -> Unit)

/**
 * Remembers the picture pickers (Android: the Photo Picker and camera; desktop: a file
 * dialog). Results arrive decoded, long edge near [maxEdge], on the main thread via [onImages].
 */
@Composable
expect fun rememberImagePickers(
    maxEdge: Int,
    onImages: (List<Bitmap>) -> Unit,
    onError: (String) -> Unit = {},
    /** Given, moving pictures (GIFs, animated WebP) arrive here as their bytes instead of as a still. */
    onAnimated: ((ByteArray) -> Unit)? = null,
): ImagePickers
