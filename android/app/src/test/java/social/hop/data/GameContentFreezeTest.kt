package social.hop.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * The content frozen in code, pinned. Two phones on different Hop versions play the same card,
 * so a question, a word or a card's JSON that drifts silently desyncs a game that looks fine on
 * both screens. Everything here was captured from the shipped code: a failure means the content
 * changed, and content is changed by adding a version, never by editing one.
 */
class GameContentFreezeTest {

    /** What a player sees of a round: the questions, their choices in order, and which is right. */
    private fun fingerprint(round: List<Trivia.Question>) =
        round.joinToString("|") { it.q + ">" + it.choices.joinToString(",") + ">" + it.answer }

    @Test
    fun theTriviaBankIsFrozen() {
        assertEquals(40, Trivia.BANK.size)
        assertEquals(
            listOf(
                "Which planet is closest to the Sun?",
                "How many continents are there?",
                "What is the largest ocean on Earth?",
                "Which gas do plants take in from the air?",
                "How many legs does a spider have?",
                "What is the boiling point of water at sea level?",
                "Which is the longest river in Africa?",
                "Who painted the Mona Lisa?",
                "What is the capital of Japan?",
                "How many sides does a hexagon have?",
                "Which is the largest planet in our solar system?",
                "What do bees make?",
                "Which animal is known as the king of the jungle?",
                "What is the chemical symbol for gold?",
                "How many minutes are there in an hour?",
                "Which country is home to the kangaroo?",
                "What is the freezing point of water?",
                "Which instrument has 88 keys?",
                "What colour do you get by mixing blue and yellow?",
                "Which is the smallest prime number?",
                "What is the hardest natural substance?",
                "How many days are there in a leap year?",
                "Which planet is known as the Red Planet?",
                "What is the capital of France?",
                "Which bird is a symbol of peace?",
                "How many players are on a football (soccer) team on the field?",
                "What is the tallest animal?",
                "Which organ pumps blood around the body?",
                "What is H2O better known as?",
                "Which is the fastest land animal?",
                "How many hours are there in a day?",
                "Which language has the most native speakers?",
                "In which country are the pyramids of Giza?",
                "What is the largest mammal?",
                "How many strings does a standard guitar have?",
                "Which shape has three sides?",
                "What is the closest star to Earth?",
                "Which fruit keeps the doctor away, as the saying goes?",
                "What is the main ingredient of guacamole?",
                "How many colours are in a rainbow?",
            ),
            Trivia.BANK.map { it.q },
        )
        // The choices too, which the question texts alone would not catch.
        assertEquals(
            "1a956e08c26266b12232219219d40d6093fd657d281ed133401071f360214a95",
            sha256(Trivia.BANK.joinToString("|") { it.q + ">" + it.choices.joinToString(",") + ">" + it.answer }),
        )
    }

    @Test
    fun theWordListIsFrozen() {
        assertEquals(652, HopWords.ANSWERS.size)
        assertEquals("about", HopWords.ANSWERS.first())
        assertEquals("zesty", HopWords.ANSWERS.last())
        assertEquals("b21bed821c02ed5b329881b793b7bb401a2c9b40a37523a57bb5b9ac3b7d6ad2", sha256(HopWords.ANSWERS.joinToString(" ")))
    }

    @Test
    fun theWordOfTheDayIsFrozen() {
        assertEquals("skirt", HopWords.wordFor(LocalDate.of(2026, 1, 1)))
        assertEquals("tribe", HopWords.wordFor(LocalDate.of(2026, 1, 2)))
        assertEquals("spike", HopWords.wordFor(LocalDate.of(2026, 6, 15)))
        assertEquals("token", HopWords.wordFor(LocalDate.of(2026, 12, 11)))
        assertEquals("apron", HopWords.wordFor(LocalDate.of(2026, 12, 12)))
        assertEquals("muddy", HopWords.wordFor(LocalDate.of(2027, 3, 1)))
        // Before day 1 and far ahead: the formula wraps either way.
        assertEquals("plate", HopWords.wordFor(LocalDate.of(2025, 12, 31)))
        assertEquals("ivory", HopWords.wordFor(LocalDate.of(2030, 7, 4)))
        // The puzzle number everyone shares.
        assertEquals(1L, HopWords.number(LocalDate.of(2026, 1, 1)))
        assertEquals(345L, HopWords.number(LocalDate.of(2026, 12, 11)))
    }

