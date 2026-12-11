package social.hop.data

/**
 * How a profile's media grid is laid out. The owner chooses it on their own profile; it is kept on their phone and
 * published ([code], PROTOCOL.md "Media grid layout") so everyone else sees their grid the same way.
 */
enum class PhotoGridStyle(
    val title: String,
    val columns: Int,
    /** Tile width over height; null keeps each photo's own shape. */
    val ratio: Float?,
    /** The wire code. Fixed: never renumber. */
    val code: Int,
) {
    /** Tall tiles, like Instagram's grid. */
    Portrait("Portrait", 3, 3f / 4f, 0),
    Square("Square", 3, 1f, 1),
    /** Two bigger columns. */
    Large("Large", 2, 4f / 5f, 2),
    /** Rows that follow each photo's shape; nothing is cropped. */
    Original("Original", 3, null, 3);

    companion object {
        val DEFAULT = Portrait

        /** The style for a published [code]; an unknown code (from a newer app) or none gives the default. */
        fun fromCode(code: Int?): PhotoGridStyle = entries.firstOrNull { it.code == code } ?: DEFAULT
    }
}

/** Widths for one row of the Original layout: each tile as wide as its photo is, so a row has one height. */
object GridRows {
    private const val MIN_ASPECT = 0.6f
    private const val MAX_ASPECT = 1.8f

    fun aspect(width: Int, height: Int): Float =
        (width.toFloat() / height.coerceAtLeast(1)).coerceIn(MIN_ASPECT, MAX_ASPECT)

    /**
     * Weights for the tiles of a row of [aspects], plus one for the empty space that keeps a short last row at
     * about the same height as the full ones (0 when the row is full).
     */
    fun weights(aspects: List<Float>, columns: Int): Pair<List<Float>, Float> {
        if (aspects.isEmpty()) return emptyList<Float>() to 0f
        val mean = aspects.average().toFloat()
        return aspects to (columns - aspects.size).coerceAtLeast(0) * mean
    }
}
