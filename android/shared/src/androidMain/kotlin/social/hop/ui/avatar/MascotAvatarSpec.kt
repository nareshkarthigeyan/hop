package social.hop.ui.avatar

import social.hop.ui.mascot.MascotAccessory
import social.hop.ui.mascot.MascotCheeks
import social.hop.ui.mascot.MascotEyes
import social.hop.ui.mascot.MascotHead
import social.hop.ui.mascot.MascotMouth
import social.hop.ui.mascot.faceFor

/**
 * The default avatar: one mascot head, generated from the 32-byte `avatar_seed`.
 * Nothing new goes on the wire, so everyone sees the same face for a person, and
 * the website draws the same one: docs/AVATAR_SPEC.md is the contract and
 * docs/avatar-test-vectors.json the shared test (MascotAvatarSpecTest).
 *
 * Seed bytes are read unsigned; an empty seed reads as zeros.
 *  - b0: colour pair, `b0 % 24` ([PAIRS])
 *  - b1: eyes, `b1 % 6`: dots, happy, wink, sleepy, wide, glance
 *  - b2: mouth, `b2 % 6`: smile, grin, o, tongue, smirk, cat
 *  - b3: tilt in degrees, `b3 % 25 - 12` (-12..12, clockwise)
 *  - b4: position, `b4 % 8`: 0-4 centre, 5 peek from the left, 6 peek from the right, 7 low
 *  - b5: cheeks: below 40 blush, 40..63 freckles, otherwise none
 *  - b6, b7: an accessory when `b6 % 3 == 0` (one in three), then `b7 % 8`:
 *    headphones, beanie, cap, glasses, sunglasses, flower, party hat, bandana
 */
