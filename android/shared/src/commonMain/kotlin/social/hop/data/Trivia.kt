package social.hop.data

import org.json.JSONObject
import social.hop.data.model.FeedId

/**
 * chat lane (#104): a quick trivia round: five questions from Hop's own bundled set (no
 * server), the same five for everyone in the round (picked by the card's seed). Each player's
 * first answer to a question counts.
 *
 * A card says which content set it plays. Content 1 is [BANK_V1], the forty questions frozen in
 * this file; content 2 is the licensed bank in `assets/games` ([GameContent]), five of its 4,494
 * questions at mixed difficulty. Each version's picking is frozen with its bank, because two
 * phones holding one card have to land on the same five questions in the same order.
 */
object Trivia {
    const val ROUND = 5

    /** Content 2's round: this many questions of each difficulty, picked and asked in this order. */
    private const val EASY = 2
    private const val MEDIUM = 2
    private const val HARD = 1

    data class Question(val q: String, val choices: List<String>, val answer: Int)

    private fun q(q: String, answer: String, vararg wrong: String) = Question(q, listOf(answer) + wrong, 0)

    /**
     * Content 1's bank, frozen: the forty questions Hop asked before the licensed bank shipped.
     * Written with the right answer first; [round] shuffles the choices. Cards still name this
     * content, so nothing here may change: a different question is content 3, not an edit.
     */
    val BANK_V1: List<Question> = listOf(
        q("Which planet is closest to the Sun?", "Mercury", "Venus", "Mars", "Earth"),
        q("How many continents are there?", "Seven", "Five", "Six", "Eight"),
        q("What is the largest ocean on Earth?", "Pacific", "Atlantic", "Indian", "Arctic"),
        q("Which gas do plants take in from the air?", "Carbon dioxide", "Oxygen", "Nitrogen", "Helium"),
        q("How many legs does a spider have?", "Eight", "Six", "Ten", "Twelve"),
        q("What is the boiling point of water at sea level?", "100 °C", "90 °C", "110 °C", "120 °C"),
        q("Which is the longest river in Africa?", "Nile", "Congo", "Niger", "Zambezi"),
        q("Who painted the Mona Lisa?", "Leonardo da Vinci", "Michelangelo", "Raphael", "Rembrandt"),
        q("What is the capital of Japan?", "Tokyo", "Kyoto", "Osaka", "Seoul"),
        q("How many sides does a hexagon have?", "Six", "Five", "Seven", "Eight"),
        q("Which is the largest planet in our solar system?", "Jupiter", "Saturn", "Neptune", "Earth"),
        q("What do bees make?", "Honey", "Silk", "Wax paper", "Milk"),
        q("Which animal is known as the king of the jungle?", "Lion", "Tiger", "Elephant", "Gorilla"),
        q("What is the chemical symbol for gold?", "Au", "Ag", "Gd", "Go"),
        q("How many minutes are there in an hour?", "60", "100", "30", "90"),
        q("Which country is home to the kangaroo?", "Australia", "Brazil", "Kenya", "India"),
        q("What is the freezing point of water?", "0 °C", "10 °C", "-10 °C", "4 °C"),
        q("Which instrument has 88 keys?", "Piano", "Guitar", "Violin", "Flute"),
        q("What colour do you get by mixing blue and yellow?", "Green", "Purple", "Orange", "Brown"),
        q("Which is the smallest prime number?", "2", "1", "3", "0"),
        q("What is the hardest natural substance?", "Diamond", "Gold", "Iron", "Granite"),
        q("How many days are there in a leap year?", "366", "365", "364", "360"),
        q("Which planet is known as the Red Planet?", "Mars", "Jupiter", "Venus", "Mercury"),
        q("What is the capital of France?", "Paris", "Lyon", "Marseille", "Nice"),
        q("Which bird is a symbol of peace?", "Dove", "Eagle", "Crow", "Parrot"),
        q("How many players are on a football (soccer) team on the field?", "Eleven", "Ten", "Nine", "Twelve"),
        q("What is the tallest animal?", "Giraffe", "Elephant", "Camel", "Horse"),
        q("Which organ pumps blood around the body?", "Heart", "Lungs", "Liver", "Kidneys"),
        q("What is H2O better known as?", "Water", "Salt", "Hydrogen", "Air"),
        q("Which is the fastest land animal?", "Cheetah", "Lion", "Horse", "Greyhound"),
        q("How many hours are there in a day?", "24", "12", "20", "36"),
        q("Which language has the most native speakers?", "Mandarin Chinese", "English", "Spanish", "Hindi"),
        q("In which country are the pyramids of Giza?", "Egypt", "Mexico", "Peru", "Sudan"),
        q("What is the largest mammal?", "Blue whale", "Elephant", "Giraffe", "Hippo"),
        q("How many strings does a standard guitar have?", "Six", "Four", "Five", "Eight"),
        q("Which shape has three sides?", "Triangle", "Square", "Circle", "Pentagon"),
        q("What is the closest star to Earth?", "The Sun", "Sirius", "Polaris", "Alpha Centauri"),
        q("Which fruit keeps the doctor away, as the saying goes?", "An apple", "A banana", "An orange", "A grape"),
        q("What is the main ingredient of guacamole?", "Avocado", "Tomato", "Pea", "Cucumber"),
        q("How many colours are in a rainbow?", "Seven", "Six", "Five", "Eight"),
    )

