package social.hop.ui.mascot

import androidx.compose.ui.graphics.toArgb

/**
 * Hop's mascot: round friends with dot eyes and a small smile, from the Jam logo
 * (ui/jam/JamLogo.kt). Plain data here; [Mascot] draws it and [drawMascot] is the
 * renderer. brand/BRAND.md has the rules (one per screen, never over photos,
 * minimum size).
 */
enum class MascotPose {
    /** Friends side by side, no headphones. */
    Friends,

    /** The Jam look: one headband over everyone, earbuds on the outer ears, the persimmon dot on top. */
    Headphones,

    /** The last friend waves. Onboarding, hello. */
    Waving,

    /** Eyes shut, leaning together, zzz. Offline, can't reach the pub. */
    Sleeping,

    /** Eyes searching left and right. No posts yet, searching. */
    LookingAround,

    /** Happy eyes, big grins, confetti. */
    Celebrating,

    /** Raised brows, a wobbly mouth, a sweat drop. Errors. */
    Worried,

    /** Two friends lean in, arms round each other, a heart. Friend added. */
    Hugging,

    /** One friend and an empty place beside them. No friends yet. */
    Lonely,
}

/** Eye styles. The first six are the ones a default avatar can get. */
enum class MascotEyes { Dots, Happy, Wink, Sleepy, Wide, Glance, Closed, Worried }

/** Mouth styles. The first six are the ones a default avatar can get. */
enum class MascotMouth { Smile, Grin, O, Tongue, Smirk, Cat, Flat, Wobble }

/** Something one head wears. */
enum class MascotAccessory { None, Headphones, Beanie, Cap, Glasses, Sunglasses, Flower, PartyHat, Bandana }

/** Freckles or a blush on the cheeks. */
enum class MascotCheeks { None, Blush, Freckles }

/**
 * How one head looks. Colours are ARGB. [tilt] is in degrees, clockwise.
 * [lookX], [lookY] move the face inside the head (in radii, about ±0.2).
 */
data class MascotHead(
    val color: Long,
    val face: Long,
    val eyes: MascotEyes = MascotEyes.Dots,
    val mouth: MascotMouth = MascotMouth.Smile,
    val tilt: Float = 0f,
    val lookX: Float = 0f,
    val lookY: Float = 0f,
    val cheeks: MascotCheeks = MascotCheeks.None,
    val accessory: MascotAccessory = MascotAccessory.None,
    val accessoryColor: Long = 0xFFFF5B2E,
    /** Blush on the cheeks and the tongue: the theme's in scenes, the default pink on avatars. */
    val blush: Long = MascotHead.BLUSH,
    /** The flower's heart and the party hat's pompom. */
    val sunny: Long = MascotHead.SUNNY,
) {
    companion object {
        val BLUSH: Long = social.hop.ui.theme.DefaultMascotAccents.blush.argbLong()
        val SUNNY: Long = social.hop.ui.theme.DefaultMascotAccents.sunny.argbLong()

        /** Avatars' headphones: the same dark band and persimmon buds in every theme (identity, like the head colours). */
        val HEADPHONE_BAND: Long = 0xFF16171A
        val HEADPHONE_BUDS: Long = 0xFFFF5B2E
    }
}

internal fun androidx.compose.ui.graphics.Color.argbLong(): Long = toArgb().toLong() and 0xFFFFFFFFL

object MascotLimits {
    /** More heads than this collapse into a '+N' disc. */
    const val MAX_HEADS = 7

    /** Heads overlap by a quarter of their width: centres sit 1.5 radii apart. */
    const val SPACING = 1.5f

    /** Below this head radius (dp) faces are simplified and accessories are left off. */
    const val SIMPLE_RADIUS_DP = 12f
}

/** "Looking around" for LookingAround: a pose's name for people. */
val MascotPose.title: String
    get() = name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase().replaceFirstChar { it.uppercase() }
