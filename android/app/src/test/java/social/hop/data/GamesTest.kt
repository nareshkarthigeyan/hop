package social.hop.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** chat lane (#104): every phone checks every move against the same rules. */
class GamesTest {
    private fun mv(who: String, at: Int) = who to JSONObject().put("at", at)

    @Test
    fun ticTacToeWinAndIllegalMovesIgnored() {
        val s = GridState.play(
            GameType.TTT, "ana",
            listOf(
                mv("ben", 4), // not ben's turn: ignored
                mv("ana", 0),
                mv("ana", 1), // ana twice: ignored
                mv("ben", 0), // taken: ignored
                mv("ben", 4),
                mv("ana", 1),
                mv("ben", 8),
                mv("ana", 2), // 0,1,2
                mv("ben", 5), // over: ignored
            ),
        )
        assertEquals(listOf("ana", "ben"), s.players)
        assertEquals(1, s.winner)
        assertEquals(listOf(0, 1, 2), s.line)
        assertTrue(s.over)
        assertEquals(0, s.turn)
        assertEquals(5, s.moves)
        assertEquals(0, s.cells[5])
    }

    @Test
    fun theSecondSideGoesToTheFirstOtherPlayer() {
        val s = GridState.play(GameType.TTT, "ana", listOf(mv("ana", 4), mv("cy", 0), mv("ben", 1), mv("ana", 8)))
        assertEquals(listOf("ana", "cy"), s.players)
        assertEquals("ben is not playing", 0, s.cells[1])
        assertTrue(s.canMove("cy"))
        assertFalse(s.canMove("ben"))
        // Before anyone answers, anyone but the starter may take the second side.
        val open = GridState.play(GameType.TTT, "ana", listOf(mv("ana", 4)))
        assertTrue(open.canMove("ben") && open.canMove("cy") && !open.canMove("ana"))
        assertNull(open.player(2))
    }

    @Test
    fun ticTacToeDraw() {
        // X O X / X O O / O X X
        val order = listOf(0, 1, 2, 4, 3, 5, 7, 6, 8)
        val s = GridState.play(GameType.TTT, "a", order.mapIndexed { i, c -> mv(if (i % 2 == 0) "a" else "b", c) })
        assertTrue(s.draw)
        assertEquals(0, s.winner)
    }

    @Test
    fun connectFourDropsAndWinsDiagonally() {
        // Columns: a plays 0,1,2,3 rising diagonally with b filling underneath.
        val cols = listOf(0, 1, 1, 2, 2, 3, 2, 3, 3, 6, 3)
        val s = GridState.play(GameType.C4, "a", cols.mapIndexed { i, c -> mv(if (i % 2 == 0) "a" else "b", c) })
        assertEquals(1, s.winner)
        assertEquals(4, s.line.size)
        // The first disc landed on the bottom row.
        assertEquals(1, s.cells[5 * 7 + 0])
    }

    @Test
    fun connectFourFullColumnAndBadColumnsIgnored() {
        val six = (0 until 6).map { mv(if (it % 2 == 0) "a" else "b", 0) }
        val s = GridState.play(GameType.C4, "a", six + mv("a", 0) + mv("a", 7) + mv("a", -1) + mv("a", 3))
        assertEquals(7, s.moves)
        assertEquals(1, s.cells[5 * 7 + 3])
        assertEquals(-1, s.target(0))
    }

    @Test
    fun cardsRoundTrip() {
        for (t in GameType.entries) {
            val c = GameCard(t, day = 20_000, seed = 42)
            assertEquals(t, GameCard.decode(c.encode())!!.type)
        }
        assertEquals(20_000L, GameCard.decode(GameCard(GameType.WORDS, day = 20_000).encode())!!.day)
        assertNull(GameCard.decode("""{"g":"go"}"""))
        assertNull(GameCard.decode("nope"))
        assertTrue(GameType.TTT.fallback("Maya").startsWith("Maya started a game of tic-tac-toe\n"))
    }

    @Test
    fun pairScoreAndStreak() {
        val zone = ZoneId.of("Asia/Kolkata")
        fun at(day: Int) = LocalDateTime.of(2026, 12, day, 12, 0).atZone(zone).toInstant().toEpochMilli()
        val results = listOf(GameResult("me", at(8)), GameResult("you", at(9)), GameResult(null, at(10)), GameResult("me", at(10)))
        val s = GameStats.score(results, "me", at(11), zone)
        assertEquals(GameStats.Score(2, 1, 1, 3), s)
        // Nothing yesterday or today: no streak.
        assertEquals(0, GameStats.score(results, "me", at(13), zone).streakDays)
    }
}

class HopWordsTest {
    private fun g(who: String, w: String) = who to JSONObject().put("w", w)

    @Test
    fun theWordListIsClean() {
        assertTrue(HopWords.ANSWERS_V1.size >= 300)
        assertTrue(HopWords.ANSWERS_V1.all { it.length == 5 && it.all { c -> c in 'a'..'z' } })
        assertEquals(HopWords.ANSWERS_V1.size, HopWords.ANSWERS_V1.toSet().size)
    }

    @Test
    fun sameWordForEveryoneEachDay() {
        GameContent.install(GameContentTest::assetBytes)
        val d = LocalDate.of(2026, 12, 11)
        for (content in listOf(1, 2)) {
            assertEquals(HopWords.wordFor(d, content), HopWords.wordFor(LocalDate.of(2026, 12, 11), content))
            // A month of words without a repeat.
            val month = (0L until 30L).map { HopWords.wordFor(d.plusDays(it), content)!! }
            assertEquals(30, month.toSet().size)
            // Every word of the day is one of that content's answers.
            month.forEach { assertTrue(it, it in HopWords.answers(content)!!) }
        }
        // The puzzle number is shared, so "#345" means the same day to everyone.
        assertEquals(345L, HopWords.number(d))
        // The two content sets have different words for a day, which is why a card names one.
        assertNotEquals(HopWords.wordFor(d, 1), HopWords.wordFor(d, 2))
    }

    @Test
    fun aContentThisAppDoesNotHaveHasNoWord() {
        val d = LocalDate.of(2026, 12, 11)
        assertNull(HopWords.wordFor(d, 3))
        assertNull(HopWords.answers(3))
        GameContent.install { null }
        assertNull(HopWords.wordFor(d, 2))
        // Content 1 is in the code, so it never depends on an asset.
        assertEquals("token", HopWords.wordFor(d, 1))
        // And no guess counts in a game whose word the app does not have.
        assertTrue(HopWords.play(d, 2, listOf(g("a", "crane"))).isEmpty())
    }

    @Test
    fun contentTwoTurnsAwayAGuessThatIsNotAWord() {
        GameContent.install(GameContentTest::assetBytes)
        // Five letters that are not a word: content 2 refuses them, content 1 always took them.
        for (nonsense in listOf("zzzzz", "qwrtp", "aeiou", "xkcdq")) {
            assertNull(nonsense, HopWords.valid(nonsense, 2))
            assertEquals(nonsense, nonsense, HopWords.valid(nonsense, 1))
        }
        // Real words both accept, however they were typed.
        for (word in listOf("crane", "slate", "pizza", "QUIRK", "  Token  ")) {
            assertEquals(word, word.trim().lowercase(), HopWords.valid(word, 2))
            assertEquals(word, word.trim().lowercase(), HopWords.valid(word, 1))
        }
        // Wrong length or not letters: neither takes it.
        for (bad in listOf("", "four", "sixsix", "sl4te", "cran-", "кране", "crane ё")) {
            assertNull(bad, HopWords.valid(bad, 1))
            assertNull(bad, HopWords.valid(bad, 2))
        }
        // An unknown content takes nothing at all.
        assertNull(HopWords.valid("crane", 3))
    }

    @Test
    fun aGuessTheContentRefusesNeverCostsATry() {
        GameContent.install(GameContentTest::assetBytes)
        val d = LocalDate.of(2026, 12, 11)
        val answer = HopWords.wordFor(d, 2)!!
        // A peer that sends nonsense on a content-2 card changes nobody's board.
        val players = HopWords.play(d, 2, listOf(g("a", "zzzzz"), g("a", "crane"), g("a", answer)))
        assertEquals(listOf("crane", answer), players.getValue("a").guesses)
        assertTrue(players.getValue("a").solved)
        // On a content-1 card the same records replay as they always did, nonsense included,
        // so an older app and this one still agree.
        val old = HopWords.play(d, 1, listOf(g("a", "zzzzz"), g("a", "crane")))
        assertEquals(listOf("zzzzz", "crane"), old.getValue("a").guesses)
    }

    @Test
    fun scoringCountsRepeatedLettersOnce() {
        assertEquals(listOf(2, 2, 2, 2, 2), HopWords.score("crane", "crane").toList())
        assertEquals(listOf(0, 0, 0, 0, 0), HopWords.score("dutch", "foamy").toList())
        // "speed" vs "abide": one e is yellow, the other grey; d is yellow.
        assertEquals(listOf(0, 0, 1, 0, 1), HopWords.score("speed", "abide").toList())
        // A repeated guess letter is yellow only as often as the word has it left over.
        assertEquals(listOf(0, 0, 0, 0, 2), HopWords.score("eerie", "cache").toList())
        assertEquals(listOf(1, 0, 1, 0, 2), HopWords.score("eerie", "there").toList())
    }

    @Test
    fun playStopsWhenSolvedOrOutOfTries() {
        val d = LocalDate.of(2026, 12, 11)
        val answer = HopWords.wordFor(d, 1)!!
        val other = HopWords.ANSWERS_V1.first { it != answer }
        val moves = listOf(g("a", other), g("a", "x1!!z"), g("a", answer), g("a", other)) + (0 until 8).map { g("b", other) }
        val p = HopWords.play(d, 1, moves)
        assertTrue(p.getValue("a").solved)
        assertEquals(2, p.getValue("a").guesses.size)
        assertEquals("2/6", p.getValue("a").result)
        assertFalse(p.getValue("b").solved)
        assertEquals(6, p.getValue("b").guesses.size)
        assertEquals("X/6", p.getValue("b").result)
        assertEquals(listOf("a", "b"), HopWords.ranking(p.values).map { it.feed })
        val share = HopWords.share(d, answer, p.getValue("a"))
        assertTrue(share.startsWith("Hop Words #345 2/6\n"))
        assertTrue(share.lines().last() == "🟩🟩🟩🟩🟩")
    }
}

class TriviaTest {
    @org.junit.Before
    fun installTheBundledBank() = GameContent.install(GameContentTest::assetBytes)

    @Test
    fun theSameRoundForTheSameSeed() {
        for (content in listOf(1, 2)) {
            val bank = if (content == 1) Trivia.BANK_V1 else GameContent.triviaBank()!!.questions
            val a = Trivia.round(42, content)!!
            assertEquals(a, Trivia.round(42, content))
            assertEquals(Trivia.ROUND, a.size)
            assertEquals(Trivia.ROUND, a.map { it.q }.toSet().size)
            a.forEach { q -> assertEquals(4, q.choices.size); assertTrue(q.answer in 0..3) }
            // The right answer survives the shuffle.
            a.forEach { q -> assertEquals(bank.first { it.q == q.q }.choices[0], q.choices[q.answer]) }
        }
        // The two content sets ask different questions, which is why a card names one.
        assertNotEquals(Trivia.round(42, 1), Trivia.round(42, 2))
    }

    @Test
    fun aContentTwoRoundIsTwoEasyTwoMediumAndOneHard() {
        val bank = GameContent.triviaBank()!!
        val easy = bank.easy.map { bank.questions[it].q }.toSet()
        val medium = bank.medium.map { bank.questions[it].q }.toSet()
        val hard = bank.hard.map { bank.questions[it].q }.toSet()
        for (seed in listOf(0L, 3L, 42L, -11L, 987654321L)) {
            val qs = Trivia.round(seed, 2)!!.map { it.q }
            assertEquals("seed $seed", listOf(true, true, true, true, true), qs.mapIndexed { i, q -> q in listOf(easy, easy, medium, medium, hard)[i] })
        }
    }

    @Test
    fun aContentThisAppDoesNotHaveHasNoRound() {
        assertNull(Trivia.round(42, 3))
        assertNull(Trivia.round(42, 0))
        // And content 2 with nothing to read from: the card shows its text instead.
        GameContent.install { null }
        assertNull(Trivia.round(42, 2))
        // Content 1 is in the code, so it never depends on an asset.
        assertEquals(Trivia.ROUND, Trivia.round(42, 1)!!.size)
    }

    @Test
    fun firstAnswerCountsAndScores() {
        val round = Trivia.round(7, 1)!!
        val right = round.mapIndexed { i, q -> "a" to JSONObject().put("q", i).put("a", q.answer) }
        val moves = listOf("a" to JSONObject().put("q", 0).put("a", (round[0].answer + 1) % 4)) + right +
            listOf("b" to JSONObject().put("q", 9).put("a", 0), "b" to JSONObject().put("q", 1).put("a", 7), "b" to JSONObject().put("q", 2).put("a", round[2].answer))
        val p = Trivia.play(moves)
        assertEquals(4, p.getValue("a").score(round))
        assertTrue(p.getValue("a").done)
        assertEquals(1, p.getValue("b").score(round))
        assertEquals(0, p.getValue("b").next)
        assertFalse(p.getValue("b").done)
    }
}
