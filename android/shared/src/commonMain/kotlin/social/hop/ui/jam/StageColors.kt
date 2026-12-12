package social.hop.ui.jam

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * The Jam stage's head colours: each listener's mascot head colour, from the avatar spec
 * (docs/AVATAR_SPEC.md in the mascot lane, #115): colour pair `b0 % 24` of the avatar seed, its
 * Head column; the face in ink or paper, whichever has the higher WCAG contrast (ink on a tie).
 *
 * A copy of the spec's table so the stage matches the mascot avatars before that lane merges.
 * Once it has, use the mascot generator's colours instead of this file.
 */
object StageColors {
    val INK = Color(0xFF111214)
    val PAPER = Color(0xFFFAF8F5)

    /** The 24 pairs' head colours, in the spec's order. */
    val HEADS: List<Color> = listOf(
        0xFFFF5B2E, 0xFFF59A23, 0xFFEDB92E, 0xFF93C23A, 0xFF4CC38A, 0xFF1F9E96,
        0xFF4A9FE8, 0xFF2F5DA8, 0xFF5B54D6, 0xFFA57FE0, 0xFF8E3B78, 0xFFF2708F,
        0xFFFF7F66, 0xFFC2185B, 0xFF2E7D4F, 0xFF8A9A3B, 0xFFD2A57A, 0xFF7A4E35,
        0xFF5C6B7A, 0xFF2B2D33, 0xFFAEBBC9, 0xFFFF9F6E, 0xFF33BFD3, 0xFFD7263D,
    ).map { Color(it) }

    /** The colour pair of [seed] (the profile's avatar seed): its first byte, unsigned, mod 24. */
    fun pair(seed: ByteArray): Int = if (seed.isEmpty()) 0 else (seed[0].toInt() and 0xFF) % HEADS.size

    fun head(seed: ByteArray): Color = HEADS[pair(seed)]

    /** Ink or paper on [head], whichever contrasts more (WCAG); ink wins a tie. */
    fun face(head: Color): Color = if (contrast(INK, head) >= contrast(PAPER, head)) INK else PAPER

    fun contrast(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return if (la > lb) la / lb else lb / la
    }
}
