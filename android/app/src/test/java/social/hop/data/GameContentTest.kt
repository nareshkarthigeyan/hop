package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The bundled content: that it ships, that it reads, and that it stays what the cards promise.
 * A plain unit test has no Android `Context`, so the reader here comes off the filesystem; the
 * desktop side of the same seam is checked by `GameContentDesktopTest`.
 */
class GameContentTest {

    @Before
    fun installTheAssetsFromDisk() = GameContent.install(::assetBytes)

    @Test
    fun theThreeFilesShipAndRead() {
        val bank = GameContent.triviaBank()!!
        assertEquals(4_494, bank.questions.size)
        assertEquals(11_423, GameContent.validGuesses()!!.size)
        assertEquals(2_035, GameContent.answers()!!.size)
        // The difficulties the mixed round picks from, in file order.
        assertEquals(1_431, bank.easy.size)
        assertEquals(2_068, bank.medium.size)
        assertEquals(995, bank.hard.size)
        assertEquals(bank.questions.size, bank.easy.size + bank.medium.size + bank.hard.size)
    }

    @Test
    fun everyQuestionHasFourChoicesWithTheRightAnswerFirst() {
        val bank = GameContent.triviaBank()!!
        bank.questions.forEach { q ->
            assertEquals(q.q, 4, q.choices.size)
            assertEquals(q.q, 0, q.answer)
            assertEquals(q.q, 4, q.choices.toSet().size)
            assertTrue(q.q, q.q.isNotBlank() && q.choices.none { it.isBlank() })
        }
        // Hop's own forty come first, so a player who had them keeps them.
        assertEquals(Trivia.BANK_V1.map { it.q }, bank.questions.take(40).map { it.q })
        assertEquals(Trivia.BANK_V1.map { it.choices }, bank.questions.take(40).map { it.choices })
    }

    @Test
    fun noQuestionIsAskedTwice() {
        val qs = GameContent.triviaBank()!!.questions.map { it.q }
        assertEquals(qs.size, qs.toSet().size)
    }

    @Test
    fun bothWordListsAreFiveLetterWordsWithNoRepeats() {
        val valid = GameContent.validGuesses()!!
        val answers = GameContent.answers()!!
        assertEquals(answers.size, answers.toSet().size)
        (valid + answers).forEach { w ->
            assertEquals(w, HopWords.LENGTH, w.length)
            assertTrue(w, w.all { it in 'a'..'z' })
        }
    }

    @Test
    fun everyAnswerIsAWordTheGameWouldAccept() {
        // Otherwise the day's word could not be typed in.
        val valid = GameContent.validGuesses()!!
        GameContent.answers()!!.forEach { assertTrue(it, it in valid) }
        // And every word of the frozen list is still a word content 2 accepts, so a player who
        // learned the old answers can still type them.
        HopWords.ANSWERS_V1.forEach { assertTrue(it, it in valid) }
    }

    @Test
    fun theAnswersAreSortedSoAPhoneNeverReordersThem() {
        // The word of the day is an index into this list: its order is part of the content.
        assertEquals(GameContent.answers()!!.sorted(), GameContent.answers())
    }

    @Test
    fun contentThatCannotBeReadIsNullRatherThanEmpty() {
        GameContent.install { null }
        assertNull(GameContent.triviaBank())
        assertNull(GameContent.answers())
        assertNull(GameContent.validGuesses())
        // An asset that is present but empty counts as unavailable too, not as an empty game.
        GameContent.install { ByteArray(0) }
        assertNull(GameContent.triviaBank())
        assertNull(GameContent.answers())
        assertNull(GameContent.validGuesses())
    }

    @Test
    fun aBrokenLineIsSkippedRatherThanShiftingTheRest() {
        val bank = GameContent.parseTrivia(
            "easy\tCat\tQ1?\ta\tb\tc\td\n" +
                "\n" +
                "medium\tCat\tshort row\ta\tb\n" +
                "wat\tCat\tQ2?\ta\tb\tc\td\n" +
                "hard\tCat\tQ3?\ta\tb\tc\td\n",
        )
        assertEquals(listOf("Q1?", "Q3?"), bank.questions.map { it.q })
        assertEquals(listOf(0), bank.easy)
        assertEquals(emptyList<Int>(), bank.medium)
        assertEquals(listOf(1), bank.hard)
    }

    @Test
    fun parsingWordsTakesFiveLetterLinesOnly() {
        assertEquals(
            listOf("crane", "slate"),
            GameContent.parseWords("crane\n\nCRANE\nfour\nsixsix\nsl4te\n  slate  \n"),
        )
    }

    companion object {
        /**
         * The working directory differs between the `:app` and `:desktop` test tasks, so try both
         * (the same two candidates `ContributorsTest` uses).
         */
        fun assetBytes(path: String): ByteArray? =
            listOf("src/main/assets/$path", "app/src/main/assets/$path")
                .map(::File)
                .firstOrNull { it.exists() }
                ?.readBytes()
    }
}
