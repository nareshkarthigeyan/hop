package social.hop.ui.home

/** What the empty Friends feed offers to do. */
enum class EmptyAction(val label: String) { FindPeople("Find people"), Post("Write a post") }

data class EmptyCopy(val title: String, val body: String, val action: EmptyAction?)

/**
 * Why Home's Friends feed is empty, in words. An empty feed after you've added people isn't broken:
 * posts travel phone to phone, so theirs arrive once the phones have met. Saying "add a few
 * friends" to someone who just did reads as a bug.
 */
object HomeEmpty {
    /**
     * [following] is how many people I've added (friends and requests I sent), null until known;
     * [reach] is the banner's reason nothing may be arriving.
     */
    fun friends(following: Int?, reach: Reach?): EmptyCopy = when {
        following == null || following <= 0 -> EmptyCopy(
            title = "Quiet in here",
            body = "Add a few friends and their posts will arrive here, carried phone to phone.",
            action = EmptyAction.FindPeople,
        )
        reach == Reach.Offline -> EmptyCopy(
            title = "Waiting for posts",
            body = "You've added ${people(following)}. Their posts come straight from their phones, " +
                "so they'll show up here once you're back online.",
            action = null,
        )
        else -> EmptyCopy(
            title = "Waiting for posts",
            body = "You've added ${people(following)}. Their posts come straight from their phones, " +
                "so they show up here once your phones have connected. That can take a few minutes, " +
                "or longer when their phone is asleep or offline.",
            action = EmptyAction.Post,
        )
    }

    fun people(n: Int): String = if (n == 1) "1 person" else "$n people"
}
