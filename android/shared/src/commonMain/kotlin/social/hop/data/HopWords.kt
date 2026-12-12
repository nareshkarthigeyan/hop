package social.hop.data

import org.json.JSONObject
import social.hop.data.model.FeedId
import java.time.LocalDate

/**
 * chat lane (#104): Hop Words, the daily five-letter word. Six tries; each letter turns green
 * (right place), yellow (in the word, elsewhere) or grey. Everyone gets the same word on the same
 * day ([wordFor]). In a chat it's a duel: everyone's grid side by side.
 *
 * A card says which content set it plays. Content 1 is [ANSWERS_V1], the 652 words frozen in this
 * file, and takes any five letters as a guess; content 2 is the 2,035 answers in `assets/games`
 * ([GameContent]) and takes only the 11,423 words on its guess list. [EPOCH] and [number] are
 * shared, so "Hop Words #345" is the same puzzle number whichever content a card plays.
 */
object HopWords {
    const val LENGTH = 5
    const val TRIES = 6

    /** Day 1 of Hop Words. */
    val EPOCH: LocalDate = LocalDate.of(2026, 1, 1)

    /**
     * Content 1's answers, frozen: Hop's own list of everyday five-letter words. Cards still name
     * this content, and the word of the day is an index into this list, so nothing here may move.
     */
    val ANSWERS_V1: List<String> = """
        about above acorn actor adapt adult after again agree ahead alarm album alert alike alive allow alone along alpha amber
        amuse angel anger angle angry ankle apple apron arena argue arise armor aroma arrow aside asset atlas attic audio avoid
        awake award aware bacon badge bagel baker basic basil batch beach beard beast begin being bench berry birth black
        blade blame blank blast blaze blend bless blind blink block bloom blown board boast bonus boost booth bound brain brake
        brand brave bread break brick bride brief bring brisk broad brook broom brown brush buddy build bunch burst cabin cable
        camel candy canoe cargo carry catch cause cedar chain chair chalk charm chart chase cheap check cheek cheer chess chest
        chick chief child chili chill choir chord chunk cider civic claim clash class clean clear clerk click cliff climb
        clock close cloth cloud clown coach coast cocoa comet comic coral couch count court cover craft crane crash crate crawl
        crazy cream creek crisp crowd crown crumb crush crust cubic curve cycle daily dairy daisy dance dealt delay dense depth
        diary dizzy dough draft drain drama dream dress dried drift drill drink drive eager eagle early earth easel
        eaten elbow elder empty enjoy enter entry equal error essay event every exact exist extra fable faint fairy faith false
        fancy feast fence ferry fetch fever field fifth fifty fight final flame flash fleet flint float flock flood floor flour
        fluid flute focus foggy force forge forty found frame fresh frost fruit funny fuzzy giant given glass glide globe glove
        grace grade grain grand grape graph grass great green greet grill grind group grove guard guess guest guide habit happy
        harsh haste heart heavy hedge hello hippo hobby honey horse hotel house human humor hurry ideal igloo image index inner
        input irony issue ivory jelly jewel joint jolly juice jumbo kayak kebab knack kneel knife knock koala label large laser
        later laugh layer learn lemon level light lilac limit linen liver llama lobby local lodge lucky lunar lunch magic major
        mango maple march match mayor medal melon mercy merry metal meter midst minor mirth mixer model money month moose motor
        mound mouse mouth movie muddy mural music naive nerve never noble noise north notch novel nurse oasis ocean olive onion
        opera orbit order other otter ought outer owner oxide paint panda panel paper party pasta patch peace peach pearl pedal
        penny perch piano piece pilot pinch pitch pixel pizza place plain plane plant plate plaza plump point polar porch
        pouch power press price pride prime print prize proof proud prune pulse punch puppy queen quest quick quiet quilt quirk
        quote radar radio rainy raise rally ranch range rapid raven reach ready realm relax relay reply rhyme rider ridge rifle
        right river roast robin robot rocky roost rough round route royal rugby ruler rural salad salon sandy sauce scale scarf
        scene scent scoop score scout scrap screw shade shake shape share shark sharp sheep sheet shelf shell shift shine shiny
        shirt shore short shout sight silly since skate skill skirt skull slate sleep slice slide slope smart smell smile smoke
        snack snail snake sneak solar solid solve sonic sound south space spare spark speak spend spice spike spine spoon sport
        spray squad stack staff stage stair stamp stand start state steam steel steep stick still stone stool storm story stove
        straw strip study stuff style sugar sunny super surge swamp sweet swift swing table taste teach thank theme thick thing
        think thorn three throw thumb tiger timer toast today token topic torch total touch tough towel tower track trade trail
        train treat trend trial tribe trick truck truly trunk trust truth tulip tutor twist ultra uncle under unity until upper
        urban usual valid value vapor video vigor visit vital vivid vocal voice wagon waltz watch water whale wheat wheel while
        whisk white whole witty woman world worry worth wrist write yacht yearn yield young youth zebra zesty
    """.trimIndent().split(Regex("\\s+")).filter { it.length == LENGTH && it.all { c -> c in 'a'..'z' } }.distinct()