    @Test
    fun theRoundForASeedIsFrozen() {
        assertEquals(5, Trivia.ROUND)
        assertEquals(
            "In which country are the pyramids of Giza?>Egypt,Mexico,Peru,Sudan>0|Which bird is a symbol of peace?>Dove,Parrot,Crow,Eagle>0|" +
                "What is the hardest natural substance?>Diamond,Iron,Gold,Granite>0|How many continents are there?>Six,Five,Seven,Eight>2|" +
                "Which organ pumps blood around the body?>Heart,Kidneys,Liver,Lungs>0",
            fingerprint(Trivia.round(0L)),
        )
        assertEquals(
            "What is the main ingredient of guacamole?>Pea,Avocado,Tomato,Cucumber>1|How many days are there in a leap year?>365,364,366,360>2|" +
                "What is the capital of France?>Lyon,Marseille,Paris,Nice>2|What is the largest mammal?>Elephant,Blue whale,Hippo,Giraffe>1|" +
                "Which shape has three sides?>Pentagon,Triangle,Circle,Square>1",
            fingerprint(Trivia.round(1L)),
        )
        assertEquals(
            "Which fruit keeps the doctor away, as the saying goes?>An apple,A grape,An orange,A banana>0|How many legs does a spider have?>Eight,Twelve,Six,Ten>0|" +
                "What is the closest star to Earth?>Alpha Centauri,Polaris,Sirius,The Sun>3|What is the tallest animal?>Camel,Horse,Elephant,Giraffe>3|" +
                "How many strings does a standard guitar have?>Four,Eight,Five,Six>3",
            fingerprint(Trivia.round(42L)),
        )
        assertEquals(
            "What is the freezing point of water?>0 °C,-10 °C,4 °C,10 °C>0|What is the hardest natural substance?>Granite,Iron,Diamond,Gold>2|" +
                "Which country is home to the kangaroo?>Australia,Brazil,India,Kenya>0|Which language has the most native speakers?>Hindi,Mandarin Chinese,Spanish,English>1|" +
                "Which organ pumps blood around the body?>Liver,Kidneys,Heart,Lungs>2",
            fingerprint(Trivia.round(-7L)),
        )
        assertEquals(
            "What is the largest ocean on Earth?>Pacific,Arctic,Indian,Atlantic>0|What do bees make?>Honey,Wax paper,Silk,Milk>0|" +
                "How many days are there in a leap year?>365,366,360,364>1|What is the capital of France?>Nice,Lyon,Marseille,Paris>3|" +
                "What is the freezing point of water?>4 °C,0 °C,10 °C,-10 °C>1",
            fingerprint(Trivia.round(1234567890123L)),
        )
        assertEquals(
            "What do bees make?>Milk,Honey,Wax paper,Silk>1|How many hours are there in a day?>20,12,36,24>3|" +
                "Which is the smallest prime number?>2,3,0,1>0|What is the largest ocean on Earth?>Indian,Atlantic,Arctic,Pacific>3|" +
                "How many colours are in a rainbow?>Five,Eight,Six,Seven>3",
            fingerprint(Trivia.round(Long.MAX_VALUE)),
        )
        // java.util.Random seeds from the low 48 bits only, so these two seeds are one round.
        assertEquals(fingerprint(Trivia.round(0L)), fingerprint(Trivia.round(Long.MIN_VALUE)))
    }

    @Test
    fun cardJsonIsFrozen() {
        // The key order is org.json's and differs between Android and this JVM, so the contract a
        // peer app reads is the key set and the values; the strings below are what this surface
        // emitted before the content version existed.
        assertEquals("""{"g":"words","day":20433}""", GameCard(GameType.WORDS, day = 20433L).encode())
        assertEquals("""{"seed":99,"g":"trivia"}""", GameCard(GameType.TRIVIA, seed = 99L).encode())
        assertEquals("""{"g":"ttt"}""", GameCard(GameType.TTT).encode())
        assertEquals("""{"g":"c4"}""", GameCard(GameType.C4).encode())
        assertEquals("""{"cw":false,"g":"chess","tc":86400000}""", GameCard(GameType.CHESS, creatorWhite = false, perMove = ChessGame.DAY).encode())
        assertEquals(setOf("g", "day"), keys(GameCard(GameType.WORDS, day = 20433L).encode()))
        assertEquals(setOf("g", "seed"), keys(GameCard(GameType.TRIVIA, seed = 99L).encode()))
        assertEquals(setOf("g"), keys(GameCard(GameType.TTT).encode()))
        assertEquals(setOf("g"), keys(GameCard(GameType.C4).encode()))
        assertEquals(setOf("g", "cw", "tc"), keys(GameCard(GameType.CHESS).encode()))
    }

    /**
     * The bundled files, byte for byte. A content-2 round is picked by index into the trivia
     * file, and the word of the day is an index into the answers file, so editing one of these
     * changes a game two friends already have open: one phone would score a guess against a
     * different word, or ask a different question, and both screens would look right.
     *
     * This test is meant to fail. New content is a new version: new files, a new card id in
     * `WIRES` and a new entry here. It is never a re-recorded hash.
     */
    @Test
    fun theBundledFilesAreFrozen() {
        assertEquals(
            "48e8b63c847656e2b5c45c71d7a4557112ba27d62934ca335c166907b5457929",
            sha256(GameContentTest.assetBytes(GameContent.TRIVIA_ASSET)!!),
        )
        assertEquals(
            "f0cfd5fc5424c34e1742f53a0eca70c704fe01e0a24e3a99b50828601ff53d5f",
            sha256(GameContentTest.assetBytes(GameContent.VALID_ASSET)!!),
        )
        assertEquals(
            "d9eac8695985c896c2a84f86fe2a72f19ea29330be9e2ec4a43e180203776f3a",
            sha256(GameContentTest.assetBytes(GameContent.ANSWERS_ASSET)!!),
        )
    }

    private fun keys(json: String): Set<String> = org.json.JSONObject(json).keys().asSequence().toSet()

    private fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
