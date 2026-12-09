package social.hop.data

/** How a profile's photo grid is laid out. A choice kept on this phone, for every grid it shows. */
enum class PhotoGridStyle(val title: String, val columns: Int, /** Tile width over height; null keeps each photo's own shape. */ val ratio: Float?) {
    /** Tall tiles, like Instagram's grid. */
    Portrait("Portrait", 3, 3f / 4f),
    Square("Square", 3, 1f),
    /** Two bigger columns. */
    Large("Large", 2, 4f / 5f),
    /** Rows that follow each photo's shape; nothing is cropped. */
    Original("Original", 3, null),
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
