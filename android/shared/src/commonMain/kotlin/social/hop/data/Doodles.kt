package social.hop.data

import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId

/**
 * chat lane (#109): drawing. A stroke is a run of points in 0..1 across the canvas (so every
 * screen draws it the same), a colour and a width (a share of the canvas width). The eraser is a
 * stroke that clears.
 */
data class Stroke(
    val points: List<Pair<Float, Float>>,
    val color: Long,
    val width: Float,
    val erase: Boolean = false,
    val id: String = "",
    val author: FeedId = "",
)

/**
 * chat lane (#109): the live canvas. A canvas is a card ([ChatAppKind.CANVAS]); strokes stream
 * in as [ChatAppKind.STROKES] records, sent in pieces while the finger moves (each piece repeats
 * the last point of the one before, so they join up). Anyone in the chat draws; a piece is
 * checked on every phone (points inside the canvas, sizes in range). The creator can wipe it; a
 * person can take back their own strokes. Someone opening it late gets the whole canvas, since
 * it's all in the chat.
 */
object LiveCanvas {
    /** Points are sent as whole numbers 0..[SCALE]. */
    const val SCALE = 10_000
    const val MAX_POINTS = 240
    const val MAX_STROKES = 2_000
    val WIDTHS = floatArrayOf(0.006f, 0.014f, 0.03f)

    fun fallback(name: String) = "$name started a live canvas\nUpdate Hop to draw together"

    fun card(): String = JSONObject().put("v", 1).toString()

    /** One piece of stroke [id] ([index] from 0), its points in 0..1. */
    fun piece(id: String, index: Int, s: Stroke, points: List<Pair<Float, Float>>): String = JSONObject()
        .put("id", id)
        .put("i", index)
        .put("c", s.color)
        .put("w", (s.width * SCALE).toInt())
        .apply { if (s.erase) put("e", true) }
        .put("p", JSONArray().apply { points.forEach { (x, y) -> put((x.coerceIn(0f, 1f) * SCALE).toInt()); put((y.coerceIn(0f, 1f) * SCALE).toInt()) } })
        .toString()

    /** Splits [points] into pieces of at most [MAX_POINTS], each starting where the last ended. */
    fun split(points: List<Pair<Float, Float>>, max: Int = MAX_POINTS): List<List<Pair<Float, Float>>> {
        if (points.size <= max) return listOf(points)
        val out = ArrayList<List<Pair<Float, Float>>>()
        var start = 0
        while (start < points.size - 1) {
            val end = minOf(points.size, start + max)
            out += points.subList(start, end)
            start = end - 1
        }
        return out
    }

    fun clear(): String = JSONObject().put("clear", true).toString()
    fun undo(id: String): String = JSONObject().put("undo", id).toString()

    /** The strokes on canvas card by [creator], in drawing order. */
    fun resolve(creator: FeedId, apps: List<ChatApp>): List<Stroke>? {
        if (apps.none { it.kind == ChatAppKind.CANVAS && it.author == creator }) return null
        // stroke key (author/id) -> pieces by index
        val strokes = LinkedHashMap<String, Pair<Stroke, java.util.TreeMap<Int, List<Pair<Float, Float>>>>>()
        for (r in apps) {
            if (r.kind != ChatAppKind.STROKES) continue
            val o = runCatching { JSONObject(r.data) }.getOrNull() ?: continue
            if (o.optBoolean("clear")) {
                if (r.author == creator) strokes.clear()
                continue
            }
            if (o.has("undo")) {
                strokes.remove(r.author + "/" + o.optString("undo"))
                continue
            }
            val id = o.optString("id").takeIf { it.isNotEmpty() && it.length <= 32 } ?: continue
            val i = o.optInt("i", -1).takeIf { it in 0..999 } ?: continue
            val w = o.optInt("w", -1).takeIf { it in 1..(SCALE / 10) } ?: continue
            val arr = o.optJSONArray("p") ?: continue
            if (arr.length() < 2 || arr.length() % 2 != 0 || arr.length() > MAX_POINTS * 2) continue
            val pts = ArrayList<Pair<Float, Float>>(arr.length() / 2)
            var ok = true
            for (k in 0 until arr.length() step 2) {
                val x = arr.optInt(k, -1)
                val y = arr.optInt(k + 1, -1)
                if (x !in 0..SCALE || y !in 0..SCALE) { ok = false; break }
                pts += x / SCALE.toFloat() to y / SCALE.toFloat()
            }
            if (!ok) continue
            val key = r.author + "/" + id
            val cur = strokes[key]
            if (cur == null) {
                if (strokes.size >= MAX_STROKES) continue
                strokes[key] = Stroke(emptyList(), o.optLong("c", 0xFF000000), w / SCALE.toFloat(), o.optBoolean("e"), id, r.author) to java.util.TreeMap(mapOf(i to pts))
            } else if (!cur.second.containsKey(i)) {
                cur.second[i] = pts
            }
        }
        return strokes.values.map { (s, pieces) ->
            val all = ArrayList<Pair<Float, Float>>()
            pieces.values.forEach { p -> if (all.isNotEmpty() && p.firstOrNull() == all.last()) all.addAll(p.drop(1)) else all.addAll(p) }
            s.copy(points = all)
        }
    }
}

/** A sticker or a line of text placed on a doodle; x, y in 0..1 of the canvas, size a share of its width. */
data class DoodleMark(val text: String, val x: Float, val y: Float, val size: Float, val color: Long)

/** chat lane (#109): the doodle editor's undo history: strokes and marks in the order made. */
class DoodleHistory {
    sealed interface Step {
        data class Line(val stroke: Stroke) : Step
        data class Mark(val mark: DoodleMark) : Step
    }

    private val steps = ArrayList<Step>()
    val size: Int get() = steps.size
    val strokes: List<Stroke> get() = steps.filterIsInstance<Step.Line>().map { it.stroke }
    val marks: List<DoodleMark> get() = steps.filterIsInstance<Step.Mark>().map { it.mark }
    val all: List<Step> get() = steps.toList()

    fun add(s: Stroke) {
        if (s.points.size >= 1) steps += Step.Line(s)
    }

    fun add(m: DoodleMark) {
        if (m.text.isNotBlank()) steps += Step.Mark(m)
    }

    /** Takes back the last step; false when there's nothing left. */
    fun undo(): Boolean = if (steps.isEmpty()) false else { steps.removeAt(steps.lastIndex); true }

    fun clear() = steps.clear()
}
