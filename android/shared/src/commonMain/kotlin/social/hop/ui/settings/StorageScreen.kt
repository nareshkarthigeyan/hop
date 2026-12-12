package social.hop.ui.settings

import social.hop.platform.DeviceWords
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import social.hop.AppContainer
import social.hop.data.AppSettings
import social.hop.data.model.HopEvent
import social.hop.data.model.StorageUsage
import social.hop.ui.LocalNavigator
import social.hop.ui.common.hopViewModel
import social.hop.ui.components.Hairline
import social.hop.ui.components.HopTopBar
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.Format

/** The cache limit moves in friendly steps between 50 MB and 2 GB. */
object CacheSteps {
    private const val MB = 1024L * 1024
    val stops: List<Long> = listOf(50, 100, 200, 300, 500, 750, 1024, 1536, 2048).map { it * MB }

    fun indexOf(bytes: Long): Int = stops.indices.minBy { kotlin.math.abs(stops[it] - bytes) }
}

class StorageViewModel(private val container: AppContainer) : ViewModel() {
    private val _usage = MutableStateFlow<StorageUsage?>(null)
    val usage = _usage.asStateFlow()
    val settings = container.prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    init {
        refresh()
        viewModelScope.launch {
            container.backend.events.filter { it is HopEvent.ImageReady || it is HopEvent.TimelineChanged }.collect { refresh() }
        }
    }

    fun refresh() = viewModelScope.launch {
        runCatching { container.backend.storageUsage() }.onSuccess { _usage.value = it }
    }

    fun setLimit(bytes: Long) = viewModelScope.launch {
        container.prefs.setImageCacheBytes(bytes)
        runCatching { container.backend.setImageCacheLimit(bytes) }
        refresh()
    }

    fun setAutoDownload(on: Boolean) = viewModelScope.launch {
        container.prefs.setAutoDownloadNetwork(on)
        runCatching { container.backend.setAutoDownloadNetwork(on) }
    }
}

