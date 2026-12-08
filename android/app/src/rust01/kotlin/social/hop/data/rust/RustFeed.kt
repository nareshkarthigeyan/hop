package social.hop.data.rust

import social.hop.data.model.HopException
import social.hop.data.model.Post
import uniffi.hop.HopNode

/** Bindings older than 0.4: polls report that the core is too old. The real mapping is in src/rust02. */
internal object RustFeed {
    fun postPoll(n: HopNode, question: String, options: List<String>, durationSecs: Int): Post =
        throw HopException.Unavailable("Polls need Hop core 0.4.")

    fun votePoll(n: HopNode, postId: String, choice: Int): Post =
        throw HopException.Unavailable("Polls need Hop core 0.4.")
}
