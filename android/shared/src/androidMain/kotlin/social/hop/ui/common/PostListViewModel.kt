package social.hop.ui.common

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.Post

/**
 * Shared behaviour for screens that list posts: optimistic likes and reposts,
 * deletes, and keeping every pager on the screen consistent.
 */
abstract class PostListViewModel(protected val container: AppContainer) : ViewModel() {
    protected val backend get() = container.backend

    /** Every pager whose rows may show a given post. */
    protected abstract fun pagers(): List<PostPager>

    /** Hook for screens that keep posts outside a pager (thread). */
    protected open fun updateLocal(id: String, transform: (Post) -> Post) {
        pagers().forEach { it.update(id, transform) }
    }

    fun toggleLike(post: Post) {
        val liked = !post.likedByMe
        val apply: (Post) -> Post = { it.copy(likedByMe = liked, likeCount = (it.likeCount + if (liked) 1 else -1).coerceAtLeast(0)) }
        updateLocal(post.id, apply)
        viewModelScope.launch {
            runCatching { if (liked) backend.like(post.id) else backend.unlike(post.id) }.onFailure { e ->
                updateLocal(post.id) { it.copy(likedByMe = !liked, likeCount = (it.likeCount + if (liked) -1 else 1).coerceAtLeast(0)) }
                container.toast(e.friendly())
            }
        }
    }

    fun toggleRepost(post: Post) {
        val reposted = !post.repostedByMe
        updateLocal(post.id) { it.copy(repostedByMe = reposted, repostCount = (it.repostCount + if (reposted) 1 else -1).coerceAtLeast(0)) }
        viewModelScope.launch {
            runCatching { backend.repost(post.id) }
                .onSuccess { container.toast(if (reposted) "Reposted to your friends" else "Repost removed") }
                .onFailure { e ->
                    updateLocal(post.id) { it.copy(repostedByMe = !reposted, repostCount = (it.repostCount + if (reposted) -1 else 1).coerceAtLeast(0)) }
                    container.toast(e.friendly())
                }
        }
    }

    open fun delete(post: Post) {
        updateLocal(post.id) { it.copy(text = null, quote = null) }
        viewModelScope.launch {
            runCatching { backend.deletePost(post.id) }
                .onSuccess { container.toast("Deleted. Friends' phones drop the text as they sync.") }
                .onFailure { e -> container.toast(e.friendly()) }
        }
    }
}
