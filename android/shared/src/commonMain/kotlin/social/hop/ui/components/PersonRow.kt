package social.hop.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import social.hop.data.model.Profile
import social.hop.ui.avatar.Avatar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** A person in a list: avatar, name, handle, optional context line and bio, friend button (Add friend / Requested / Accept / Friends). */
@Composable
fun PersonRow(
    person: Profile,
    onClick: () -> Unit,
    onFollow: (() -> Unit)?,
    modifier: Modifier = Modifier,
    context: String? = null,
    showBio: Boolean = true,
    sharedKey: String? = null,
) {
    val c = HopTheme.colors
    Column(modifier.fillMaxWidth().testTag("person-${person.handle}")) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(remember { MutableInteractionSource() }, ripple(), onClick = onClick)
                .padding(horizontal = Space.page, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Avatar(person, 44.dp, Modifier.shared(sharedKey), contentDescription = person.name)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(person.name, style = HopTheme.type.headline, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    social.hop.ui.karma.FeedKarmaPill(person.feed, person.isMe, Modifier.padding(start = 5.dp))
                }
                Text("@${person.handle}", style = HopTheme.meta(HopTheme.type.callout), color = c.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (context != null) {
                    Text(context, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (showBio && person.bio != null) {
                    Text(person.bio, style = HopTheme.type.callout, color = c.text, modifier = Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onFollow != null && !person.isMe) {
                Spacer(Modifier.width(Space.m))
                FollowButton(person.iFollow, onFollow, followsYou = person.followsMe, name = person.name, modifier = Modifier.testTag("follow-${person.handle}"))
            }
        }
        Hairline(Modifier.padding(start = Space.page + 44.dp + Space.m))
    }
}
