package social.hop.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a friend's phone makes of a card, whichever Hop it runs. The card's `"g"` carries the
 * content version, because that is the only part an older app rejects: everything else it reads
 * with `optLong`/`optString`, so it would ignore a bare version field and play its own content.
 */
class GameCardWireTest {

    /**
     * 0.9.1's `GameCard.decode`, as far as the id goes: it looks `"g"` up in the five game ids it
     * knows and gives up on a miss. Every other field it reads with an `opt*` call, so an unknown
     * `"v"` changes nothing there. This is the whole point of putting the version in the id: a
     * card it cannot read falls through to the plain text bubble, which ends in "Update Hop to
     * play", instead of being played with a different word or different questions.
     */
    private fun decode091(data: String): String? {
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        return listOf("ttt", "c4", "words", "trivia", "chess").firstOrNull { it == o.optString("g") }
    }

    /** A card carrying only the field its game puts on the wire, so it round-trips as itself. */
    private fun card(type: GameType, content: Int) = when (type) {
        GameType.WORDS -> GameCard(type, day = 20_433L, content = content)
        GameType.TRIVIA -> GameCard(type, seed = 99L, content = content)
        GameType.CHESS -> GameCard(type, creatorWhite = false, perMove = ChessGame.DAY, content = content)
        else -> GameCard(type, content = content)
    }

    @Test
    fun contentOneCardsAreWhatOlderAppsAlreadySend() {
        for (type in GameType.entries) {
            val json = card(type, 1).encode()
            assertEquals(type.id, JSONObject(json).optString("g"))
            // No version field at all, so the card is byte for byte what it has always been.
            assertTrue(json, !JSONObject(json).has("v"))
            assertEquals(type.id, decode091(json))
            assertEquals(card(type, 1), GameCard.decode(json))
        }
    }

    @Test
    fun contentTwoCardsCarryTheirVersionInTheIdAndInV() {
        assertEquals("words2", JSONObject(card(GameType.WORDS, 2).encode()).optString("g"))
        assertEquals("trivia2", JSONObject(card(GameType.TRIVIA, 2).encode()).optString("g"))
        assertEquals(2, JSONObject(card(GameType.WORDS, 2).encode()).optInt("v"))
        assertEquals(2, JSONObject(card(GameType.TRIVIA, 2).encode()).optInt("v"))
        // The rest of the card is unchanged, so an id is the only thing that had to be learned.
        assertEquals(setOf("g", "v", "day"), JSONObject(card(GameType.WORDS, 2).encode()).keys().asSequence().toSet())
        assertEquals(setOf("g", "v", "seed"), JSONObject(card(GameType.TRIVIA, 2).encode()).keys().asSequence().toSet())
    }

    @Test
    fun bothContentVersionsRoundTrip() {
        for (content in listOf(1, 2)) {
            for (type in listOf(GameType.WORDS, GameType.TRIVIA)) {
                val c = card(type, content)
                assertEquals(c, GameCard.decode(c.encode()))
            }
        }
        // And the games that have no content stay at 1.
        for (type in listOf(GameType.TTT, GameType.C4, GameType.CHESS)) {
            assertEquals(1, GameCard.decode(GameCard(type).encode())!!.content)
        }
    }

    @Test
    fun theCardsHopStartsTodayPlayTheNewestContentItHas() {
        assertEquals(2, GameCard.newContent(GameType.WORDS))
        assertEquals(2, GameCard.newContent(GameType.TRIVIA))
        // The three games that have no content stay where they are.
        assertEquals(1, GameCard.newContent(GameType.TTT))
        assertEquals(1, GameCard.newContent(GameType.C4))
        assertEquals(1, GameCard.newContent(GameType.CHESS))
        // So of the cards Hop starts now, the two with content read as unknown on 0.9.1 and the
        // other three are exactly what that version already sends.
        for (type in GameType.entries) {
            val json = card(type, GameCard.newContent(type)).encode()
            if (GameCard.newContent(type) > 1) assertNull(json, decode091(json)) else assertEquals(json, type.id, decode091(json))
        }
    }

    @Test
    fun anOlderAppCannotReadAContentTwoCard() {
        // The failure this whole design exists to prevent: 0.9.1 reading a content-2 card as an
        // ordinary one and computing its own five questions, or its own word of the day.
        assertNull(decode091(card(GameType.WORDS, 2).encode()))
        assertNull(decode091(card(GameType.TRIVIA, 2).encode()))
    }

