package social.hop.ui.common

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.media.ImageCodec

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
 * Remembers the Photo Picker and camera launchers. Results arrive decoded, long
 * edge near [maxEdge], on the main thread via [onImages].
 */
@Composable
fun rememberImagePickers(
    maxEdge: Int,
    onImages: (List<Bitmap>) -> Unit,
    onError: (String) -> Unit = {},
    /** Given, moving pictures (GIFs, animated WebP) arrive here as their bytes instead of as a still. */
    onAnimated: ((ByteArray) -> Unit)? = null,
): ImagePickers {
    val test = LocalTestImageSource.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun decode(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val (moving, decoded) = withContext(Dispatchers.IO) {
                val moving = ArrayList<ByteArray>()
                val stills = uris.mapNotNull { uri ->
                    if (onAnimated != null) {
                        val type = context.contentResolver.getType(uri).orEmpty()
                        if (type == "image/gif" || type == "image/webp") {
                            val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                            if (bytes != null && social.hop.media.AnimatedImage.isAnimated(bytes)) {
                                moving += bytes
                                return@mapNotNull null
                            }
                        }
                    }
                    runCatching { ImageCodec.decode(context, uri, maxEdge) }.getOrNull()
                }
                moving to stills
            }
            moving.forEach { onAnimated?.invoke(it) }
            if (decoded.isNotEmpty()) onImages(decoded) else if (moving.isEmpty()) onError("Couldn't open that image")
        }
    }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> decode(listOfNotNull(uri)) }
    val multi = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris -> decode(uris) }
    // The camera writes a full-resolution photo into the app's cache (shared through the FileProvider), not just
    // a thumbnail; it is decoded like a picked photo, then the file is deleted.
    val shot = androidx.compose.runtime.saveable.rememberSaveable { arrayOfNulls<String>(1) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val path = shot[0] ?: return@rememberLauncherForActivityResult
        shot[0] = null
        val file = java.io.File(path)
        if (!ok || !file.exists()) {
            file.delete()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching { ImageCodec.decode(context, Uri.fromFile(file), maxEdge) }.getOrNull().also { file.delete() }
            }
            if (decoded == null) onError("Couldn't open that photo") else onImages(listOf(decoded))
        }
    }
    fun launchCamera() {
        val file = runCatching { CameraFiles.newShot(context) }.getOrNull()
        if (file == null) {
            onError("Couldn't open the camera")
            return
        }
        shot[0] = file.absolutePath
        val uri = androidx.core.content.FileProvider.getUriForFile(context, CameraFiles.authority(context), file)
        runCatching { camera.launch(uri) }.onFailure {
            file.delete()
            shot[0] = null
            onError("No camera app found")
        }
    }
    // The manifest declares CAMERA (for QR scanning), so the camera intent needs the permission granted.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) launchCamera() else onError("Hop needs the camera to take a photo")
    }
    return remember(test) {
        if (test != null) {
            ImagePickers(pick = { n -> onImages(test.images(n)) }, takePhoto = { onImages(test.images(1)) })
        } else {
            ImagePickers(
                pick = { max ->
                    val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (max <= 1) single.launch(request) else multi.launch(request)
                },
                takePhoto = {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        launchCamera()
                    } else {
                        cameraPermission.launch(Manifest.permission.CAMERA)
                    }
                },
            )
        }
    }
}

/** Full-size camera shots: a file per shot under cache/camera, handed to the camera app through the FileProvider. */
internal object CameraFiles {
    fun authority(context: android.content.Context): String = context.packageName + ".files"

    fun newShot(context: android.content.Context): java.io.File {
        val dir = java.io.File(context.cacheDir, "camera").apply { mkdirs() }
        // Shots left behind (the app was killed while the camera was open) go first.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
        return java.io.File.createTempFile("shot-", ".jpg", dir)
    }
}
