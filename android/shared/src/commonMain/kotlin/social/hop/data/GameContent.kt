package social.hop.data

/**
 * Content 2's bundled lists: the licensed trivia bank and Hop Words' two word lists, shipped as
 * `assets/games/` by `scripts/gamecontent/` and read the first time a content-2 card is played.
 *
 * A file here is frozen. Changing one changes the questions a round asks or the word of the day,
 * which would desync a game two friends already have open, so a new list is a new content version
 * with its own card id and its own version-stamped files, never an edit to these. A test pins each
 * file's SHA-256 to hold that line.
 *
 * The reader is installed once at startup, because `readAsset` needs a `PlatformContext` and the
 * games are reached from code that has none. Installing again replaces the reader and drops what
 * was loaded, which is what a test wants and harmless in the app.
 */
object GameContent {
    const val TRIVIA_ASSET = "games/trivia-v2.tsv"
    const val VALID_ASSET = "games/hopwords-valid-v2.txt"
    const val ANSWERS_ASSET = "games/hopwords-answers-v2.txt"

    /** A trivia bank: its questions, and the indices of each difficulty in file order. */
    data class Bank(
        val questions: List<Trivia.Question>,
        val easy: List<Int>,
        val medium: List<Int>,
        val hard: List<Int>,
    )

    @Volatile private var read: ((String) -> ByteArray?)? = null

    @Volatile private var bank: Bank? = null

    @Volatile private var answers: List<String>? = null

    @Volatile private var valid: Set<String>? = null

    /** Install the asset reader (`PlatformContext::readAsset`) at startup. */
    fun install(read: (String) -> ByteArray?) {
        synchronized(this) {
            this.read = read
            bank = null
            answers = null
            valid = null
        }
    }

    /** The bundled bank, or null when the content is unavailable. */
    fun triviaBank(): Bank? = bank ?: synchronized(this) {
        bank ?: text(TRIVIA_ASSET)?.let(::parseTrivia)?.takeIf { it.questions.isNotEmpty() }?.also { bank = it }
    }

    /** The bundled answers, or null when the content is unavailable. */
    fun answers(): List<String>? = answers ?: synchronized(this) {
        answers ?: text(ANSWERS_ASSET)?.let(::parseWords)?.takeIf { it.isNotEmpty() }?.also { answers = it }
    }

    /** The words a content-2 guess may be, or null when the content is unavailable. */
    fun validGuesses(): Set<String>? = valid ?: synchronized(this) {
        valid ?: text(VALID_ASSET)?.let { parseWords(it).toSet() }?.takeIf { it.isNotEmpty() }?.also { valid = it }
    }

    /**
     * One question per line, tab separated: difficulty, category, question, the right answer,
     * then three wrong ones. Questions keep the file's order, because the card's seed picks them
     * by index and every phone has to land on the same five. A line that isn't a whole record is
     * skipped, so a file that reads at all plays the same everywhere.
     */
    fun parseTrivia(text: String): Bank {
        val questions = ArrayList<Trivia.Question>()
        val easy = ArrayList<Int>()
        val medium = ArrayList<Int>()
        val hard = ArrayList<Int>()
        for (line in text.lineSequence()) {
            val f = line.trimEnd('\r').split('\t')
            if (f.size != 7 || f.any { it.isEmpty() }) continue
            val tier = when (f[0]) {
                "easy" -> easy
                "medium" -> medium
                "hard" -> hard
                else -> continue
            }
            tier += questions.size
            // Written answer first, as the frozen bank is; the round shuffles the choices.
            questions += Trivia.Question(f[2], f.subList(3, 7).toList(), 0)
        }
        return Bank(questions, easy, medium, hard)
    }

    /** One five-letter word per line; anything else is skipped. */
    fun parseWords(text: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { w -> w.length == HopWords.LENGTH && w.all { it in 'a'..'z' } }
        .toList()

    private fun text(path: String): String? = runCatching { read?.invoke(path)?.decodeToString() }.getOrNull()
}
