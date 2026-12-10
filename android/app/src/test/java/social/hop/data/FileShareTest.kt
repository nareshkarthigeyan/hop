package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.data.model.ChatApp
import social.hop.data.model.ChatItem
import social.hop.ui.TestData

/** money lane (#94): every phone reads a file offer, and its answers, the same way. */
class FileShareTest {
    private val ana = TestData.person("ana", "Ana")
    private val ben = TestData.person("ben", "Ben")
    private val id = "ab".repeat(32)
    private val offer = """{"v":1,"id":"$id","n":"notes.pdf","s":2048,"m":"application/pdf","k":1048576,"h":"","r":"","hh":""}"""

    private fun item(vararg extra: ChatApp) = ChatItem(
        id = "m1", author = ana, fromMe = false, ts = 1, text = "Ana sent a file", appCard = MoneyKind.FILE_OFFER,
        apps = listOf(ChatApp(ana.feed, false, 1, 1, MoneyKind.FILE_OFFER, offer)) + extra.toList(),
    )

    private fun answer(by: String, a: String, ts: Long, seq: Long) = ChatApp(by, false, ts, seq, MoneyKind.FILE_ANSWER, """{"a":"$a"}""")

    @Test
    fun readsTheOfferAndTheLatestAnswer() {
        val o = FileShare.offer(item())!!
        assertEquals("notes.pdf", o.name)
        assertEquals(2048L, o.size)
        assertNull(o.answer)
        assertEquals("accept", FileShare.offer(item(answer(ben.feed, "accept", 2, 1)))!!.answer)
        // Done is final, whatever order the records arrive in.
        assertEquals("done", FileShare.offer(item(answer(ben.feed, "done", 3, 2), answer(ben.feed, "accept", 2, 1)))!!.answer)
        // The sender can only cancel; their "accept" means nothing.
        assertNull(FileShare.offer(item(answer(ana.feed, "accept", 2, 2)))!!.answer)
        assertEquals("cancel", FileShare.offer(item(answer(ana.feed, "cancel", 2, 2)))!!.answer)
    }

    @Test
    fun badOffersDontDraw() {
        val bad = item().copy(apps = listOf(ChatApp(ana.feed, false, 1, 1, MoneyKind.FILE_OFFER, """{"id":"short","n":"x","s":1}""")))
        assertNull(FileShare.offer(bad))
        val pathName = item().copy(apps = listOf(ChatApp(ana.feed, false, 1, 1, MoneyKind.FILE_OFFER, offer.replace("notes.pdf", "../etc/passwd"))))
        assertNull(FileShare.offer(pathName))
        // Only the author's own record makes the card.
        val forged = item().copy(apps = listOf(ChatApp(ben.feed, false, 1, 1, MoneyKind.FILE_OFFER, offer)))
        assertNull(FileShare.offer(forged))
    }

    @Test
    fun wordsForTheUi() {
        assertEquals("2.0 KB", FileShare.size(2048).replace("2 KB", "2.0 KB"))
        assertEquals("1.5 MB", FileShare.size(1_572_864))
        assertEquals("about 2 min left", FileShare.eta(100))
        val t = FileTransfer(id, ana.feed, "m1", true, "a", 10_485_760, "", 5_242_880, 1_048_576, FileState.Receiving, false)
        assertEquals("5.0 MB of 10.0 MB · 1.0 MB/s · 5 s left", FileShare.status(t))
        assertEquals("Through a relay", FileShare.path(t))
    }

    @Test
    fun compressionIsMentionedOnlyWhenItSavedSomething() {
        val mb = 1_048_576L
        val done = FileTransfer(id, ana.feed, "m1", true, "server.log", 48 * mb, "text/plain", 48 * mb, 0, FileState.Done, null, wire = 12 * mb)
        assertEquals("Saved · Compressed · sent 12.0 MB of 48.0 MB", FileShare.status(done))
        // Raw (or an older phone), barely smaller, or under a megabyte saved: nothing said.
        assertEquals("Saved", FileShare.status(done.copy(wire = 48 * mb)))
        assertEquals("Saved", FileShare.status(done.copy(wire = 0)))
        assertEquals("Sent", FileShare.status(done.copy(incoming = false, wire = 45 * mb)))
        assertNull(FileShare.compressed(done.copy(size = 2 * mb, done = 2 * mb, wire = mb + mb / 2)))
    }

    @Test
    fun filesSentTogetherGroupUp() {
        fun at(id: String, by: social.hop.data.model.Profile, ts: Long) = item().copy(id = id, author = by, ts = ts, apps = listOf(ChatApp(by.feed, false, ts, 1, MoneyKind.FILE_OFFER, offer)))
        val text = ChatItem(id = "t", author = ana, fromMe = false, ts = 50_000, text = "look")
        val items = listOf(
            at("a1", ana, 0), at("a2", ana, 30_000), // a pair from Ana
            text,
            at("a3", ana, 60_000), at("b1", ben, 70_000), // broken by text, then by Ben
            at("a4", ana, 500_000), at("a5", ana, 520_000), at("a6", ana, 620_000), // a trio within 2 min of each other
            at("a7", ana, 800_000), // more than 2 min after
        ).shuffled(java.util.Random(4))
        val b = FileWords.bursts(items)
        assertEquals(listOf("a1", "a4"), b.keys.toList())
        assertEquals(listOf("a1", "a2"), b["a1"]!!.map { it.id })
        assertEquals(listOf("a4", "a5", "a6"), b["a4"]!!.map { it.id })
    }

    @Test
    fun rowLinesAndDays() {
        val mb = 1_048_576L
        val t = FileTransfer(id, ana.feed, "m1", false, "a.mp4", 100 * mb, "video/mp4", 40 * mb, 3_460_000, FileState.Sending, true)
        assertEquals("Sending · 3.3 MB/s · 18 s left", FileWords.line(t))
        assertEquals("Receiving · 40%", FileWords.line(t.copy(incoming = true, bytesPerSec = 0, state = FileState.Receiving)))
        assertEquals("Saved to Hop files", FileWords.line(t.copy(incoming = true, state = FileState.Done), "Hop files"))
        assertEquals("Paused · 40.0 MB of 100.0 MB", FileWords.line(t.copy(state = FileState.Paused)))
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val now = 1_765_400_000_000L // Wed 10 Dec 2025, 20:53 UTC
        assertEquals("Today", FileWords.day(now - 3_600_000, now, utc))
        assertEquals("Yesterday", FileWords.day(now - 86_400_000, now, utc))
        assertEquals("Sun 7 Dec", FileWords.day(now - 3 * 86_400_000L, now, utc))
        assertEquals("10 Dec 2024", FileWords.day(now - 365 * 86_400_000L, now, utc))
    }

    @Test
    fun kindsForTiles() {
        assertEquals(FileKind.App, FileKind.of("game.apk", "image/jpeg"))
        assertEquals(FileKind.Image, FileKind.of("x", "image/heic"))
        assertEquals(FileKind.Sheet, FileKind.of("budget.xlsx", ""))
        assertEquals(FileKind.Archive, FileKind.of("photos.zip", ""))
        assertEquals(FileKind.Pdf, FileKind.of("t.pdf", ""))
        assertEquals(FileKind.Other, FileKind.of("blob", ""))
    }
}
