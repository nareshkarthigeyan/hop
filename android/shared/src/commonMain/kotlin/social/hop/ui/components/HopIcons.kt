package social.hop.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Hop's own icon set: 24pt grid, 1.6pt round strokes, drawn to sit with Inter.
 * Filled variants mark the selected state.
 */
object HopIcons {
    private fun icon(name: String, vararg paths: String, filled: Boolean = false, stroke: Float = 1.6f): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (p in paths) {
            b.addPath(
                pathData = addPathNodes(p),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = stroke,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    private const val HOUSE = "M4.5 10.2 12 4.2l7.5 6V19a1 1 0 0 1-1 1H15v-5.2a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1V20H5.5a1 1 0 0 1-1-1z"
    private const val COMPASS_RING = "M12 3.5a8.5 8.5 0 1 1 0 17a8.5 8.5 0 1 1 0-17z"
    private const val COMPASS_NEEDLE = "M15.6 8.4l-2.1 5.1-5.1 2.1 2.1-5.1z"
    private const val BELL = "M6.2 16.5V11a5.8 5.8 0 0 1 11.6 0v5.5l1.4 1.8H4.8z"
    private const val BELL_CLAPPER = "M10 20.6a2.3 2.3 0 0 0 4 0"
    private const val BUBBLE = "M5.5 5h13A2 2 0 0 1 20.5 7v8.5a2 2 0 0 1-2 2H11l-4.6 3.3v-3.3h-.9a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z"
    private const val HEART = "M12 19.8s-7.6-4.5-7.6-10c0-2.7 2-4.6 4.5-4.6 1.4 0 2.5.7 3.1 1.7.6-1 1.7-1.7 3.1-1.7 2.5 0 4.5 1.9 4.5 4.6 0 5.5-7.6 10-7.6 10z"

    val Home = icon("home", HOUSE)
    val HomeFilled = icon("home.fill", HOUSE, filled = true)
    val Discover = icon("discover", COMPASS_RING, COMPASS_NEEDLE)
    val DiscoverFilled = icon("discover.fill", COMPASS_RING, COMPASS_NEEDLE, stroke = 2.2f)
    val Bell = icon("bell", BELL, BELL_CLAPPER)
    val BellFilled = icon("bell.fill", BELL, BELL_CLAPPER, filled = true)
    val Messages = icon("messages", BUBBLE)
    val MessagesFilled = icon("messages.fill", BUBBLE, filled = true)

    val Reply = icon("reply", "M20 11.4c0 3.9-3.6 7-8 7-1.2 0-2.3-.2-3.3-.6L4.2 19.4l1.1-3.5C4.5 14.6 4 13.1 4 11.4c0-3.9 3.6-7 8-7s8 3.1 8 7z")
    val Repost = icon("repost", "M4.5 10V8.6a2.1 2.1 0 0 1 2.1-2.1H18", "M15.3 3.8 18 6.5l-2.7 2.7", "M19.5 14v1.4a2.1 2.1 0 0 1-2.1 2.1H6", "M8.7 20.2 6 17.5l2.7-2.7")
    val Heart = icon("heart", HEART)
    val HeartFilled = icon("heart.fill", HEART, filled = true)
    /** chat: forward a message (an arrow bending on to the right). */
    val Forward = icon("forward", "M14 5.5 19.5 11 14 16.5", "M19.5 11H10a5.5 5.5 0 0 0-5.5 5.5v2")
    val Share = icon("share", "M12 14.5V4", "M8.2 7.6 12 3.8l3.8 3.8", "M5.5 12.5v5.6a2 2 0 0 0 2 2h9a2 2 0 0 0 2-2v-5.6")
    val Back = icon("back", "M14.5 5.5 8 12l6.5 6.5")
    val Close = icon("close", "M6.5 6.5l11 11", "M17.5 6.5l-11 11")
    val Plus = icon("plus", "M12 5.5v13", "M5.5 12h13", stroke = 2f)
    val Pen = icon("pen", "M4.5 19.5h3.8L18.6 9.2a2.7 2.7 0 0 0-3.8-3.8L4.5 15.7z", "M13.6 6.6l3.8 3.8")
    val Settings = icon("settings", "M4 7.5h9.5", "M18.5 7.5H20", "M4 16.5h3", "M12 16.5h8", "M16 5.5a2 2 0 1 1 0 4a2 2 0 1 1 0-4z", "M9.5 14.5a2 2 0 1 1 0 4a2 2 0 1 1 0-4z")
    val More = icon("more", "M5.5 12h.01", "M12 12h.01", "M18.5 12h.01", stroke = 2.6f)
    val Qr = icon("qr", "M4.5 4.5h5v5h-5z", "M14.5 4.5h5v5h-5z", "M4.5 14.5h5v5h-5z", "M14.5 14.5h2v2h-2z", "M19.5 14.5v.01", "M14.5 19.5h.01", "M17.5 17.5h2v2h-2z")
    val Scan = icon("scan", "M4 8.5V5.5a1.5 1.5 0 0 1 1.5-1.5h3", "M15.5 4h3A1.5 1.5 0 0 1 20 5.5v3", "M20 15.5v3a1.5 1.5 0 0 1-1.5 1.5h-3", "M8.5 20h-3A1.5 1.5 0 0 1 4 18.5v-3", "M7 12h10")
    val Copy = icon("copy", "M9.5 9h9a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1h-9a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1z", "M15.5 9V5.5a1 1 0 0 0-1-1h-9a1 1 0 0 0-1 1v9a1 1 0 0 0 1 1H8.5")
    val Send = icon("send", "M12 18.5v-13", "M6.5 11 12 5.5l5.5 5.5", stroke = 2f)
    val PersonAdd = icon("person.add", "M3.5 19.5c.4-3.2 2.8-5 5.5-5s5.1 1.8 5.5 5", "M9 5a3.5 3.5 0 1 1 0 7a3.5 3.5 0 1 1 0-7z", "M18.5 8v6", "M15.5 11h6")
    val Check = icon("check", "M5.5 12.5 10 17l8.5-9.5", stroke = 2f)
    val Lock = icon("lock", "M7.5 10.5V8a4.5 4.5 0 0 1 9 0v2.5", "M6 10.5h12a1 1 0 0 1 1 1V19a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1v-7.5a1 1 0 0 1 1-1z")
    val Chevron = icon("chevron", "M9.5 5.5 16 12l-6.5 6.5")
    val Block = icon("block", "M12 3.8a8.2 8.2 0 1 1 0 16.4a8.2 8.2 0 1 1 0-16.4z", "M6.2 6.2l11.6 11.6")
    val Shuffle = icon("shuffle", "M4 7h3.2c2 0 3.2 1 4.4 3l2.1 4c1.2 2 2.4 3 4.4 3H20", "M4 17h3.2c1.4 0 2.4-.5 3.3-1.6", "M13.5 8.6c.9-1.1 1.9-1.6 3.3-1.6H20", "M17.5 4.5 20 7l-2.5 2.5", "M17.5 14.5 20 17l-2.5 2.5")
    val Trash = icon("trash", "M4.5 7h15", "M9.5 7V5.2a.7.7 0 0 1 .7-.7h3.6a.7.7 0 0 1 .7.7V7", "M6.5 7l1 12.2a1 1 0 0 0 1 .8h7a1 1 0 0 0 1-.8l1-12.2")
    val Search = icon("search", "M11 4.5a6.5 6.5 0 1 1 0 13a6.5 6.5 0 1 1 0-13z", "M16 16l4 4")
    val Quote = icon("quote", "M5 7.5h14", "M5 12h9", "M5 16.5h6")
    val Key = icon("key", "M7.5 8.5a4 4 0 1 1 0 8a4 4 0 1 1 0-8z", "M11.5 12.5H20", "M17 12.5v3", "M20 12.5v2.5")
    val Paste = icon("paste", "M9 4.5h6v2.5H9z", "M15 5.5h2.5a1 1 0 0 1 1 1V19a1 1 0 0 1-1 1h-11a1 1 0 0 1-1-1V6.5a1 1 0 0 1 1-1H9")

    // ---- 0.2 ----
    val Download = icon("download", "M12 4.5v10", "M7.8 10.6 12 14.8l4.2-4.2", "M5.5 19.5h13")
    val Photo = icon("photo", "M5.5 5h13a1.5 1.5 0 0 1 1.5 1.5v11a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5v-11A1.5 1.5 0 0 1 5.5 5z", "M4.5 16l4.6-4.6 3.4 3.4 2.4-2.4 4.6 4.6", "M15.5 8.2a1.3 1.3 0 1 1 0 2.6a1.3 1.3 0 1 1 0-2.6z")
    val Camera = icon("camera", "M4.5 8.5a1.5 1.5 0 0 1 1.5-1.5h2.2l1.4-2h4.8l1.4 2H18a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5H6a1.5 1.5 0 0 1-1.5-1.5z", "M12 9.5a3.2 3.2 0 1 1 0 6.4a3.2 3.2 0 1 1 0-6.4z")
    val Phone = icon("phone", "M6.6 4.5h2.6l1.4 3.6-1.8 1.2a9.5 9.5 0 0 0 5.9 5.9l1.2-1.8 3.6 1.4v2.6a1.6 1.6 0 0 1-1.7 1.6C11.6 18.5 5.5 12.4 5 6.2a1.6 1.6 0 0 1 1.6-1.7z")
    val PhoneDown = icon("phone.down", "M3.6 13.6c4.6-4 12.2-4 16.8 0l-1.3 2.3-3.4-.9-.4-2.2a9.5 9.5 0 0 0-6.6 0l-.4 2.2-3.4.9z", filled = true, stroke = 1.2f)
    val Video = icon("video", "M4.5 7.5a1.5 1.5 0 0 1 1.5-1.5h8a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5H6a1.5 1.5 0 0 1-1.5-1.5z", "M15.5 10.5l4-2.5v8l-4-2.5")
    val VideoOff = icon("video.off", "M4.5 7.5a1.5 1.5 0 0 1 1.5-1.5h8a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-1.5 1.5H6a1.5 1.5 0 0 1-1.5-1.5z", "M15.5 10.5l4-2.5v8l-4-2.5", "M3.5 3.5l17 17")
    val Mic = icon("mic", "M12 3.8a2.7 2.7 0 0 1 2.7 2.7v5a2.7 2.7 0 0 1-5.4 0v-5A2.7 2.7 0 0 1 12 3.8z", "M6.5 11.2a5.5 5.5 0 0 0 11 0", "M12 16.7v3.5")
    val MicOff = icon("mic.off", "M12 3.8a2.7 2.7 0 0 1 2.7 2.7v5a2.7 2.7 0 0 1-5.4 0v-5A2.7 2.7 0 0 1 12 3.8z", "M6.5 11.2a5.5 5.5 0 0 0 11 0", "M12 16.7v3.5", "M4 4l16 16")
    /** jam: the media volume at its quiet end. */
    val SpeakerLow = icon("speaker.low", "M4.5 9.5h3l4.5-4v13l-4.5-4h-3z", "M15.5 9.5a3.5 3.5 0 0 1 0 5")
    /** jam: the queue (lines, the last one playing). */
    val Queue = icon("queue", "M4.5 6.5h15", "M4.5 11.5h15", "M4.5 16.5h7.5", "M15.5 14.2v5.6l4.4-2.8z")
    val Speaker = icon("speaker", "M4.5 9.5h3l4.5-4v13l-4.5-4h-3z", "M15.5 9a4 4 0 0 1 0 6", "M17.8 6.6a7.3 7.3 0 0 1 0 10.8")
    val Earpiece = icon("earpiece", "M8 4.5h8a1.5 1.5 0 0 1 1.5 1.5v12a1.5 1.5 0 0 1-1.5 1.5H8A1.5 1.5 0 0 1 6.5 18V6A1.5 1.5 0 0 1 8 4.5z", "M10.5 7h3")
    val Headphones = icon("headphones", "M5 15v-3a7 7 0 0 1 14 0v3", "M5 15h2.5v4.5H5z", "M16.5 15H19v4.5h-2.5z")
    val Bluetooth = icon("bluetooth", "M7.5 8l9 8-4.5 4V4l4.5 4-9 8")
    val Flip = icon("flip", "M4.5 9.5a7.8 7.8 0 0 1 14.2-2.8", "M19 3.8v3.4h-3.4", "M19.5 14.5a7.8 7.8 0 0 1-14.2 2.8", "M5 20.2v-3.4h3.4")
    val People = icon("people", "M3.5 19c.4-2.9 2.6-4.6 5-4.6s4.6 1.7 5 4.6", "M8.5 6.5a3.2 3.2 0 1 1 0 6.4a3.2 3.2 0 1 1 0-6.4z", "M15.5 6.8a3 3 0 1 1 0 6", "M16.5 14.6c2.1.3 3.6 1.9 4 4.4")
    val Info = icon("info", "M12 3.8a8.2 8.2 0 1 1 0 16.4a8.2 8.2 0 1 1 0-16.4z", "M12 11v5", "M12 7.9v.01", stroke = 1.7f)
    val Leave = icon("leave", "M10 4.5H6a1.5 1.5 0 0 0-1.5 1.5v12A1.5 1.5 0 0 0 6 19.5h4", "M14.5 8l4 4-4 4", "M18.5 12H9.5")
    val At = icon("at", "M15.5 12a3.5 3.5 0 1 1-7 0a3.5 3.5 0 1 1 7 0z", "M15.5 9v4.2a2.3 2.3 0 0 0 4.5.6A8.3 8.3 0 1 0 16.4 19")
    val Storage = icon("storage", "M5 6.5c0-1.4 3.1-2.5 7-2.5s7 1.1 7 2.5-3.1 2.5-7 2.5-7-1.1-7-2.5z", "M5 6.5v11c0 1.4 3.1 2.5 7 2.5s7-1.1 7-2.5v-11", "M5 12c0 1.4 3.1 2.5 7 2.5s7-1.1 7-2.5")
    val Minus = icon("minus", "M5.5 12h13", stroke = 2f)

    // chat
    val Pin = icon("pin", "M9 4.5h6", "M10 4.5v5.2L7.2 13.5h9.6L14 9.7V4.5", "M12 13.5v6")
    val BellOff = icon("bell.off", "M8.2 7.2A5.8 5.8 0 0 1 17.8 11v4", "M6.2 10.6v5.9l-1.4 1.8h12.6", "M10 20.6a2.3 2.3 0 0 0 4 0", "M4.5 4.5l15 15")
    val SendTo = icon("send.to", "M20 4 10.5 13.5", "M20 4l-6 16-3.5-6.5L4 10z")
    // ---- 0.4 feed ----
    private const val BOOKMARK = "M7 4.5h10a1 1 0 0 1 1 1v14l-6-4.2-6 4.2v-14a1 1 0 0 1 1-1z"
    val Bookmark = icon("bookmark", BOOKMARK)
    val BookmarkFilled = icon("bookmark.fill", BOOKMARK, filled = true)
    val Poll = icon("poll", "M4.5 19.5h15", "M7.5 16v-5", "M12 16V6.5", "M16.5 16v-3")
    val Palette = icon("palette", "M12 4a8 8 0 1 0 0 16c1.1 0 1.6-.8 1.3-1.7-.4-1.1.3-2.3 1.5-2.3H17a3 3 0 0 0 3-3c0-5-3.6-9-8-9z", "M8 11.5h.01", "M10.5 7.8h.01", "M15 8.3h.01", stroke = 1.6f)
    // ---- links ----
    // chat: inbox previews of attachments, shared posts and missed calls.
    val Paperclip = icon("paperclip", "M15.5 8.5l-6.2 6.2a1.8 1.8 0 0 0 2.5 2.5l6.6-6.6a3.4 3.4 0 0 0-4.8-4.8l-6.7 6.7a5 5 0 0 0 7.1 7.1l5.3-5.3")
    val Post = icon("post", "M6 4.5h12a1.5 1.5 0 0 1 1.5 1.5v12a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 18V6A1.5 1.5 0 0 1 6 4.5z", "M8 9h8", "M8 12.5h8", "M8 16h5")
    val PhoneMissed = icon("phone.missed", "M6.6 4.5h2.6l1.4 3.6-1.8 1.2a9.5 9.5 0 0 0 5.9 5.9l1.2-1.8 3.6 1.4v2.6a1.6 1.6 0 0 1-1.7 1.6C11.6 18.5 5.5 12.4 5 6.2a1.6 1.6 0 0 1 1.6-1.7z", "M14.5 4l5 5", "M19.5 4l-5 5")
    val Smile = icon("smile", "M12 3.5a8.5 8.5 0 1 1 0 17a8.5 8.5 0 1 1 0-17z", "M8.5 14a4.2 4.2 0 0 0 7 0", "M9.2 9.6v.1", "M14.8 9.6v.1")
    val Link = icon("link", "M10.2 13.8a3.6 3.6 0 0 0 5.1 0l3-3a3.6 3.6 0 0 0-5.1-5.1l-1.1 1.1", "M13.8 10.2a3.6 3.6 0 0 0-5.1 0l-3 3a3.6 3.6 0 0 0 5.1 5.1l1.1-1.1")
    val Play = icon("play", "M8.5 5.8v12.4L18.5 12z", filled = true, stroke = 1.2f)
    val Warning = icon("warning", "M12 4.5 20.2 19H3.8z", "M12 10v4.2", "M12 16.6v.01", stroke = 1.7f)
    val External = icon("external", "M13.5 4.5h6v6", "M19.5 4.5 11 13", "M17.5 14v4.5a1 1 0 0 1-1 1h-11a1 1 0 0 1-1-1v-11a1 1 0 0 1 1-1H10")
    // Video player.
    /** jam: two friends sharing a pair of earbuds. */
    val Jam = icon("jam", "M7.5 10.5a3.3 3.3 0 1 1 0 6.6a3.3 3.3 0 1 1 0-6.6z", "M16.5 10.5a3.3 3.3 0 1 1 0 6.6a3.3 3.3 0 1 1 0-6.6z", "M4.6 12.6C4.6 5 19.4 5 19.4 12.6", "M12 7.3v.01")
    val SkipNext = icon("skip.next", "M6 6.5v11l8.5-5.5z", "M17.5 6.5v11", filled = true, stroke = 1.4f)
    val SkipPrev = icon("skip.prev", "M18 6.5v11L9.5 12z", "M6.5 6.5v11", filled = true, stroke = 1.4f)
    val Note = icon("note", "M9.5 17.5V6.5l9-2v11", "M7.3 15.3a2.2 2.2 0 1 1 0 4.4a2.2 2.2 0 1 1 0-4.4z", "M16.3 13.3a2.2 2.2 0 1 1 0 4.4a2.2 2.2 0 1 1 0-4.4z")
    val Grip = icon("grip", "M5.5 9h13", "M5.5 15h13")
    val Pause = icon("pause", "M8 5.8h2.6v12.4H8z", "M13.4 5.8H16v12.4h-2.6z", filled = true, stroke = 1.2f)
    val Replay = icon("replay", "M5.2 12a6.8 6.8 0 1 0 2-4.8", "M5 4.6v3.6h3.6")
    val Muted = icon("muted", "M4.5 9.5h3l4.5-4v13l-4.5-4h-3z", "M15.5 9.5l5 5", "M20.5 9.5l-5 5")
    val Fullscreen = icon("fullscreen", "M4.5 9V4.5H9", "M15 4.5h4.5V9", "M19.5 15v4.5H15", "M9 19.5H4.5V15")
    val FullscreenExit = icon("fullscreen.exit", "M9 4.5V9H4.5", "M19.5 9H15V4.5", "M15 19.5V15h4.5", "M4.5 15H9v4.5")
    /** profile: birthdays. */
    val Cake = icon("cake", "M5 20h14", "M6 20v-6.5A1.5 1.5 0 0 1 7.5 12h9a1.5 1.5 0 0 1 1.5 1.5V20", "M6 16c1.5 1 3 1 4 0s3-1 4 0 3 1 4 0", "M12 12V9", "M12 6.8c-.8-.8-.8-1.8 0-2.8.8 1 .8 2 0 2.8z")
    /** jam (#125): a suggested song (Keep it going). */
    val Spark = icon("spark", "M12 4.5c.7 4.8 2.7 6.8 7.5 7.5-4.8.7-6.8 2.7-7.5 7.5-.7-4.8-2.7-6.8-7.5-7.5 4.8-.7 6.8-2.7 7.5-7.5z", filled = true, stroke = 1.2f)
    val Shield = icon("shield", "M12 3.8 18.8 6.5v5c0 4.2-2.9 7.3-6.8 8.7-3.9-1.4-6.8-4.5-6.8-8.7v-5z")
}
