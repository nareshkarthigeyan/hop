package social.hop.ui.jam

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.data.model.Jam
import social.hop.data.model.JamTrack
import social.hop.data.model.JamTrackInput
import social.hop.jam.JamKeepGoing
import social.hop.jam.JamManager
import social.hop.jam.Song
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.settings.settingsSwitchColors
import social.hop.ui.theme.HopTheme

/** Rows Up next's "Suggested" shows. */
private const val UP_NEXT_ROWS = 3

/**
 * #125: under Up next, what YouTube would play after the last song (asked by this phone when
 * the queue shows, kept half an hour), and the Keep it going switch. The rows hide if YouTube
 * has nothing or can't be reached; the switch stays.
 */
@Composable
internal fun SuggestedBlock(m: JamManager, j: Jam, queue: List<JamTrack>) {
    val container = LocalAppContainer.current
    val on by m.keepGoing.collectAsStateWithLifecycle()
    val seed = queue.lastOrNull()
    val known = remember(queue) { queue.mapTo(HashSet()) { it.videoId } }
    var found by remember { mutableStateOf<List<JamTrackInput>?>(null) }
    LaunchedEffect(seed?.videoId) {
        found = null
        val s = seed ?: return@LaunchedEffect
        found = container.radio.suggest(s.videoId, s.durationMs, known, UP_NEXT_ROWS * 2).orEmpty()
    }
    SuggestedBlockContent(
        found?.filter { it.videoId !in known }?.take(UP_NEXT_ROWS),
        loading = seed != null && found == null,
        on = on,
        canControl = j.canControl,
        onToggle = m::setKeepGoing,
        onAdd = { m.add(listOf(it)) },
    )
}

@Composable
internal fun SuggestedBlockContent(
    suggestions: List<JamTrackInput>?,
    loading: Boolean,
    on: Boolean,
    canControl: Boolean,
    onToggle: (Boolean) -> Unit = {},
    onAdd: (JamTrackInput) -> Unit = {},
) {
    val c = HopTheme.colors
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp).testTag("jam-suggested")) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = canControl, role = Role.Switch) { onToggle(!on) }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(HopIcons.Spark, null, Modifier.size(16.dp), tint = c.accent)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Keep it going", style = HopTheme.type.callout, color = if (canControl) c.text else c.tertiary)
                Text(
                    if (canControl) "Adds ${JamKeepGoing.ADD} songs like these when one is left" else "Someone with control can turn it on",
                    style = HopTheme.type.caption,
                    color = c.secondary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(on, onToggle, enabled = canControl, colors = settingsSwitchColors(), modifier = Modifier.testTag("jam-keep-going"))
        }
        when {
            loading -> {
                Text("Suggested", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.padding(top = 8.dp))
                SongsLoading(UP_NEXT_ROWS)
            }
            !suggestions.isNullOrEmpty() -> {
                Text("Suggested", style = HopTheme.type.label, color = c.secondary, modifier = Modifier.padding(top = 8.dp))
                for (t in suggestions) {
                    SongRow(Song.of(t), Modifier.testTag("jam-suggestion"), suggested = true, onAdd = { onAdd(t) })
                }
            }
        }
    }
}
