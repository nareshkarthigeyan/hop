package social.hop.ui.messages

import social.hop.platform.DeviceWords
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import social.hop.ui.common.LocalAppContainer
import social.hop.ui.components.HopIcons
import social.hop.ui.components.HopSheet
import social.hop.ui.theme.HopColors
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space

/**
 * chat: built-in wallpapers, drawn in code (no images, nothing downloaded). Chosen per chat from
 * the chat's info or menu, with a default in Settings → Chats; kept on this phone only.
 *
 * Every design is a light touch over the theme's own background, so it works in light and dark,
 * and bubbles keep their solid fills: text on them reads exactly as on the plain background.
 */
enum class ChatWallpaper(val id: String, val title: String) {
    Plain("plain", "Plain"),
    Dots("dots", "Dots"),
    Lines("lines", "Lines"),
    Dawn("dawn", "Dawn"),
    Sea("sea", "Sea"),
    Meadow("meadow", "Meadow"),
    Dusk("dusk", "Dusk"),
    ;

    companion object {
        /** An unknown id (from a newer version) or "" reads as plain. */
        fun of(id: String?): ChatWallpaper = entries.firstOrNull { it.id == id } ?: Plain
    }
}

/** How strongly a gradient tints the background at its ends: kept low so secondary text stays readable. */
internal const val WALLPAPER_TINT_LIGHT = 0.16f
internal const val WALLPAPER_TINT_DARK = 0.13f

/** The two ends of a gradient wallpaper over [c]'s background, or null for the patterns and plain. */
internal fun wallpaperGradient(w: ChatWallpaper, c: HopColors): Pair<Color, Color>? {
    val (a, b) = when (w) {
        ChatWallpaper.Dawn -> Color(0xFFFFB38A) to Color(0xFFF7A8C4)
        ChatWallpaper.Sea -> Color(0xFF7CC6E8) to Color(0xFF8FA8F0)
        ChatWallpaper.Meadow -> Color(0xFF9ED9A0) to Color(0xFFE5E08A)
        ChatWallpaper.Dusk -> Color(0xFFB59CEB) to Color(0xFFEB9CC2)
        else -> return null
    }
    val k = if (c.isDark) WALLPAPER_TINT_DARK else WALLPAPER_TINT_LIGHT
    return lerp(c.background, a, k) to lerp(c.background, b, k)
}

/** Draws [w] behind the content (over the theme background). */
fun Modifier.chatWallpaper(w: ChatWallpaper, c: HopColors): Modifier = this
    .background(c.background)
    .drawWithCache {
        val ink = c.text.copy(alpha = if (c.isDark) 0.07f else 0.055f)
        val gradient = wallpaperGradient(w, c)?.let { (a, b) -> Brush.linearGradient(listOf(a, b), start = Offset.Zero, end = Offset(size.width, size.height)) }
        val pattern: Path? = when (w) {
            ChatWallpaper.Dots -> Path().apply {
                val step = 22.dp.toPx()
                val r = 1.4.dp.toPx()
                var row = 0
                var y = step / 2
                while (y < size.height + step) {
                    var x = if (row % 2 == 0) step / 2 else step
                    while (x < size.width + step) {
                        addOval(androidx.compose.ui.geometry.Rect(Offset(x, y), r))
                        x += step
                    }
                    y += step * 0.87f
                    row++
                }
            }
            ChatWallpaper.Lines -> Path().apply {
                val step = 26.dp.toPx()
                var x = -size.height
                while (x < size.width) {
                    moveTo(x, size.height)
                    lineTo(x + size.height, 0f)
                    x += step
                }
            }
            else -> null
        }
        val stroke = Stroke(1.dp.toPx())
        onDrawBehind {
            gradient?.let { drawRect(it) }
            when (w) {
                ChatWallpaper.Dots -> pattern?.let { drawPath(it, ink) }
                ChatWallpaper.Lines -> pattern?.let { drawPath(it, ink, style = stroke) }
                else -> Unit
            }
        }
    }

/** The wallpaper [chat] shows (its own, else the default from Settings). */
@Composable
fun rememberChatWallpaper(chat: String): ChatWallpaper {
    val prefs = LocalAppContainer.current.chatPrefs
    val all by prefs.wallpapers.collectAsStateWithLifecycle()
    val default by prefs.defaultWallpaper.collectAsStateWithLifecycle()
    return ChatWallpaper.of(all[chat] ?: default)
}

/** A row of wallpaper swatches; [selected] is the id shown as chosen (null: "Default"). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WallpaperSwatches(selected: String?, onPick: (String?) -> Unit, withDefault: Boolean, modifier: Modifier = Modifier) {
    val c = HopTheme.colors
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        if (withDefault) Swatch("Default", null, selected == null, { onPick(null) }) {
            Text("Auto", style = HopTheme.type.caption, color = c.secondary, textAlign = TextAlign.Center)
        }
        ChatWallpaper.entries.forEach { w ->
            Swatch(w.title, w, selected == w.id, { onPick(w.id) }) {}
        }
    }
}

@Composable
private fun Swatch(title: String, w: ChatWallpaper?, chosen: Boolean, onClick: () -> Unit, inner: @Composable () -> Unit) {
    val c = HopTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 56.dp, height = 84.dp)
                .clip(RoundedCornerShape(12.dp))
                .then(if (w != null) Modifier.chatWallpaper(w, c) else Modifier.background(c.raised))
                .border(if (chosen) 2.dp else 1.dp, if (chosen) c.accent else c.hairline, RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$title wallpaper"
                    selected = chosen
                }
                .testTag("wallpaper-${w?.id ?: "default"}"),
            contentAlignment = Alignment.Center,
        ) {
            // A sample bubble each side, so readability is part of the choice.
            if (w != null) {
                Box(Modifier.fillMaxSize().padding(6.dp)) {
                    Box(Modifier.align(Alignment.TopStart).size(26.dp, 10.dp).background(c.raised, RoundedCornerShape(5.dp)))
                    Box(Modifier.align(Alignment.BottomEnd).size(30.dp, 10.dp).background(c.text, RoundedCornerShape(5.dp)))
                }
            }
            inner()
            if (chosen) {
                Box(Modifier.align(Alignment.Center).size(20.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(HopIcons.Check, null, Modifier.size(12.dp), tint = c.onAccent)
                }
            }
        }
        Text(title, style = HopTheme.type.caption, color = c.secondary, modifier = Modifier.padding(top = 4.dp))
    }
}

/** The per-chat picker, from the chat's menu or info. */
@Composable
fun WallpaperSheet(chat: String, onDismiss: () -> Unit) {
    val prefs = LocalAppContainer.current.chatPrefs
    val all by prefs.wallpapers.collectAsStateWithLifecycle()
    HopSheet(onDismiss, tag = "wallpaper-sheet") {
        Text("Wallpaper", style = HopTheme.type.title, color = HopTheme.colors.text)
        Text(
            "Only on ${DeviceWords.thisDevice}. \"Auto\" follows the default in Settings → Chats.",
            style = HopTheme.type.callout,
            color = HopTheme.colors.secondary,
            modifier = Modifier.padding(top = 2.dp, bottom = Space.l),
        )
        WallpaperSwatches(all[chat], onPick = { prefs.setWallpaper(chat, it) }, withDefault = true, modifier = Modifier.fillMaxWidth().padding(bottom = Space.xl))
    }
}