    /** Days since [EPOCH] (Hop Words #1 is 1 Jan 2026), the same for every content set. */
    fun number(day: LocalDate): Long = java.time.temporal.ChronoUnit.DAYS.between(EPOCH, day) + 1

    /** [content]'s answers, or null when the content is not available. */
    fun answers(content: Int): List<String>? = when (content) {
        1 -> ANSWERS_V1
        2 -> GameContent.answers()
        else -> null
    }

    /**
     * The word for [day] in [content]: the same everywhere, stepping through that content's list
     * in a fixed shuffle. Null when the content is not available, which leaves the card showing
     * its text rather than scoring guesses against some other list's word.
     */
    fun wordFor(day: LocalDate, content: Int): String? {
        val list = answers(content) ?: return null
        return list[Math.floorMod(number(day) * 7919L + 104729L, list.size.toLong()).toInt()]
    }

    /** A guess is five letters, a-z. */
    fun clean(guess: String): String? = guess.trim().lowercase().takeIf { it.length == LENGTH && it.all { c -> c in 'a'..'z' } }

    /**
     * The guess [content] accepts, or null. Content 1 takes any five a-z letters, which is what
     * it has always taken: an old app and a new one have to replay a content-1 game's recorded
     * guesses to the same board, so this stays as loose as it was. Content 2 also asks that the
     * word be one of its 11,423, so "zzzzz" is turned away before it costs a try.
     */
    fun valid(guess: String, content: Int): String? {
        val w = clean(guess) ?: return null
        return when (content) {
            1 -> w
            2 -> GameContent.validGuesses()?.let { list -> w.takeIf { it in list } }
            else -> null
        }
    }

    /** 2 green, 1 yellow, 0 grey per letter, counting repeated letters only as often as they occur. */
    fun score(guess: String, answer: String): IntArray {
        val out = IntArray(LENGTH)
        val left = HashMap<Char, Int>()
        for (i in 0 until LENGTH) {
            if (guess[i] == answer[i]) out[i] = 2 else left[answer[i]] = (left[answer[i]] ?: 0) + 1
        }
        for (i in 0 until LENGTH) {
            if (out[i] == 2) continue
            val n = left[guess[i]] ?: 0
            if (n > 0) {
                out[i] = 1
                left[guess[i]] = n - 1
            }
        }
        return out
    }

    data class Player(val feed: FeedId, val guesses: List<String>, val solved: Boolean, val left: Boolean = false) {
        val done: Boolean get() = solved || left || guesses.size >= TRIES
        /** "3/6", "X/6" when out of tries, "left" when they left the game. */
        val result: String get() = if (solved) "${guesses.size}/$TRIES" else if (left) "left" else if (done) "X/$TRIES" else "${guesses.size}/$TRIES"
    }

    /**
     * Each player's guesses ({"w": word}), up to six, stopping once solved. A guess [content]
     * would not accept is ignored, so every phone replaying the same records lands on the same
     * board whatever a peer sent.
     */
    fun play(day: LocalDate, content: Int, moves: List<Pair<FeedId, JSONObject>>): Map<FeedId, Player> {
        val answer = wordFor(day, content) ?: return emptyMap()
        val out = LinkedHashMap<FeedId, Player>()
        for ((who, m) in moves) {
            if (GameRecords.isLeave(m)) { // #124: stops their round
                val p = out[who] ?: Player(who, emptyList(), false)
                if (!p.done) out[who] = p.copy(left = true)
                continue
            }
            val w = valid(m.optString("w"), content) ?: continue
            val p = out[who] ?: Player(who, emptyList(), false)
            if (p.done) continue
            out[who] = p.copy(guesses = p.guesses + w, solved = w == answer)
        }
        return out
    }

    /**
     * "Hop Words #345 3/6" and the emoji grid, to post in a chat. Takes the [answer] the board
     * was played against rather than a content version, so what is shared is always the grid the
     * player is looking at.
     */
    fun share(day: LocalDate, answer: String, p: Player): String {
        val grid = p.guesses.joinToString("\n") { g -> score(g, answer).joinToString("") { s -> listOf("⬜", "🟨", "🟩")[s] } }
        return "Hop Words #${number(day)} ${p.result}\n$grid"
    }

    /** The board: solved first, fewest guesses first, then the rest by progress. */
    fun ranking(players: Collection<Player>): List<Player> =
        players.sortedWith(compareBy<Player>({ !it.solved }, { it.left }, { if (it.solved) it.guesses.size else -it.guesses.size }, { it.feed }))
}
