package social.hop.ui.profile

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import social.hop.data.model.Profile
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * profile: private profiles (#76). A private profile's media is sealed so only its friends can open it; its posts
 * stay public. These are the rules and words the profile and Edit profile use.
 */
object PrivateProfile {
    /** Whether [p]'s media is closed to me: their profile is private and we aren't friends. */
    fun locked(p: Profile, private: Boolean): Boolean = private && !p.isMe && !(p.iFollow && p.followsMe)

    const val TITLE = "Private profile"
    const val SWITCH_BODY = "Only your friends can see media you share from now on. Your posts stay public."
    const val PUBLIC_TITLE = "Make your profile public?"
    const val PUBLIC_BODY =
        "Media you share from now on can be seen by anyone. What you shared while private stays with your friends."

    /** On my own Media tab while private. */
    const val MINE_NOTE = "Only your friends see media you share"

    fun lockedTitle(p: Profile): String = "${p.name.substringBefore(' ')}'s media is for friends"

    fun lockedBody(p: Profile): String = when {
        p.iFollow -> "Once ${p.name.substringBefore(' ')} accepts your friend request, it shows up here."
        p.followsMe -> "Accept their friend request, and it shows up here."
        else -> "Once you're friends, it shows up here. Posts stay public."
    }

    /** Above a locked profile's grid when some of it (public media from before) still shows. */
    fun partNote(p: Profile): String = "The rest of ${p.name.substringBefore(' ')}'s media is for friends"
}

/** A quiet one-line note with a lock, above a Media grid. */
@Composable
internal fun PrivateNote(text: String, modifier: Modifier = Modifier, inset: androidx.compose.ui.unit.Dp = Space.page) {
    val c = HopTheme.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = inset, vertical = 10.dp).testTag("private-note"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HopIcons.Lock, contentDescription = null, tint = c.secondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = HopTheme.type.caption, color = c.secondary)
    }
}