data class MascotAvatarSpec(
    val pair: Int,
    val background: Long,
    val head: Long,
    val face: Long,
    val accessoryColor: Long,
    val eyes: MascotEyes,
    val mouth: MascotMouth,
    val tilt: Int,
    val position: AvatarPosition,
    val cheeks: MascotCheeks,
    val accessory: MascotAccessory,
) {
    /** The head as the mascot renderer draws it (the face turned toward the middle when peeking). */
    fun toHead(): MascotHead = MascotHead(
        color = head,
        face = face,
        eyes = eyes,
        mouth = mouth,
        tilt = tilt.toFloat(),
        lookX = position.lookX,
        lookY = position.lookY,
        cheeks = cheeks,
        accessory = accessory,
        accessoryColor = accessoryColor,
    )

    companion object {
        val EYES = listOf(MascotEyes.Dots, MascotEyes.Happy, MascotEyes.Wink, MascotEyes.Sleepy, MascotEyes.Wide, MascotEyes.Glance)
        val MOUTHS = listOf(MascotMouth.Smile, MascotMouth.Grin, MascotMouth.O, MascotMouth.Tongue, MascotMouth.Smirk, MascotMouth.Cat)
        val ACCESSORIES = listOf(
            MascotAccessory.Headphones, MascotAccessory.Beanie, MascotAccessory.Cap, MascotAccessory.Glasses,
            MascotAccessory.Sunglasses, MascotAccessory.Flower, MascotAccessory.PartyHat, MascotAccessory.Bandana,
        )

        fun from(seed: ByteArray): MascotAvatarSpec {
            fun b(i: Int): Int = if (seed.isEmpty()) 0 else seed[i % seed.size].toInt() and 0xFF
            val pair = PAIRS[b(0) % PAIRS.size]
            val position = when (b(4) % 8) {
                5 -> AvatarPosition.PeekLeft
                6 -> AvatarPosition.PeekRight
                7 -> AvatarPosition.Low
                else -> AvatarPosition.Centre
            }
            val cheeks = when {
                b(5) < 40 -> MascotCheeks.Blush
                b(5) < 64 -> MascotCheeks.Freckles
                else -> MascotCheeks.None
            }
            val accessory = if (b(6) % 3 == 0) ACCESSORIES[b(7) % ACCESSORIES.size] else MascotAccessory.None
            return MascotAvatarSpec(
                pair = b(0) % PAIRS.size,
                background = pair.background,
                head = pair.head,
                face = faceFor(pair.head),
                accessoryColor = pair.accessory,
                eyes = EYES[b(1) % EYES.size],
                mouth = MOUTHS[b(2) % MOUTHS.size],
                tilt = b(3) % 25 - 12,
                position = position,
                cheeks = cheeks,
                accessory = accessory,
            )
        }

        /**
         * Twenty-four curated colour pairs: a pale background tint and a head colour, plus
         * an accessory colour. Checked by MascotAvatarSpecTest: the face (ink or paper,
         * whichever is stronger) is at least 4.5:1 on the head, the head at least 1.6:1 on
         * its background, the accessory at least 2:1 on the head.
         */
        val PAIRS: List<AvatarPair> = listOf(
            AvatarPair("persimmon", 0xFFFFE3D6, 0xFFFF5B2E, 0xFF111214),
            AvatarPair("tangerine", 0xFFFFF1DC, 0xFFF59A23, 0xFF2A4D8F),
            AvatarPair("butter", 0xFFFFF8D6, 0xFFEDB92E, 0xFFD94F30),
            AvatarPair("lime", 0xFFF0F8DC, 0xFF93C23A, 0xFF3E5BA9),
            AvatarPair("mint", 0xFFDDF5EA, 0xFF4CC38A, 0xFF3D2C8D),
            AvatarPair("teal", 0xFFD5F0EE, 0xFF1F9E96, 0xFFFFC857),
            AvatarPair("sky", 0xFFDCEEFF, 0xFF4A9FE8, 0xFF14213D),
            AvatarPair("ocean", 0xFFDCE6F7, 0xFF2F5DA8, 0xFFFF8A5B),
            AvatarPair("indigo", 0xFFE4E2FA, 0xFF5B54D6, 0xFFFFD166),
            AvatarPair("lilac", 0xFFF0E6FA, 0xFFA57FE0, 0xFF2B2D42),
            AvatarPair("plum", 0xFFF5E1EE, 0xFF8E3B78, 0xFFFFC2A8),
            AvatarPair("rose", 0xFFFFE4EA, 0xFFF2708F, 0xFF3D2C8D),
            AvatarPair("coral", 0xFFFFE6E0, 0xFFFF7F66, 0xFF1D4E89),
            AvatarPair("berry", 0xFFFBDDE5, 0xFFC2185B, 0xFFFFE066),
            AvatarPair("forest", 0xFFDFEEDF, 0xFF2E7D4F, 0xFFF4A259),
            AvatarPair("olive", 0xFFEEF0D8, 0xFF8A9A3B, 0xFF6B2D5C),
            AvatarPair("sand", 0xFFF7EFE4, 0xFFD2A57A, 0xFF2E6F95),
            AvatarPair("cocoa", 0xFFF1E4DA, 0xFF7A4E35, 0xFFF6C453),
            AvatarPair("slate", 0xFFE3E8EE, 0xFF5C6B7A, 0xFFFFC857),
            AvatarPair("ink", 0xFFE9E7E3, 0xFF2B2D33, 0xFFFF5B2E),
            AvatarPair("stone", 0xFFEEF1F5, 0xFFAEBBC9, 0xFF2B2D42),
            AvatarPair("peach", 0xFFFFF0E6, 0xFFFF9F6E, 0xFF4B3F72),
            AvatarPair("aqua", 0xFFE0F8FB, 0xFF33BFD3, 0xFFB23A2E),
            AvatarPair("cherry", 0xFFFDE2E1, 0xFFD7263D, 0xFFFAF8F5),
        )
    }
}

/** One of the 24 colour pairs (ARGB). */
data class AvatarPair(val name: String, val background: Long, val head: Long, val accessory: Long)

/**
 * Where the head sits in the avatar square, in units of the square's side, and where
 * its face looks (in head radii). docs/AVATAR_SPEC.md, "Drawing".
 */
enum class AvatarPosition(val x: Float, val y: Float, val lookX: Float, val lookY: Float) {
    Centre(0.5f, 0.57f, 0f, 0f),
    PeekLeft(0.36f, 0.6f, 0.1f, 0f),
    PeekRight(0.64f, 0.6f, -0.1f, 0f),
    Low(0.5f, 0.74f, 0f, -0.08f),
}

/** Head radius as a fraction of the avatar square's side. */
const val AVATAR_HEAD_RADIUS = 0.34f
