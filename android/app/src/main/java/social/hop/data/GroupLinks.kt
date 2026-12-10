package social.hop.data

import java.util.Locale
import social.hop.data.model.Profile

/** profile (#68): where I stand with a group whose link I opened. */
enum class GroupJoinState { None, Requested, Member }

/** profile (#68): a group's invite link, as its admins see it. */
data class GroupInviteLink(
    /** `hopg1.…`; [GroupLinks.link] wraps it for sharing. */
    val code: String,
    /** An admin approves each request; otherwise people join straight away. */
    val approval: Boolean,
    /** Unix ms; 0 = never. */
    val expiresAt: Long,
    /** 0 = no limit. */
    val maxUses: Int,
    val uses: Int,
    /** Still lets people in (not expired, not used up). */
    val open: Boolean,
    val createdBy: Profile,
    val createdAt: Long,
)

/** profile (#68): what the join screen shows for a link, before joining. */
data class GroupLinkPreview(
    val groupId: String,
    /** The group's name and size when the link was made. */
    val name: String,
    val memberCount: Int,
    val approval: Boolean,
    /** The admin who made the link. */
    val admin: Profile,
    val expiresAt: Long,
    val expired: Boolean,
    val state: GroupJoinState,
)

/** profile (#68): someone waiting to join a group I'm an admin of. */
data class GroupJoinRequest(val groupId: String, val from: Profile, val ts: Long)

/** profile (#97): a public group someone around me listed. */
data class PublicGroup(
    val groupId: String,
    val name: String,
    val memberCount: Int,
    /** "Request" (an admin approves) rather than "Join". */
    val approval: Boolean,
    /** The admin who listed it. */
    val listedBy: Profile,
    val listedAt: Long,
    val state: GroupJoinState,
    /** The `hopg1.` code to join with. */
    val code: String,
)

/**
 * profile (#68): group invite links. The core makes `hopg1.<base32>` codes, signed by an admin; shared, they're
 * wrapped as `https://hop.nareshkarthigeyan.com/g#hopg1.…`. The code rides in the fragment, which browsers never send
 * to the site, and the app checks the signature: the link itself grants nothing, an admin (or an admin's phone, for
 * a link without approval) lets people in.
 */
object GroupLinks {
    const val PREFIX = "hopg1."
    private const val MAX_CODE = 2048
    private val CODE = Regex("hopg1\\.[a-z2-7]{20,2000}")

    /** The link to share for [code]. */
    fun link(code: String): String = "${HandleLinks.SITE}/g#$code"

    /** The text sent with the share sheet. */
    fun shareMessage(groupName: String, code: String): String = "Join $groupName on Hop: ${link(code)}"

    /**
     * The `hopg1.` code in [text]: a shared link (`https://hop.nareshkarthigeyan.com/g#hopg1.…`), a bare code, or a
     * message with either in it. Null if there's none. Only https/http links to Hop's site count as links; the code
     * itself is checked by the core when it's opened.
     */
    fun parse(text: String?): String? {
        val s = text?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_CODE + 200 } ?: return null
        val lower = s.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return fromUrl(s)
        // A bare code, or a code (or link) inside a message.
        Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(s)?.let { m -> fromUrl(m.value)?.let { return it } }
        // A bare code stands on its own: never one inside some other address (`evil.com/g#hopg1.…`, `javascript:…`).
        return CODE.findAll(lower).firstOrNull { m ->
            val i = m.range.first
            val end = m.range.last + 1
            (i == 0 || lower[i - 1].isWhitespace()) && (end == lower.length || lower[end].isWhitespace() || lower[end] in ".,!?)")
        }?.value
    }

    private fun fromUrl(url: String): String? {
        val rest = url.substringAfter("://")
        val hash = rest.indexOf('#')
        if (hash < 0) return null
        val beforeHash = rest.substring(0, hash)
        val slash = beforeHash.indexOf('/')
        if (slash < 0) return null
        val host = beforeHash.substring(0, slash).lowercase(Locale.ROOT)
        if (host != HandleLinks.HOST && host != "www.${HandleLinks.HOST}") return null
        val path = beforeHash.substring(slash).removeSuffix("/")
        if (path != "/g") return null
        val code = rest.substring(hash + 1).trim().lowercase(Locale.ROOT)
        return code.takeIf { CODE.matches(it) }
    }
}
