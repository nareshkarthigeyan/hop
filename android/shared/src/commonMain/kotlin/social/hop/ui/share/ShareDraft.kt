package social.hop.ui.share

import social.hop.media.Bitmap
import social.hop.media.asImageBitmap
import social.hop.media.height
import social.hop.media.recycle
import social.hop.media.width
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import social.hop.AppContainer
import social.hop.data.model.Limits
import social.hop.media.ImageCodec

/** The composer's side of "Share to Hop → New post". */
object ShareDraft {
    /**
     * Fills a new post with each share handed to the composer (also one that
     * arrives while the composer is already open): the text at once, the
     * pictures as soon as they are decoded.
     */
    fun applyTo(container: AppContainer, scope: CoroutineScope, onText: (String) -> Unit, onImages: (List<Bitmap>) -> Unit) {
        scope.launch {
            container.shareDraft.filterNotNull().collect { draft ->
                container.shareDraft.value = null
                if (draft.text.isNotEmpty()) onText(draft.text)
                val context = container.context ?: return@collect
                if (!draft.hasImages) return@collect
                val decoded = withContext(Dispatchers.IO) {
                    draft.images.mapNotNull { ImageCodec.decodeUri(context, it, Limits.IMAGE_LONG_EDGE * 2) }
                }
                if (decoded.isEmpty()) container.toast("Couldn't open the shared pictures") else onImages(decoded)
            }
        }
    }
}