    /**
     * The five questions of a round, choices shuffled; the same for every phone with this [seed]
     * and this [content]. Null when [content]'s bank is not available, which leaves the card
     * showing its text rather than asking the wrong questions.
     */
    fun round(seed: Long, content: Int): List<Question>? {
        val r = java.util.Random(seed)
        val bank: List<Question>
        val picks: List<Int>
        when (content) {
            // Content 1 draws its five from forty of one difficulty, so it shuffles the lot.
            1 -> {
                bank = BANK_V1
                picks = shuffled(BANK_V1.indices.toList(), ROUND, r)
            }
            // Content 2 has difficulties, so a round is a mix. The indices are the bank's own,
            // in file order, and the one Random walks picks and then shuffles choices: the whole
            // round is one deterministic sequence from the seed.
            2 -> {
                val b = GameContent.triviaBank() ?: return null
                bank = b.questions
                picks = shuffled(b.easy, EASY, r) + shuffled(b.medium, MEDIUM, r) + shuffled(b.hard, HARD, r)
            }
            else -> return null
        }
        if (picks.size != ROUND) return null
        return picks.map { i ->
            val q = bank[i]
            val order = q.choices.indices.toMutableList().also { java.util.Collections.shuffle(it, r) }
            Question(q.q, order.map { q.choices[it] }, order.indexOf(q.answer))
        }
    }

    private fun shuffled(from: List<Int>, n: Int, r: java.util.Random): List<Int> =
        from.toMutableList().also { java.util.Collections.shuffle(it, r) }.take(n)

    data class Player(val feed: FeedId, val answers: List<Int>, val left: Boolean = false) {
        val done: Boolean get() = left || answers.none { it < 0 }
        fun score(round: List<Question>): Int = answers.indices.count { answers[it] == round[it].answer }
        /** The next question to answer, or -1 when done. */
        val next: Int get() = if (left) -1 else answers.indexOfFirst { it < 0 }
    }

    /** Each player's answers ({"q": 0-4, "a": 0-3}); a question's first answer counts. */
    fun play(moves: List<Pair<FeedId, JSONObject>>): Map<FeedId, Player> {
        val out = LinkedHashMap<FeedId, Player>()
        for ((who, m) in moves) {
            if (GameRecords.isLeave(m)) { // #124: stops their round
                val p = out[who] ?: Player(who, List(ROUND) { -1 })
                if (!p.done) out[who] = p.copy(left = true)
                continue
            }
            val q = m.optInt("q", -1)
            val a = m.optInt("a", -1)
            if (q !in 0 until ROUND || a !in 0..3) continue
            val p = out[who] ?: Player(who, List(ROUND) { -1 })
            if (p.left || p.answers[q] >= 0) continue
            out[who] = p.copy(answers = p.answers.toMutableList().also { it[q] = a })
        }
        return out
    }
}