@Composable
fun StorageScreen() {
    val vm = hopViewModel { StorageViewModel(it) }
    val usage by vm.usage.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nav = LocalNavigator.current
    val c = HopTheme.colors

    Column(Modifier.fillMaxSize().background(c.background).testTag("storage")) {
        HopTopBar("Storage", onBack = nav::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            val u = usage
            val friends = u?.let { (it.imagesBytes - it.ownImagesBytes).coerceAtLeast(0) } ?: 0L
            val own = u?.ownImagesBytes ?: 0L
            val feeds = u?.feedsBytes ?: 0L
            val total = feeds + friends + own
            Column(Modifier.padding(horizontal = Space.page, vertical = Space.xl)) {
                Text(Format.bytes(total), style = HopTheme.type.display, color = c.text, modifier = Modifier.testTag("storage-total"))
                Text("used by Hop on ${DeviceWords.thisDevice}", style = HopTheme.type.callout, color = c.secondary)
                Spacer(Modifier.height(Space.l))
                val parts = listOf(feeds to c.text, own to c.accent, friends to c.secondary.copy(alpha = 0.55f))
                UsageBar(parts, total)
                Spacer(Modifier.height(Space.l))
                Legend("Posts and feeds", "Signed messages from you and your friends", feeds, c.text)
                Legend("Your images", "Kept for as long as your posts are", own, c.accent)
                Legend("Friends' images", "A cache. Older images clear first", friends, c.secondary.copy(alpha = 0.55f))
            }
            Hairline()
            Column(Modifier.padding(horizontal = Space.page, vertical = Space.l)) {
                val limit = settings.imageCacheBytes
                var index by remember(limit) { mutableFloatStateOf(CacheSteps.indexOf(limit).toFloat()) }
                val shown = CacheSteps.stops[index.toInt()]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Image cache limit", style = HopTheme.type.headline, color = c.text, modifier = Modifier.weight(1f))
                    Text(Format.bytes(shown), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium), color = c.text, modifier = Modifier.testTag("cache-limit"))
                }
                Text(
                    "Friends' images beyond this are cleared, oldest first. Your own images never count against it.",
                    style = HopTheme.type.callout,
                    color = c.secondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                val sliderColors = SliderDefaults.colors(
                    thumbColor = c.text,
                    activeTrackColor = c.text,
                    inactiveTrackColor = c.hairline,
                    activeTickColor = Color.Transparent,
                    inactiveTickColor = Color.Transparent,
                )
                Slider(
                    value = index,
                    onValueChange = { index = it },
                    onValueChangeFinished = { vm.setLimit(CacheSteps.stops[index.toInt()]) },
                    valueRange = 0f..(CacheSteps.stops.size - 1).toFloat(),
                    steps = CacheSteps.stops.size - 2,
                    colors = sliderColors,
                    // A thin hairline track and a small round thumb: calmer than the default.
                    thumb = { Box(Modifier.size(20.dp).background(c.text, CircleShape)) },
                    track = { st ->
                        SliderDefaults.Track(
                            sliderState = st,
                            colors = sliderColors,
                            modifier = Modifier.height(3.dp),
                            thumbTrackGapSize = 0.dp,
                            drawStopIndicator = null,
                            drawTick = { _, _ -> },
                        )
                    },
                    modifier = Modifier.padding(top = Space.s).testTag("cache-slider"),
                )
                Row {
                    Text("50 MB", style = HopTheme.type.caption, color = c.tertiary, modifier = Modifier.weight(1f))
                    Text("2 GB", style = HopTheme.type.caption, color = c.tertiary)
                }
            }
            Hairline()
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.page, vertical = Space.l), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Friends-of-friends images on Wi-Fi", style = HopTheme.type.headline, color = c.text)
                    Text(
                        "Download images from people two hops away on their own when you're on Wi-Fi. Otherwise tap one to load it.",
                        style = HopTheme.type.callout,
                        color = c.secondary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.width(Space.m))
                Switch(
                    checked = settings.autoDownloadNetwork,
                    onCheckedChange = vm::setAutoDownload,
                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent, uncheckedTrackColor = c.raised, uncheckedBorderColor = c.hairline, uncheckedThumbColor = c.secondary),
                    modifier = Modifier.testTag("auto-download"),
                )
            }
            Hairline()
            Text(
                "Images from friends one hop away always download. Your photo and post images travel with your feed.",
                style = HopTheme.type.caption,
                color = c.secondary,
                modifier = Modifier.padding(horizontal = Space.page, vertical = Space.m),
            )
        }
    }
}

@Composable
private fun UsageBar(parts: List<Pair<Long, Color>>, total: Long) {
    val c = HopTheme.colors
    val fractions = parts.map { (bytes, _) -> if (total <= 0) 0f else bytes.toFloat() / total }
    val animated = fractions.map { animateFloatAsState(it, if (HopTheme.reducedMotion) social.hop.ui.theme.Motion.none() else social.hop.ui.theme.Motion.crisp(), label = "usage").value }
    Canvas(Modifier.fillMaxWidth().height(10.dp).testTag("usage-bar")) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(c.hairline, cornerRadius = r)
        var x = 0f
        val gap = 2.dp.toPx()
        animated.forEachIndexed { i, f ->
            val w = size.width * f
            if (w > 0.5f) {
                drawRoundRect(parts[i].second, Offset(x, 0f), Size((w - gap).coerceAtLeast(w * 0.5f), size.height), r)
            }
            x += w
        }
    }
}

@Composable
private fun Legend(title: String, detail: String, bytes: Long, color: Color) {
    val c = HopTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).background(color, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(title, style = HopTheme.type.callout.copy(fontWeight = FontWeight.Medium), color = c.text)
            Text(detail, style = HopTheme.type.caption, color = c.secondary)
        }
        Text(Format.bytes(bytes), style = HopTheme.type.callout.copy(fontFeatureSettings = "tnum"), color = c.text)
    }
}
