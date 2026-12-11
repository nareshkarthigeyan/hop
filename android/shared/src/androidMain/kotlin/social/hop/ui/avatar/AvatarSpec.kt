package social.hop.ui.avatar

/**
 * The Hop procedural avatar, as data. This is the single reference
 * implementation: the same 32-byte `avatar_seed` must always produce the same
 * picture, on every device, at every size.
 *
 * The picture is a small Bauhaus composition on a unit square: either a 2x2
 * grid of tiles, each holding one primitive (quarter circle, half circle,
 * circle, triangle or nothing), or a single large "hero" figure. Colours come
 * from one of sixteen curated three-colour palettes.
 *
 * Byte usage (seed bytes are read as unsigned):
 *  - b0: palette (mod 16)
 *  - b1: layout; values 0..191 are a grid, 192..255 a hero
 *  - b2: colour roles, a permutation of the palette (mod 6)
 *  - b3: which checkerboard diagonal gets the first background
 *  - b4..b7: per tile, low 3 bits pick the shape, the next 2 bits the rotation,
 *    bit 5 picks the shape colour
 *  - b8: hero variant, b9: hero rotation
 */
data class AvatarSpec(
    val palette: Int,
    /** Background of the whole square (ARGB). */
    val background: Long,
    val shapes: List<AvatarShape>,
) {
    companion object {
        const val SEED_BYTES = 32

        fun from(seed: ByteArray): AvatarSpec {
            fun b(i: Int): Int = if (seed.isEmpty()) 0 else seed[i % seed.size].toInt() and 0xFF

            val paletteIndex = b(0) % PALETTES.size
            val palette = PALETTES[paletteIndex]
            val perm = PERMUTATIONS[b(2) % PERMUTATIONS.size]
            val c0 = palette[perm[0]]
            val c1 = palette[perm[1]]
            val c2 = palette[perm[2]]

            if (b(1) >= 192) {
                return hero(paletteIndex, c0, c1, c2, variant = b(8) % 3, rotation = b(9) % 4)
            }

            val shapes = ArrayList<AvatarShape>(8)
            val flip = b(3) % 2
            var drawn = 0
            for (tile in 0 until 4) {
                val col = tile % 2
                val row = tile / 2
                val diagonal = (col + row + flip) % 2 == 0
                val bg = if (diagonal) c0 else c1
                val other = if (diagonal) c1 else c0
                val byte = b(4 + tile)
                var kind = SHAPE_TABLE[byte and 0x7]
                // Every grid shows at least three figures, so no avatar reads as a flag.
                if (kind == ShapeKind.None && (tile - drawn) >= 1) kind = ShapeKind.Quarter
                if (kind != ShapeKind.None) drawn++
                val rotation = (byte shr 3) and 0x3
                val fg = if ((byte shr 5) and 1 == 0) c2 else other
                val x = col * 0.5f
                val y = row * 0.5f
                shapes += AvatarShape(ShapeKind.Square, x, y, 0.5f, 0, bg, order = tile)
                if (kind != ShapeKind.None) {
                    shapes += AvatarShape(kind, x, y, 0.5f, rotation, fg, order = 4 + tile)
                }
            }
            return AvatarSpec(paletteIndex, c0, shapes)
        }

        private fun hero(palette: Int, c0: Long, c1: Long, c2: Long, variant: Int, rotation: Int): AvatarSpec {
            val shapes = when (variant) {
                // A full-size quarter circle with a small sun in the empty corner.
                0 -> listOf(
                    AvatarShape(ShapeKind.Quarter, 0f, 0f, 1f, rotation, c1, order = 0),
                    AvatarShape(ShapeKind.Circle, cornerX(rotation + 2), cornerY(rotation + 2), 0.5f, 0, c2, order = 1, inset = 0.18f),
                )
                // A half circle rising from one edge, crossed by a smaller one.
                1 -> listOf(
                    AvatarShape(ShapeKind.Half, 0f, 0f, 1f, rotation, c1, order = 0),
                    AvatarShape(ShapeKind.Half, 0.25f, 0.25f, 0.5f, (rotation + 2) % 4, c2, order = 1),
                )
                // Split square with a centred circle.
                else -> listOf(
                    AvatarShape(ShapeKind.Triangle, 0f, 0f, 1f, rotation, c1, order = 0),
                    AvatarShape(ShapeKind.Circle, 0.25f, 0.25f, 0.5f, 0, c2, order = 1),
                )
            }
            return AvatarSpec(palette, c0, shapes)
        }

        private fun cornerX(r: Int): Float = if ((r % 4) == 1 || (r % 4) == 2) 0.5f else 0f
        private fun cornerY(r: Int): Float = if ((r % 4) >= 2) 0.5f else 0f

        private val SHAPE_TABLE = arrayOf(
            ShapeKind.Quarter, ShapeKind.Quarter, ShapeKind.Quarter,
            ShapeKind.Half, ShapeKind.Half,
            ShapeKind.Circle,
            ShapeKind.Triangle,
            ShapeKind.None,
        )

        private val PERMUTATIONS = arrayOf(
            intArrayOf(0, 1, 2), intArrayOf(0, 2, 1), intArrayOf(1, 0, 2),
            intArrayOf(1, 2, 0), intArrayOf(2, 0, 1), intArrayOf(2, 1, 0),
        )

        /** Sixteen curated palettes: a deep tone, a light tone and an accent. */
        val PALETTES: List<LongArray> = listOf(
            longArrayOf(0xFF1F3A5F, 0xFFF2E8D5, 0xFFE4572E), // navy, cream, vermilion
            longArrayOf(0xFF264653, 0xFFE9C46A, 0xFFF4F1EA), // teal, mustard, bone
            longArrayOf(0xFF3D405B, 0xFFE07A5F, 0xFFF2CC8F), // slate, terracotta, sand
            longArrayOf(0xFF2F4858, 0xFF86BBD8, 0xFFF6AE2D), // petrol, sky, marigold
            longArrayOf(0xFF0B3C49, 0xFFEDE6DB, 0xFFC8553D), // deep teal, linen, rust
            longArrayOf(0xFF4A5859, 0xFFF4D6CC, 0xFFF4B860), // graphite, blush, apricot
            longArrayOf(0xFF1B4332, 0xFFD8F3DC, 0xFF74C69D), // forest, mint, sage
            longArrayOf(0xFF5F0F40, 0xFFFB8B24, 0xFFF2E9E4), // plum, tangerine, shell
            longArrayOf(0xFF22223B, 0xFFC9ADA7, 0xFFF2E9E4), // midnight, rose taupe, ivory
            longArrayOf(0xFF355070, 0xFFEAAC8B, 0xFFE56B6F), // denim, peach, coral
            longArrayOf(0xFF2D3142, 0xFFBFC0C0, 0xFFEF8354), // charcoal, silver, orange
            longArrayOf(0xFF3A5A40, 0xFFDAD7CD, 0xFFA3B18A), // moss, stone, olive
            longArrayOf(0xFF6D597A, 0xFFEAAC8B, 0xFFFFF1E6), // mauve, peach, cream
            longArrayOf(0xFF003049, 0xFFFCBF49, 0xFFEAE2B7), // ocean, saffron, parchment
            longArrayOf(0xFF432818, 0xFFFFE6A7, 0xFFBB9457), // espresso, butter, camel
            longArrayOf(0xFF1D3557, 0xFFA8DADC, 0xFFF1FAEE), // ink blue, aqua, frost
        )
    }
}

enum class ShapeKind { Square, Quarter, Half, Circle, Triangle, None }

/**
 * One primitive in unit coordinates. ([x], [y]) is the top-left of the
 * [size]-sided box the primitive lives in. [rotation] is in quarter turns,
 * clockwise. [order] staggers the assembly animation.
 *
 *  - Quarter: a quarter disc of radius [size] centred on one corner of the box
 *    (rotation 0 = top-left corner), filling the box.
 *  - Half: a half disc of diameter [size] on one edge (rotation 0 = flat edge
 *    at the bottom, dome up), filling half the box.
 *  - Circle: a disc inscribed in the box, shrunk by [inset].
 *  - Triangle: the half of the box below one diagonal (rotation 0 = lower left).
 */
data class AvatarShape(
    val kind: ShapeKind,
    val x: Float,
    val y: Float,
    val size: Float,
    val rotation: Int,
    val color: Long,
    val order: Int,
    val inset: Float = 0f,
)
