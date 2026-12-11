package social.hop.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import social.hop.data.feed.PollDraft
import social.hop.data.feed.PollDurations
import social.hop.data.hopLength
import social.hop.data.model.PollLimits
import social.hop.ui.components.HopIcons
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/** Options, duration and the privacy note of a poll being written. */
@Composable
internal fun PollEditor(
    poll: PollDraft,
    onOption: (Int, String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (Int) -> Unit,
    onDuration: (Int) -> Unit,
) {
    val c = HopTheme.colors
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().padding(top = Space.s).testTag("poll-editor")) {
        poll.options.forEachIndexed { i, option ->
            val over = option.trim().hopLength() > PollLimits.OPTION_MAX
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .weight(1f)
                        .border(1.dp, if (over) c.danger else c.hairline, shape)
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    if (option.isEmpty()) Text("Option ${i + 1}", style = HopTheme.type.callout, color = c.tertiary)
                    BasicTextField(
                        value = option,
                        onValueChange = { onOption(i, it.replace("\n", " ")) },
                        singleLine = true,
                        textStyle = HopTheme.type.callout.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth().testTag("poll-option-field-$i"),
                    )
                }
                if (poll.options.size > PollLimits.MIN_OPTIONS) {
                    Box(
                        Modifier.padding(start = 4.dp).size(36.dp).clip(CircleShape).clickable { onRemove(i) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(HopIcons.Close, "Remove option ${i + 1}", Modifier.size(16.dp), tint = c.secondary) }
                }
            }
        }
        if (poll.options.size < PollLimits.MAX_OPTIONS) {
            Row(
                Modifier.clip(shape).clickable(onClick = onAdd).padding(vertical = 8.dp, horizontal = 4.dp).testTag("poll-add-option"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(HopIcons.Plus, null, Modifier.size(16.dp), tint = c.text)
                Spacer(Modifier.width(6.dp))
                Text("Add option", style = HopTheme.type.label, color = c.text)
            }
        }
        Spacer(Modifier.height(Space.s))
        Text("Poll length", style = HopTheme.type.caption, color = c.secondary)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PollDurations.choices.forEach { (secs, label) ->
                val on = poll.durationSecs == secs
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(if (on) c.text else c.background)
                        .border(1.dp, if (on) c.text else c.hairline, CircleShape)
                        .clickable { onDuration(secs) }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                        .testTag("poll-duration-$secs"),
                ) { Text(label, style = HopTheme.type.label, color = if (on) c.background else c.text) }
            }
        }
        Spacer(Modifier.height(Space.s))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(HopIcons.Info, null, Modifier.size(14.dp), tint = c.secondary)
            Spacer(Modifier.width(6.dp))
            Text(
                "Votes are visible to people in your network. Older versions of Hop show the poll as a list.",
                style = HopTheme.type.caption,
                color = c.secondary,
            )
        }
    }
}
