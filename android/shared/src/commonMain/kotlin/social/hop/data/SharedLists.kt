package social.hop.data

import org.json.JSONArray
import org.json.JSONObject
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatAppKind
import social.hop.data.model.FeedId

/** One item of a shared list. [doneBy]: who ticked it last. */
data class ListItem(val id: String, val text: String, val pos: Double, val done: Boolean = false, val doneBy: FeedId? = null, val addedBy: FeedId)

/** A shared list as every phone works it out from the same records. */
data class SharedList(val title: String, val items: List<ListItem>, val creator: FeedId) {
    val done: Int get() = items.count { it.done }

    /** "3 of 7 done", "Empty". */
    val progress: String get() = when {
        items.isEmpty() -> "Empty"
        done == items.size -> "All ${items.size} done"
        else -> "$done of ${items.size} done"
    }
}

/**
 * chat lane (#103): shared lists. A list is a card ([ChatAppKind.LIST]: title and first items);
 * every change is a [ChatAppKind.LIST_OP] record. Each phone applies the records in the same
 * order (author's time, author, seq) and drops any that break the rules (unknown item, too long,
 * too many), so everyone ends up with the same list: the last edit to an item wins, and a
 * removed item stays removed.
 */
object SharedLists {
    const val TITLE_MAX = 60
    const val ITEM_MAX = 120
    const val ITEMS_MAX = 200

    /** The plain text older apps show (its first line is the card's title in the inbox). */
    fun fallback(name: String, title: String) = "$name made a list: $title\nUpdate Hop to see it"

    fun card(title: String, items: List<Pair<String, String>>): String = JSONObject()
        .put("t", title.trim().take(TITLE_MAX))
        .put("i", JSONArray().apply { items.take(ITEMS_MAX).forEach { (id, x) -> put(JSONObject().put("id", id).put("x", x.trim().take(ITEM_MAX))) } })
        .toString()

    fun add(id: String, text: String, pos: Double): String = JSONObject().put("op", "add").put("id", id).put("x", text.trim().take(ITEM_MAX)).put("p", pos).toString()
    fun tick(id: String, on: Boolean): String = JSONObject().put("op", "tick").put("id", id).put("on", on).toString()
    fun edit(id: String, text: String): String = JSONObject().put("op", "edit").put("id", id).put("x", text.trim().take(ITEM_MAX)).toString()
    fun move(id: String, pos: Double): String = JSONObject().put("op", "move").put("id", id).put("p", pos).toString()
    fun remove(id: String): String = JSONObject().put("op", "del").put("id", id).toString()
    fun rename(title: String): String = JSONObject().put("op", "title").put("x", title.trim().take(TITLE_MAX)).toString()

    /** A short random id for a new item. */
    fun newId(random: java.util.Random = java.security.SecureRandom()): String {
        val abc = "abcdefghijklmnopqrstuvwxyz0123456789"
        return String(CharArray(10) { abc[random.nextInt(abc.length)] })
    }

    /** A position between [before] and [after] (either may be missing: the ends). */
    fun between(before: Double?, after: Double?): Double = when {
        before == null && after == null -> 1.0
        before == null -> after!! - 1.0
        after == null -> before + 1.0
        else -> (before + after) / 2.0
    }

    /** Where an item lands when moved from [from] to [to] in [items] (in order). */
    fun posForMove(items: List<ListItem>, from: Int, to: Int): Double {
        val rest = items.toMutableList().apply { removeAt(from) }
        return between(rest.getOrNull(to - 1)?.pos, rest.getOrNull(to)?.pos)
    }

    private fun clean(s: String?, max: Int): String? = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }

    /**
     * The list on a card by [creator] from its records ([apps], in order). Null when the card's own
     * record is missing or unreadable.
     */
    fun resolve(creator: FeedId, apps: List<ChatApp>): SharedList? {
        val cardRec = apps.firstOrNull { it.kind == ChatAppKind.LIST && it.author == creator } ?: return null
        val card = runCatching { JSONObject(cardRec.data) }.getOrNull() ?: return null
        var title = clean(card.optString("t"), TITLE_MAX) ?: return null
        val items = LinkedHashMap<String, ListItem>()
        val gone = HashSet<String>()
        card.optJSONArray("i")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").takeIf { it.isNotEmpty() && it.length <= 32 } ?: continue
                val x = clean(o.optString("x"), ITEM_MAX) ?: continue
                if (id !in items && items.size < ITEMS_MAX) items[id] = ListItem(id, x, (i + 1).toDouble(), addedBy = creator)
            }
        }
        for (r in apps) {
            if (r.kind != ChatAppKind.LIST_OP) continue
            val o = runCatching { JSONObject(r.data) }.getOrNull() ?: continue
            val id = o.optString("id")
            val cur = items[id]
            when (o.optString("op")) {
                "add" -> {
                    val x = clean(o.optString("x"), ITEM_MAX) ?: continue
                    val p = o.optDouble("p").takeIf { it.isFinite() } ?: continue
                    if (id.isEmpty() || id.length > 32 || id in items || id in gone || items.size >= ITEMS_MAX) continue
                    items[id] = ListItem(id, x, p, addedBy = r.author)
                }
                "tick" -> if (cur != null && o.has("on")) {
                    val on = o.optBoolean("on")
                    items[id] = cur.copy(done = on, doneBy = if (on) r.author else null)
                }
                "edit" -> if (cur != null) clean(o.optString("x"), ITEM_MAX)?.let { items[id] = cur.copy(text = it) }
                "move" -> if (cur != null) o.optDouble("p").takeIf { it.isFinite() }?.let { items[id] = cur.copy(pos = it) }
                "del" -> if (cur != null) {
                    items.remove(id)
                    gone += id
                }
                "title" -> clean(o.optString("x"), TITLE_MAX)?.let { title = it }
            }
        }
        return SharedList(title, items.values.sortedWith(compareBy<ListItem>({ it.pos }, { it.id })), creator)
    }
}
