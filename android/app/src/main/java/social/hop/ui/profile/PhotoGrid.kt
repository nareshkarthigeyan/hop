package social.hop.ui.profile

import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import social.hop.ui.components.HeartBurst
import social.hop.ui.components.ImageTile
import social.hop.ui.theme.HopTheme
import social.hop.util.rememberHaptics

/** A photo [feed] shared with the photo flow themselves, not deleted. Only these go in albums. */
internal fun Post.isPhotoOf(feed: String): Boolean =
    isPhoto && hasImagesOf(feed)

/** Any post of [feed]'s own (not a repost, not deleted) that carries images. */
internal fun Post.hasImagesOf(feed: String): Boolean =
    repostedBy == null && author.feed == feed && !deleted && images.isNotEmpty()

/**
 * A post that belongs in [feed]'s Media tab (All and the album pages): all of their media, as in 0.7 (#40, #117).
 * What they shared with the media flow, photos shared quietly (quiet keeps them out of feeds, not off the profile),
 * and the pictures of their text posts. Not reposts, not deleted posts.
 */
internal fun Post.isMediaOf(feed: String): Boolean =
    hasImagesOf(feed)

/**
 * What the Posts tab lists: everything but what was shared with the media flow. Text posts (with or without
 * pictures, which show in Media too) and photos shared quietly.
 */
internal fun Post.isProfilePost(): Boolean = !isPhoto || isQuiet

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

/** One page of [feed]'s Media tab ([isMediaOf]), newest first. */
internal suspend fun loadMediaPage(
    feed: String,
    limit: Int,
    beforeTs: Long?,
    fetch: suspend (limit: Int, beforeTs: Long?) -> List<Post>,
): List<Post> = loadFiltered(limit, beforeTs, fetch) { it.isMediaOf(feed) }

/**
 * One page of my archive: anything with images I archived, a text post with pictures as well, so whatever was
 * archived before Media held only media can still be put back.
 */
internal suspend fun loadArchivePage(
    feed: String,
    limit: Int,
    beforeTs: Long?,
    fetch: suspend (limit: Int, beforeTs: Long?) -> List<Post>,
): List<Post> = loadFiltered(limit, beforeTs, fetch) { it.hasImagesOf(feed) }

/** One row of the grid in the chosen [style]. A short last row keeps its tiles the same size as the full ones. */
@Composable
fun PhotoGridRow(
    posts: List<Post>,
    style: PhotoGridStyle,
    onOpen: (Post) -> Unit,
    onManage: ((Post) -> Unit)? = null,
    onLike: ((Post) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(start = GRID_GAP, end = GRID_GAP, bottom = GRID_GAP), horizontalArrangement = Arrangement.spacedBy(GRID_GAP)) {
        val fixed = style.ratio
        if (fixed != null) {
            for (i in 0 until style.columns) {
                val post = posts.getOrNull(i)
                if (post == null) Spacer(Modifier.weight(1f)) else PhotoTile(post, Modifier.weight(1f), fixed, onOpen, onManage, onLike)
            }
        } else {
            // Original: every tile as wide as its photo is, so the row has one height and nothing is cropped.
            val aspects = posts.map { p -> p.images.firstOrNull()?.let { GridRows.aspect(it.width, it.height) } ?: 1f }
            val (weights, spare) = GridRows.weights(aspects, style.columns)
            posts.forEachIndexed { i, post -> PhotoTile(post, Modifier.weight(weights[i]), weights[i], onOpen, onManage, onLike) }
            if (spare > 0f) Spacer(Modifier.weight(spare))
        }
    }
}

private val GRID_GAP = 2.dp

/**
 * A tap opens the post (caption, likes, comments) once its photo is here, or fetches it first (with progress) when it
 * isn't; a double tap likes it; a long press, on your own photos, opens the manage sheet.
 */
@Composable
private fun PhotoTile(post: Post, modifier: Modifier, ratio: Float, onOpen: (Post) -> Unit, onManage: ((Post) -> Unit)?, onLike: ((Post) -> Unit)?) {
    val first = post.images.firstOrNull() ?: return
    var hearts by remember(post.id) { mutableIntStateOf(0) }
    val haptics = rememberHaptics()
    Box(
        modifier
            .aspectRatio(ratio)
            .semantics { contentDescription = "Media post" }
            .testTag("photo-${post.id}"),
    ) {
        ImageTile(
            first, Modifier.matchParentSize(), 0, protect = post.isPhoto,
            onDoubleTap = onLike?.let { like ->
                {
                    if (!post.likedByMe) like(post)
                    haptics.tick()
                    hearts++
                }
            },
            onLongPress = onManage?.let { m -> { haptics.longPress(); m(post) } },
        ) { onOpen(post) }
        if (post.images.size > 1) {
            Text(
                "1/${post.images.size}",
                style = HopTheme.type.caption.copy(fontFeatureSettings = "tnum"),
                color = HopTheme.colors.onStage,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(HopTheme.colors.mediaScrim, CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        HeartBurst(hearts, Modifier.align(Alignment.Center), size = 56.dp)
    }
}
