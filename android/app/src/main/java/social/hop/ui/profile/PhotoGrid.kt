package social.hop.ui.profile

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import social.hop.data.GridRows
import social.hop.data.PhotoGridStyle
import social.hop.data.model.Post
import social.hop.ui.common.loadFiltered
import social.hop.ui.components.ImageTile
import social.hop.ui.theme.HopTheme

/** A post that belongs in [feed]'s photo grid: a photo they shared themselves, not deleted. Images attached to a text post don't count. */
internal fun Post.isPhotoOf(feed: String): Boolean =
    isPhoto && repostedBy == null && author.feed == feed && !deleted && images.isNotEmpty()

/**
 * One page of [feed]'s photo posts, newest first, built on the ordinary "posts by"
 * timeline (which also carries reposts and text-only posts).
 */
internal suspend fun loadPhotoPage(
    feed: String,
    limit: Int,
    beforeTs: Long?,
    fetch: suspend (limit: Int, beforeTs: Long?) -> List<Post>,
): List<Post> = loadFiltered(limit, beforeTs, fetch) { it.isPhotoOf(feed) }

/** One row of the grid in the chosen [style]. A short last row keeps its tiles the same size as the full ones. */
@Composable
fun PhotoGridRow(posts: List<Post>, style: PhotoGridStyle, onOpen: (Post) -> Unit, onManage: ((Post) -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val fixed = style.ratio
        if (fixed != null) {
            for (i in 0 until style.columns) {
                val post = posts.getOrNull(i)
                if (post == null) Spacer(Modifier.weight(1f)) else PhotoTile(post, Modifier.weight(1f), fixed, onOpen, onManage)
            }
        } else {
            // Original: every tile as wide as its photo is, so the row has one height and nothing is cropped.
            val aspects = posts.map { p -> p.images.firstOrNull()?.let { GridRows.aspect(it.width, it.height) } ?: 1f }
            val (weights, spare) = GridRows.weights(aspects, style.columns)
            posts.forEachIndexed { i, post -> PhotoTile(post, Modifier.weight(weights[i]), weights[i], onOpen, onManage) }
            if (spare > 0f) Spacer(Modifier.weight(spare))
        }
    }
}

/** A tap opens the post (caption, likes, comments); a long press, on your own photos, opens the manage sheet. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoTile(post: Post, modifier: Modifier, ratio: Float, onOpen: (Post) -> Unit, onManage: ((Post) -> Unit)?) {
    val first = post.images.firstOrNull() ?: return
    Box(modifier.aspectRatio(ratio)) {
        ImageTile(first, Modifier.matchParentSize(), 0, protect = true) { onOpen(post) }
        // Sits above the tile so the whole square is one target, whether or not the photo has arrived.
        Box(
            Modifier
                .matchParentSize()
                .combinedClickable(onLongClick = onManage?.let { m -> { m(post) } }, onClick = { onOpen(post) })
                .semantics { contentDescription = "Photo post" }
                .testTag("photo-${post.id}"),
        )
        if (post.images.size > 1) {
            Text(
                "1/${post.images.size}",
                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(Color(0x99111214), CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}
