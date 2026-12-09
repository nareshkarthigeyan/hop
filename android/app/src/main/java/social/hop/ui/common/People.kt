package social.hop.ui.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.model.Profile

/** What adding [person] as a friend did: accepted their request, or sent one (0.6). */
fun friendToast(person: Profile): String = when {
    person.followsMe -> "You and ${person.name} are friends now"
    person.hop == null -> "Friend request sent. You don't share a friend yet, so send ${person.name} a message too: it carries your request to their phone."
    else -> "Friend request sent to ${person.name}"
}

/** Optimistic Add friend / Accept (follow) and Remove friend / cancel request (unfollow) for any list of people. */
fun CoroutineScope.toggleFollow(
    container: AppContainer,
    person: Profile,
    apply: ((Profile) -> Profile) -> Unit,
) {
    val now = !person.iFollow
    val flip: (Profile) -> Profile = { if (it.feed == person.feed) it.copy(iFollow = now, followersCount = it.followersCount + if (now) 1 else -1) else it }
    apply(flip)
    launch {
        runCatching { if (now) container.backend.follow(person.feed) else container.backend.unfollow(person.feed) }
            .onSuccess { if (now) container.toast(friendToast(person)) }
            .onFailure { e ->
                apply { if (it.feed == person.feed) it.copy(iFollow = !now, followersCount = it.followersCount + if (now) -1 else 1) else it }
                container.toast(e.friendly())
            }
    }
}