    @Test
    fun aCardFrom091StillReadsAsContentOne() {
        // Cards exactly as 0.9.1 writes them, with no "v".
        assertEquals(GameCard(GameType.WORDS, day = 20_433L), GameCard.decode("""{"g":"words","day":20433}"""))
        assertEquals(GameCard(GameType.TRIVIA, seed = 99L), GameCard.decode("""{"g":"trivia","seed":99}"""))
        assertEquals(1, GameCard.decode("""{"g":"words","day":20433}""")!!.content)
        assertEquals(1, GameCard.decode("""{"g":"trivia","seed":99}""")!!.content)
        assertEquals(GameType.TTT, GameCard.decode("""{"g":"ttt"}""")!!.type)
        // Chess builds its card JSON of its own (ChessGame.card); it still reads back.
        val chess = ChessGame.card(creatorWhite = false, perMove = ChessGame.DAY).toString()
        assertEquals(GameCard(GameType.CHESS, creatorWhite = false, perMove = ChessGame.DAY), GameCard.decode(chess))
    }

    @Test
    fun aVersionThatDisagreesWithTheIdIsUnplayable() {
        // The id is the authority, so anything else reads as unplayable and shows its text.
        assertNull(GameCard.decode("""{"g":"trivia2","v":3}"""))
        assertNull(GameCard.decode("""{"g":"trivia2","v":1}"""))
        assertNull(GameCard.decode("""{"g":"words","v":2,"day":20433}"""))
        assertNull(GameCard.decode("""{"g":"words2","v":"two","day":20433}"""))
        assertNull(GameCard.decode("""{"g":"words2","v":true,"day":20433}"""))
        // An id from a later Hop: the same safe outcome, with no version field needed.
        assertNull(GameCard.decode("""{"g":"trivia3"}"""))
        assertNull(GameCard.decode("""{"g":"words3","v":3}"""))
        // A game that has no content cannot be given one.
        assertNull(GameCard.decode("""{"g":"ttt","v":2}"""))
        assertNull(GameCard.decode("""{"g":"ttt2"}"""))
        // And a "v" that agrees is simply redundant, whether it is a number or org.json can read
        // it as one.
        assertEquals(GameCard(GameType.WORDS, day = 20_433L), GameCard.decode("""{"g":"words","v":1,"day":20433}"""))
        assertEquals(2, GameCard.decode("""{"g":"words2","v":"2","day":20433}""")!!.content)
    }

    @Test
    fun moveAndPingRecordsNeverCarryTheContentVersion() {
        // Content never changes a move, so these records stay on the base id and every Hop,
        // and the notification code that reads them, keeps working unchanged.
        assertEquals("words", GameRecords.ping(GameType.WORDS, "ana").optString("g"))
        assertEquals("trivia", GameRecords.leave(GameType.TRIVIA).optString("g"))
        assertEquals(GameType.WORDS, GameType.of("words"))
        assertEquals(GameType.TRIVIA, GameType.of("trivia"))
        assertNull(GameType.of("words2"))
        assertNull(GameType.of("trivia2"))
    }

    @Test
    fun theTwoContentVersionsOfADayAreDifferentGames() {
        // A content-1 and a content-2 Hop Words card for the same day have different answers, so
        // they must never be folded into one game.
        val one = sessionCard("a", GameCard(GameType.WORDS, day = 20_433L, content = 1), ts = 1_000)
        val two = sessionCard("b", GameCard(GameType.WORDS, day = 20_433L, content = 2), ts = 2_000)
        assertTrue(GameSessions.duplicates(listOf(one, two)).isEmpty())
        assertTrue(GameSessions.duplicates(listOf(two, one)).isEmpty())
        assertEquals("a", GameSessions.going(listOf(one, two), GameType.WORDS, 20_433L, 1)?.id)
        assertEquals("b", GameSessions.going(listOf(one, two), GameType.WORDS, 20_433L, 2)?.id)
        assertNotEquals(one.card, two.card)

        // Two cards of the same day and the same content still are one game.
        val alsoTwo = sessionCard("c", GameCard(GameType.WORDS, day = 20_433L, content = 2), ts = 3_000)
        assertEquals(mapOf("c" to "b"), GameSessions.duplicates(listOf(one, two, alsoTwo)))
    }

    private fun sessionCard(id: String, card: GameCard, ts: Long) =
        GameSessions.Card(id, "ana", ts, card, emptyList()) { true }
}
