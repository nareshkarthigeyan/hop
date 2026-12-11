package social.hop.ui.messages

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Chat-only icons, drawn on the same 24pt grid with 1.6pt round strokes as [social.hop.ui.components.HopIcons]. */
object ChatIcons {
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

    /** A reminder: an alarm clock. */
    val Alarm = icon("alarm", "M12 5.8a7.2 7.2 0 1 1 0 14.4a7.2 7.2 0 1 1 0-14.4z", "M12 9.5V13l2.3 1.5", "M4.6 6.2 7 4.1", "M19.4 6.2 17 4.1")
    /** Pick a date. */
    val Calendar = icon("calendar", "M5.5 6h13a1 1 0 0 1 1 1v11.5a1 1 0 0 1-1 1h-13a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z", "M4.5 10h15", "M8.5 4v3.5", "M15.5 4v3.5")
    /** Evening. */
    val Moon = icon("moon", "M18.8 14.6A7.4 7.4 0 0 1 9.4 5.2a7.4 7.4 0 1 0 9.4 9.4z")
    /** Morning. */
    val Sun = icon("sun", "M12 8.6a3.4 3.4 0 1 1 0 6.8a3.4 3.4 0 1 1 0-6.8z", "M12 3.8v1.6", "M12 18.6v1.6", "M3.8 12h1.6", "M18.6 12h1.6", "M6.2 6.2l1.1 1.1", "M16.7 16.7l1.1 1.1", "M6.2 17.8l1.1-1.1", "M16.7 7.3l1.1-1.1")
    /** The + in the composer. */
    val Plus = icon("plus", "M12 5.5v13", "M5.5 12h13", stroke = 1.8f)
    /** A checklist. */
    val List = icon("list", "M9.5 7h10", "M9.5 12h10", "M9.5 17h10", "M4.5 7l1 1 1.8-2", "M4.5 12l1 1 1.8-2", "M4.5 17l1 1 1.8-2")
    /** A countdown: an hourglass. */
    val Hourglass = icon("hourglass", "M7 4.5h10", "M7 19.5h10", "M8 4.5c0 4 4 5 4 7.5s-4 3.5-4 7.5", "M16 4.5c0 4-4 5-4 7.5s4 3.5 4 7.5")
    /** Games: a die. */
    val Game = icon("game", "M6.5 4.5h11a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2h-11a2 2 0 0 1-2-2v-11a2 2 0 0 1 2-2z", "M8.8 8.8h.01", "M15.2 8.8h.01", "M12 12h.01", "M8.8 15.2h.01", "M15.2 15.2h.01", stroke = 2.2f)
    /** Doodle: a brush stroke. */
    val Brush = icon("brush", "M14.5 5.5 18.5 9.5", "M18.8 4.7a1.6 1.6 0 0 1 0 2.3l-7.6 7.6-2.3-2.3 7.6-7.6a1.6 1.6 0 0 1 2.3 0z", "M8.9 12.3c-2.1 0-3.4 1.6-3.4 3.6 0 1.2-.6 2.2-1.6 2.6 1 .8 2.3 1.1 3.6 1.1 2.4 0 4-1.6 4-3.9")
    /** Eraser. */
    val Eraser = icon("eraser", "M8.5 19.5h11", "M14.2 4.8l5 5a1.4 1.4 0 0 1 0 2L12 19l-5.6.2-2-2a1.4 1.4 0 0 1 0-2l7.8-7.8", "M9.5 9.5l5 5")
    /** Undo. */
    val Undo = icon("undo", "M8.5 8.5H15a4.5 4.5 0 0 1 0 9h-4", "M11 5 7.5 8.5 11 12")
    /** Text tool. */
    val Text = icon("text", "M5.5 6.5h13", "M12 6.5v12", "M9.5 18.5h5")
    /** Trophy (scores). */
    val Trophy = icon("trophy", "M8 4.5h8v5a4 4 0 0 1-8 0z", "M8 6.5H5.5a2.5 2.5 0 0 0 2.6 3.5", "M16 6.5h2.5a2.5 2.5 0 0 1-2.6 3.5", "M12 13.5v3", "M8.5 19.5h7", "M10 16.5h4v3h-4z")
}
