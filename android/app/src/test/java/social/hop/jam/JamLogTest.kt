package social.hop.jam

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.flow.first

class JamLogTest {
    @Test
    fun summaryAndRoundTrip() {
        val log = JamLog("x", "@a", "Friday", 0, 42 * 60_000L, List(18) { JamLog.Line("Aria", false, "hi $it", it.toLong()) })
        assertEquals("Jam · 42 min · 18 messages", log.summary)
        assertEquals(log, JamLog.fromJson(org.json.JSONObject(log.toJson().toString())))
        assertEquals("Jam · 1 min · 1 message", log.copy(endedAt = 5_000, lines = log.lines.take(1)).summary)
    }

    @Test
    fun storeKeepsLogsPerChat() = kotlinx.coroutines.runBlocking {
        val store = JamLogStore.Memory()
        store.add(JamLog("1", "@a", "", 0, 1, emptyList()))
        store.add(JamLog("2", "group", "", 0, 1, emptyList()))
        assertEquals(listOf("1"), store.forChat("@a").first().map { it.id })
        store.remove("1")
        assertEquals(emptyList<String>(), store.forChat("@a").first().map { it.id })
    }
}
