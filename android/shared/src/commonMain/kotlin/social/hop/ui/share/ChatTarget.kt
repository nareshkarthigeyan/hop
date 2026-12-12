package social.hop.ui.share

import social.hop.data.model.Profile

/** Somewhere a shared message can go: a one-to-one chat or a group. */
sealed interface ChatTarget {
    val key: String
    val title: String
    val ts: Long

    data class Direct(val person: Profile, override val ts: Long) : ChatTarget {
        override val key get() = "dm-" + person.feed
        override val title get() = person.name
    }

    data class InGroup(val id: String, val name: String, val members: List<Profile>, override val ts: Long, val group: social.hop.data.model.Group? = null) : ChatTarget {
        override val key get() = "group-$id"
        override val title get() = name
    }
}
