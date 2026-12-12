package social.hop.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

@Immutable
data class HopColors(
    val background: Color,
    val surface: Color,
    /** Slightly raised fill: inputs, chat bubbles from others, chips. */
    val raised: Color,
    val text: Color,
    val secondary: Color,
    /** Placeholder text and disabled glyphs. */
    val tertiary: Color,
    val hairline: Color,
    val accent: Color,
    val onAccent: Color,
    /** The accent when it has to carry text: persimmon itself is too light on paper. */
    val accentText: Color,
    /** Background of the accent when used as a soft tint (selected rows, own-post marker). */
    val accentSoft: Color,
    val danger: Color,
    val avatarRim: Color,
    val scrim: Color,
    val isDark: Boolean,
    /** Notification type colours: muted, distinct, ≥ 4.5:1 on the background. Icons only, never fills. */
    val kind: KindColors,
    // ---- 0.10 (#98): roles that used to be hard-coded in screens. Defaults keep the old look. ----
    /** Top and bottom bars. Most themes paint them with the page; Desktop paints them blue. */
    val bar: Color = background,
    /** Text and icons on [bar]: ≥ 4.5:1. */
    val onBar: Color = text,
    /** The accent on [bar] (badges, dots): ≥ 3:1 there, with [onAccent] on it at 4.5:1. */
    val barAccent: Color = accent,
    /** My chat bubbles and the text on them (≥ 4.5:1). */
    val bubbleMine: Color = text,
    val onBubbleMine: Color = background,
    /** Other people's chat bubbles and the text on them (≥ 4.5:1). */
    val bubbleTheirs: Color = raised,
    val onBubbleTheirs: Color = text,
    /** Behind video (calls, the Jam player's video, full-screen photos): dark in every theme. */
    val stage: Color = Color(0xFF101112),
    /** Text and icons on [stage] and on photos under a [mediaScrim]. */
    val onStage: Color = Color(0xFFFFFFFF),
    /** The soft dark disc or band laid over photos and video behind [onStage] glyphs. */
    val mediaScrim: Color = Color(0x99111214),
    /** Game pieces, tiles and boards. */
    val game: GameColors = GameColors.default(isDark, surface, accent),
    /** Karma tier chips. */
    val karma: KarmaColors = DefaultKarmaColors,
    /** The mascot's little extras: blush, sweat drops, the sunny confetti and flower hearts. */
    val mascot: MascotAccents = DefaultMascotAccents,
    /** Birthday confetti. */
    val confetti: List<Color> = listOf(accent, Color(0xFF3B82F6), Color(0xFF22C55E), Color(0xFFF59E0B), Color(0xFFEC4899)),
    /** Terminal: handles and timestamps in a monospace face (nothing else changes). */
    val monoMeta: Boolean = false,
) {
    /** The colours for content drawn on [bar]: the same theme with the bar as its page. */
    fun onBarColors(): HopColors = if (bar == background && onBar == text) this else copy(
        background = bar, surface = bar, raised = lerp(bar, onBar, 0.14f), text = onBar,
        // A bar with little headroom (white on Windows blue is 4.5:1) keeps secondary text at full ink.
        secondary = if (contrastRatio(onBar, bar) < 7.0) onBar else lerp(onBar, bar, 0.18f),
        tertiary = lerp(onBar, bar, 0.3f), hairline = lerp(bar, onBar, 0.2f),
        accent = barAccent, accentText = onBar, accentSoft = lerp(bar, barAccent, 0.25f),
    )

    /**
     * The fill behind the selected tab of the desktop's nav rail, which is painted with [bar]
     * (docs/DESKTOP.md). It moves *away* from [onBar], never toward it, so the label and icon
     * keep at least the contrast [onBar] already has on [bar]: a bar with only the 4.5:1 it
     * needs (white on Windows blue) would otherwise drop to 3.5:1 under a lightened fill.
     * Palettes that paint the bar with the page keep the raised fill they have always used.
     */
    fun railSelected(): Color =
        if (bar == background && onBar == text) raised
        else lerp(bar, if (onBar.luminance() > 0.5f) Color(0xFF000000) else Color(0xFFFFFFFF), 0.16f)
}

/**
 * Game colours. Every ink reaches 4.5:1 on its fill (PaletteContrastTest), so letters on
 * Hop Words tiles and trivia answers stay readable in every theme.
 */
@Immutable
data class GameColors(
    /** Connect Four: the two players' discs. */
    val discA: Color,
    val discB: Color,
    /** Hop Words: right letter, right place; trivia: the right answer. */
    val hit: Color,
    val onHit: Color,
    /** Hop Words: right letter, wrong place. */
    val near: Color,
    val onNear: Color,
    /** Hop Words: not in the word. */
    val miss: Color,
    val onMiss: Color,
    /** Trivia: the answer I picked, when it's wrong. */
    val wrong: Color,
    val onWrong: Color,
    /** Chess: the board's two squares, the last move's glow, and the two sides' pieces. */
    val boardLight: Color,
    val boardDark: Color,
    val lastMove: Color,
    val pieceLight: Color,
    val pieceDark: Color,
) {
    companion object {
        private val Base = GameColors(
            discA = Color(0xFFE8453C), discB = Color(0xFFF2B636),
            hit = Color(0xFF2E7D3A), onHit = Color(0xFFFFFFFF),
            near = Color(0xFFE0B21F), onNear = Color(0xFF1C1714),
            miss = Color(0xFF6B6B70), onMiss = Color(0xFFFFFFFF),
            wrong = Color(0xFFC8233A), onWrong = Color(0xFFFFFFFF),
            boardLight = Color(0xFFFFFAF3), boardDark = Color(0xFFF6C3AC),
            lastMove = Color(0xFFF2C94C), pieceLight = Color(0xFFFFFDF8), pieceDark = Color(0xFF1A1513),
        )

        /** Hop's own boards (paper and soft persimmon); other palettes tint the board with their accent. */
        val HopLight = Base
        val HopDark = Base.copy(boardLight = Color(0xFF2B2725), boardDark = Color(0xFF5A3A2E))

        fun default(dark: Boolean, surface: Color, accent: Color): GameColors = Base.copy(
            boardLight = if (dark) lerp(surface, Color(0xFFFFFFFF), 0.08f) else lerp(surface, accent, 0.04f),
            boardDark = lerp(surface, accent, if (dark) 0.3f else 0.3f),
        )
    }
}

/** A karma tier chip: gradient stops (dark to light), its edge, and the ink on top. */
@Immutable
data class TierLook(val stops: List<Color>, val edge: Color, val ink: Color)

@Immutable
data class KarmaColors(val bronze: TierLook, val silver: TierLook, val gold: TierLook, val platinum: TierLook, val diamond: TierLook)

/** Small metallic chips, the same in light and dark: the chips are their own little surfaces. */
val DefaultKarmaColors = KarmaColors(
    // Warm copper.
    bronze = TierLook(listOf(Color(0xFFA0552C), Color(0xFFD08B5B), Color(0xFFF1C49B)), Color(0xFF7A3E1E), Color(0xFF2A1206)),
    // Cool silver.
    silver = TierLook(listOf(Color(0xFF9AA4AF), Color(0xFFD5DBE1), Color(0xFFF6F8FA)), Color(0xFF7D8792), Color(0xFF1C2229)),
    gold = TierLook(listOf(Color(0xFFC08A12), Color(0xFFE9C65C), Color(0xFFFFF1B8)), Color(0xFF9A6C00), Color(0xFF332300)),
    // Pale iridescent: pearl with a blush of pink, mint and lavender.
    platinum = TierLook(listOf(Color(0xFFCFD8E2), Color(0xFFF1E4F3), Color(0xFFDDF3EE), Color(0xFFE9E6FA)), Color(0xFF9AA6B4), Color(0xFF242A35)),
    // Icy blue to violet.
    diamond = TierLook(listOf(Color(0xFF4C7DF0), Color(0xFF8A7BF7), Color(0xFFA9DBFF), Color(0xFFE3F4FF)), Color(0xFF3A5CC4), Color(0xFF0A1233)),
)

/** The mascot's extras. Its heads, faces and headband dot come from [social.hop.ui.mascot.MascotColors]. */
@Immutable
data class MascotAccents(val blush: Color, val sweat: Color, val sunny: Color)

val DefaultMascotAccents = MascotAccents(blush = Color(0xFFFF7A8A), sweat = Color(0xFF8EC5F0), sunny = Color(0xFFFFC857))

@Immutable
data class KindColors(
    val reply: Color,
    val mention: Color,
    val quote: Color,
    val like: Color,
    val repost: Color,
    val follow: Color,
)

val LightKindColors = KindColors(
    reply = Color(0xFF3F6A9C),
    mention = Color(0xFF6E58A8),
    quote = Color(0xFF2F7A72),
    like = Color(0xFFB2465E),
    repost = Color(0xFF3D7F4A),
    follow = Color(0xFF8A6416),
)

val DarkKindColors = KindColors(
    reply = Color(0xFF8EAEDB),
    mention = Color(0xFFB5A3E0),
    quote = Color(0xFF7FC2B8),
    like = Color(0xFFE38FA2),
    repost = Color(0xFF8CC79A),
    follow = Color(0xFFD9B36A),
)

val LightColors = HopColors(
    background = Color(0xFFFAF8F5),
    surface = Color(0xFFFFFFFF),
    raised = Color(0xFFF1EEE9),
    text = Color(0xFF111214),
    secondary = Color(0xFF6B6B70),
    tertiary = Color(0xFFA3A1A0),
    hairline = Color(0xFFE7E4DE),
    accent = Color(0xFFFF5B2E),
    onAccent = Color(0xFF111214),
    accentText = Color(0xFFC2410C),
    accentSoft = Color(0xFFFFEDE6),
    danger = Color(0xFFD7263D),
    avatarRim = Color(0x14111214),
    scrim = Color(0x66111214),
    isDark = false,
    kind = LightKindColors,
    game = GameColors.HopLight,
)

val DarkColors = HopColors(
    background = Color(0xFF0B0B0C),
    surface = Color(0xFF161618),
    raised = Color(0xFF1C1C1F),
    text = Color(0xFFF2F1EE),
    secondary = Color(0xFF8E8E93),
    tertiary = Color(0xFF5A5A5F),
    hairline = Color(0xFF232326),
    accent = Color(0xFFFF6A3D),
    onAccent = Color(0xFF0B0B0C),
    accentText = Color(0xFFFF6A3D),
    accentSoft = Color(0xFF2A1710),
    danger = Color(0xFFFF5A6E),
    avatarRim = Color(0x1FFFFFFF),
    scrim = Color(0x99000000),
    isDark = true,
    kind = DarkKindColors,
    game = GameColors.HopDark,
)

// ---- 0.4: colour palettes -------------------------------------------------------
//
// Every palette keeps every role. Rules (checked by PaletteContrastTest):
// text, secondary, accentText and the kind colours reach WCAG AA (4.5:1) on
// background, surface and raised; onAccent reaches 4.5:1 on accent; the accent
// is a shape colour (3:1 on the background; Hop's own persimmon is the brand
// exception at 2.9:1 on paper, see brand/BRAND.md).

enum class HopPalette(
    val title: String,
    private val lightColors: HopColors?,
    private val darkColors: HopColors?,
) {
    Hop("Hop", LightColors, DarkColors),
    Ocean("Ocean", OceanLight, OceanDark),
    Forest("Forest", ForestLight, ForestDark),
    Plum("Plum", PlumLight, PlumDark),
    Mono("Mono", MonoLight, MonoDark),

    // 0.10 (#98): fun palettes. Some come in one mode only (see [fixedDark]).
    Desktop("Desktop", DesktopLight, DesktopDark),
    Blaze("Blaze", null, BlazeDark),
    Invert("Invert", null, InvertDark),
    Terminal("Terminal", null, TerminalDark),
    GameBoy("Game Boy", GameBoyLight, null),
    Bubblegum("Bubblegum", BubblegumLight, BubblegumDark),
    Vapor("Vapor", null, VaporDark),
    Lemon("Lemon", LemonLight, LemonDark),
    Newsprint("Newsprint", NewsprintLight, null),
    Amoled("AMOLED", null, AmoledDark);

    /** The light version, or the only version of a dark-only palette. */
    val light: HopColors get() = lightColors ?: darkColors!!

    /** The dark version, or the only version of a light-only palette. */
    val dark: HopColors get() = darkColors ?: lightColors!!

    /** True for dark-only palettes, false for light-only ones, null when both exist. */
    val fixedDark: Boolean? get() = when {
        lightColors == null -> true
        darkColors == null -> false
        else -> null
    }

    /** The versions this palette has: light then dark, or just the one. */
    val versions: List<HopColors> get() = listOfNotNull(lightColors, darkColors)

    /** Whether the app is dark with this palette when the user's mode asks for [wanted]. */
    fun isDark(wanted: Boolean): Boolean = fixedDark ?: wanted

    fun colors(dark: Boolean): HopColors = if (isDark(dark)) this.dark else light

    /** A short line for the picker: "Light and dark", "Dark only" or "Light only". */
    val modes: String get() = when (fixedDark) {
        null -> "Light and dark"
        true -> "Dark only"
        false -> "Light only"
    }

    /** What it looks like in a few words, for the onboarding theme tour: "Black and orange". */
    val feel: String get() = when (this) {
        Hop -> "Paper, ink and persimmon"
        Ocean -> "Cool greys and sea blue"
        Forest -> "Moss and leaf green"
        Plum -> "Soft lilac and purple"
        Mono -> "Black and white, nothing else"
        Desktop -> "Windows blue and neon green"
        Blaze -> "Black and orange"
        Invert -> "Hop in negative, with cyan"
        Terminal -> "Phosphor green on black"
        GameBoy -> "Four greens from an old handheld"
        Bubblegum -> "Pink and mint"
        Vapor -> "Purple night, hot pink and cyan"
        Lemon -> "Yellow and black"
        Newsprint -> "Newsprint with a red headline"
        Amoled -> "Pure black with Hop's orange"
    }

    companion object {
        fun byName(name: String?): HopPalette = entries.firstOrNull { it.name == name } ?: Hop
    }
}

private fun light(
    background: Long, raised: Long, text: Long, secondary: Long, tertiary: Long, hairline: Long,
    accent: Long, onAccent: Long, accentText: Long, accentSoft: Long,
) = HopColors(
    background = Color(background), surface = Color(0xFFFFFFFF), raised = Color(raised),
    text = Color(text), secondary = Color(secondary), tertiary = Color(tertiary), hairline = Color(hairline),
    accent = Color(accent), onAccent = Color(onAccent), accentText = Color(accentText), accentSoft = Color(accentSoft),
    danger = Color(0xFFC8233A), avatarRim = Color(text).copy(alpha = 0.08f), scrim = Color(text).copy(alpha = 0.4f),
    isDark = false, kind = LightKindColors,
)

private fun dark(
    background: Long, surface: Long, raised: Long, text: Long, secondary: Long, tertiary: Long, hairline: Long,
    accent: Long, accentText: Long, accentSoft: Long,
) = HopColors(
    background = Color(background), surface = Color(surface), raised = Color(raised),
    text = Color(text), secondary = Color(secondary), tertiary = Color(tertiary), hairline = Color(hairline),
    accent = Color(accent), onAccent = Color(background), accentText = Color(accentText), accentSoft = Color(accentSoft),
    danger = Color(0xFFFF5A6E), avatarRim = Color(0x1FFFFFFF), scrim = Color(0x99000000),
    isDark = true, kind = DarkKindColors,
)

val OceanLight = light(
    background = 0xFFF6F8FA, raised = 0xFFEBF0F4, text = 0xFF0E1620, secondary = 0xFF5A6571, tertiary = 0xFF9BA5AF,
    hairline = 0xFFDEE5EB, accent = 0xFF2F86DE, onAccent = 0xFF0A121C, accentText = 0xFF1B5FA6, accentSoft = 0xFFE2EEFA,
)
val OceanDark = dark(
    background = 0xFF0A0E12, surface = 0xFF141A20, raised = 0xFF1A2128, text = 0xFFEEF2F5, secondary = 0xFF8E99A4,
    tertiary = 0xFF56606A, hairline = 0xFF212A32, accent = 0xFF5AA9F0, accentText = 0xFF6DB4F2, accentSoft = 0xFF10202F,
)

val ForestLight = light(
    background = 0xFFF6F7F2, raised = 0xFFECEEE6, text = 0xFF12150F, secondary = 0xFF5F6656, tertiary = 0xFFA0A597,
    hairline = 0xFFE0E3D8, accent = 0xFF3D9A4A, onAccent = 0xFF0B120B, accentText = 0xFF2B6A33, accentSoft = 0xFFE3F1E3,
)
val ForestDark = dark(
    background = 0xFF0A0C09, surface = 0xFF151813, raised = 0xFF1B1F18, text = 0xFFEFF2EA, secondary = 0xFF8F9687,
    tertiary = 0xFF585E52, hairline = 0xFF22271F, accent = 0xFF5CC46A, accentText = 0xFF6FCD7C, accentSoft = 0xFF142317,
)

val PlumLight = light(
    background = 0xFFF9F6F9, raised = 0xFFF0EBF0, text = 0xFF161117, secondary = 0xFF6A6170, tertiary = 0xFFA59DA8,
    hairline = 0xFFE6DFE7, accent = 0xFFB060D0, onAccent = 0xFF120D14, accentText = 0xFF80339C, accentSoft = 0xFFF3E6F8,
)
val PlumDark = dark(
    background = 0xFF0D0A0E, surface = 0xFF181419, raised = 0xFF1E1920, text = 0xFFF3EEF4, secondary = 0xFF968D99,
    tertiary = 0xFF5D5560, hairline = 0xFF262027, accent = 0xFFC98BE0, accentText = 0xFFD29BE6, accentSoft = 0xFF24162A,
)

val MonoLight = light(
    background = 0xFFFAFAFA, raised = 0xFFF0F0F0, text = 0xFF111111, secondary = 0xFF666666, tertiary = 0xFFA3A3A3,
    hairline = 0xFFE5E5E5, accent = 0xFF111111, onAccent = 0xFFFAFAFA, accentText = 0xFF111111, accentSoft = 0xFFEBEBEB,
)
val MonoDark = dark(
    background = 0xFF0B0B0B, surface = 0xFF161616, raised = 0xFF1C1C1C, text = 0xFFF2F2F2, secondary = 0xFF8E8E8E,
    tertiary = 0xFF5A5A5A, hairline = 0xFF232323, accent = 0xFFF2F2F2, accentText = 0xFFF2F2F2, accentSoft = 0xFF262626,
)

// ---- 0.10 (#98): fun palettes ------------------------------------------------------
//
// Same rules as above. Neon colours (Desktop's green, Terminal's phosphor, Vapor's pink)
// are shapes only: buttons, rings, highlights. Text that carries the accent uses a lighter
// or deeper shade of the same hue (accentText).

/** Hue-distinct notification colours deep enough for tinted light pages (≥ 4.5:1). */
private val DeepKindColors = KindColors(
    reply = Color(0xFF2C4F7A),
    mention = Color(0xFF5A4590),
    quote = Color(0xFF1F5F58),
    like = Color(0xFF94324A),
    repost = Color(0xFF2E6638),
    follow = Color(0xFF6B4C0E),
)

private fun hex(v: Long) = Color(v)

/** Windows blue bars and bubbles; the green is deepened in light mode so it still reads on paper. */
val DesktopLight = HopColors(
    background = hex(0xFFF3F6FA), surface = hex(0xFFFFFFFF), raised = hex(0xFFE6EDF5),
    text = hex(0xFF0B1A2B), secondary = hex(0xFF4A5868), tertiary = hex(0xFF8E99A6), hairline = hex(0xFFD5DEE8),
    accent = hex(0xFF14A00C), onAccent = hex(0xFF04140A), accentText = hex(0xFF005FB8), accentSoft = hex(0xFFDDF5D8),
    danger = hex(0xFFC8233A), avatarRim = hex(0x140B1A2B), scrim = hex(0x660B1A2B), isDark = false, kind = DeepKindColors,
    bar = hex(0xFF0078D4), onBar = hex(0xFFFFFFFF), barAccent = hex(0xFF39FF14), bubbleMine = hex(0xFF0078D4), onBubbleMine = hex(0xFFFFFFFF),
)

/** Deep Windows blue with the fluorescent green #39FF14 as the accent. */
val DesktopDark = HopColors(
    background = hex(0xFF061A30), surface = hex(0xFF0B2540), raised = hex(0xFF103050),
    text = hex(0xFFF2F7FC), secondary = hex(0xFFA9BCD0), tertiary = hex(0xFF6F86A0), hairline = hex(0xFF173A5E),
    accent = hex(0xFF39FF14), onAccent = hex(0xFF061A30), accentText = hex(0xFF7DFF66), accentSoft = hex(0xFF0E3A2A),
    danger = hex(0xFFFF6B7D), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
    bar = hex(0xFF0063B1), onBar = hex(0xFFFFFFFF), barAccent = hex(0xFF39FF14), bubbleMine = hex(0xFF0078D4), onBubbleMine = hex(0xFFFFFFFF),
    stage = hex(0xFF03101E),
)

/** Jet black and flashy orange. */
val BlazeDark = HopColors(
    background = hex(0xFF0A0A0A), surface = hex(0xFF141414), raised = hex(0xFF1C1C1C),
    text = hex(0xFFF5F1EC), secondary = hex(0xFFA39C94), tertiary = hex(0xFF5E5852), hairline = hex(0xFF262320),
    accent = hex(0xFFFF6A00), onAccent = hex(0xFF0A0A0A), accentText = hex(0xFFFF8A3D), accentSoft = hex(0xFF2A1608),
    danger = hex(0xFFFF5A6E), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
    bubbleMine = hex(0xFFFF6A00), onBubbleMine = hex(0xFF0A0A0A), stage = hex(0xFF050505),
    confetti = listOf(hex(0xFFFF6A00), hex(0xFFFFB347), hex(0xFFF5F1EC), hex(0xFFFF3D00), hex(0xFFFFD27F)),
)

/** Hop's negative: black paper, white ink, cyan where Hop is orange. */
val InvertDark = HopColors(
    background = hex(0xFF05070A), surface = hex(0xFF0E1114), raised = hex(0xFF15191D),
    text = hex(0xFFEEEDEB), secondary = hex(0xFF94979C), tertiary = hex(0xFF5C5F63), hairline = hex(0xFF1E2227),
    accent = hex(0xFF00B8E0), onAccent = hex(0xFF05070A), accentText = hex(0xFF4DD8F5), accentSoft = hex(0xFF062630),
    danger = hex(0xFFFF5A6E), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
)

/** Phosphor green on black; handles and timestamps in a monospace face. */
val TerminalDark = HopColors(
    background = hex(0xFF030A03), surface = hex(0xFF071207), raised = hex(0xFF0B1A0B),
    text = hex(0xFFA6FF9A), secondary = hex(0xFF4FBF4A), tertiary = hex(0xFF2E7A2B), hairline = hex(0xFF133313),
    accent = hex(0xFF33FF33), onAccent = hex(0xFF031003), accentText = hex(0xFF66FF66), accentSoft = hex(0xFF0B2A0B),
    danger = hex(0xFFFF6B6B), avatarRim = hex(0x2633FF33), scrim = hex(0x99000000), isDark = true,
    kind = KindColors(
        reply = hex(0xFF7FD4FF), mention = hex(0xFFC9A6FF), quote = hex(0xFF5FE0C8),
        like = hex(0xFFFF8FA8), repost = hex(0xFF8CFF7A), follow = hex(0xFFFFD166),
    ),
    bubbleMine = hex(0xFF33FF33), onBubbleMine = hex(0xFF031003), stage = hex(0xFF010501), onStage = hex(0xFFA6FF9A),
    game = GameColors(
        discA = hex(0xFF33FF33), discB = hex(0xFFFFD166),
        hit = hex(0xFF33FF33), onHit = hex(0xFF031003), near = hex(0xFFFFD166), onNear = hex(0xFF1A1200),
        miss = hex(0xFF1F3A1F), onMiss = hex(0xFFA6FF9A), wrong = hex(0xFFFF6B6B), onWrong = hex(0xFF1A0303),
        boardLight = hex(0xFF0F240F), boardDark = hex(0xFF1D4A1D), lastMove = hex(0xFF33FF33),
        pieceLight = hex(0xFFA6FF9A), pieceDark = hex(0xFF030A03),
    ),
    karma = monoKarma(listOf(hex(0xFF0F2A0F), hex(0xFF1D4A1D), hex(0xFF33FF33), hex(0xFF66FF66), hex(0xFFA6FF9A)), hex(0xFF031003)),
    mascot = MascotAccents(blush = hex(0xFF4FBF4A), sweat = hex(0xFF7FD4FF), sunny = hex(0xFFA6FF9A)),
    confetti = listOf(hex(0xFF33FF33), hex(0xFFA6FF9A), hex(0xFF4FBF4A), hex(0xFF66FF66), hex(0xFF2E7A2B)),
    monoMeta = true,
)

/**
 * The four greens of an old handheld (#0F380F ink, #306230, #8BAC0F, #9BBC0F bars and bubbles)
 * on its screen lit up: the page is a pale tint of the lightest green, so text and the mascot
 * keep their contrast.
 */
val GameBoyLight = HopColors(
    background = hex(0xFFDAEBA8), surface = hex(0xFFE6F2BE), raised = hex(0xFFC9DE8C),
    text = hex(0xFF0F380F), secondary = hex(0xFF306230), tertiary = hex(0xFF6E8C2A), hairline = hex(0xFFB5CF6A),
    accent = hex(0xFF306230), onAccent = hex(0xFFDAEBA8), accentText = hex(0xFF0F380F), accentSoft = hex(0xFF9BBC0F),
    danger = hex(0xFF6E1010), avatarRim = hex(0x290F380F), scrim = hex(0x660F380F), isDark = false,
    kind = KindColors(
        reply = hex(0xFF10305E), mention = hex(0xFF3A1F5E), quote = hex(0xFF0F3A3A),
        like = hex(0xFF5E1028), repost = hex(0xFF0F380F), follow = hex(0xFF4A3300),
    ),
    bar = hex(0xFF9BBC0F), onBar = hex(0xFF0F380F), barAccent = hex(0xFF306230),
    bubbleMine = hex(0xFF306230), onBubbleMine = hex(0xFFDAEBA8), bubbleTheirs = hex(0xFF9BBC0F),
    stage = hex(0xFF0F380F), onStage = hex(0xFFDAEBA8), mediaScrim = hex(0x990F380F),
    game = GameColors(
        discA = hex(0xFF0F380F), discB = hex(0xFF8BAC0F),
        hit = hex(0xFF0F380F), onHit = hex(0xFFDAEBA8), near = hex(0xFF306230), onNear = hex(0xFFDAEBA8),
        miss = hex(0xFF9BBC0F), onMiss = hex(0xFF0F380F), wrong = hex(0xFF6E1010), onWrong = hex(0xFFDAEBA8),
        boardLight = hex(0xFFE6F2BE), boardDark = hex(0xFF9BBC0F), lastMove = hex(0xFF306230),
        pieceLight = hex(0xFFF2F8DC), pieceDark = hex(0xFF0F380F),
    ),
    karma = monoKarma(listOf(hex(0xFF0F380F), hex(0xFF306230), hex(0xFF8BAC0F), hex(0xFF9BBC0F), hex(0xFFE6F2BE)), hex(0xFF0F380F)),
    mascot = MascotAccents(blush = hex(0xFF8BAC0F), sweat = hex(0xFF306230), sunny = hex(0xFF9BBC0F)),
    confetti = listOf(hex(0xFF0F380F), hex(0xFF306230), hex(0xFF8BAC0F), hex(0xFF9BBC0F), hex(0xFF306230)),
)

/** Pink paper with a mint accent; mint bubbles. */
val BubblegumLight = HopColors(
    background = hex(0xFFFFF4F8), surface = hex(0xFFFFFFFF), raised = hex(0xFFFCE4EE),
    text = hex(0xFF2A0F1C), secondary = hex(0xFF7A4A5E), tertiary = hex(0xFFC59AAB), hairline = hex(0xFFF5D3E1),
    accent = hex(0xFF0E9A72), onAccent = hex(0xFF04261C), accentText = hex(0xFF0B7558), accentSoft = hex(0xFFDDF7EE),
    danger = hex(0xFFC8233A), avatarRim = hex(0x142A0F1C), scrim = hex(0x662A0F1C), isDark = false, kind = LightKindColors,
    bubbleMine = hex(0xFF9EEFD2), onBubbleMine = hex(0xFF0A2B21),
    confetti = listOf(hex(0xFFFF6FAE), hex(0xFF3EE6B0), hex(0xFFFFB3D1), hex(0xFF9EEFD2), hex(0xFFFF8AC0)),
)

/** Deep berry with a bright mint accent; pink bubbles. */
val BubblegumDark = HopColors(
    background = hex(0xFF1A0B13), surface = hex(0xFF24111B), raised = hex(0xFF2E1622),
    text = hex(0xFFFFEAF3), secondary = hex(0xFFD29AB3), tertiary = hex(0xFF7E5568), hairline = hex(0xFF3A1D2B),
    accent = hex(0xFF5EF2C0), onAccent = hex(0xFF1A0B13), accentText = hex(0xFF7FF5CF), accentSoft = hex(0xFF10352B),
    danger = hex(0xFFFF6B7D), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
    bubbleMine = hex(0xFFFF8AC0), onBubbleMine = hex(0xFF2A0718),
    confetti = listOf(hex(0xFFFF6FAE), hex(0xFF5EF2C0), hex(0xFFFFB3D1), hex(0xFF9EEFD2), hex(0xFFFF8AC0)),
)

/** Purple night, hot pink accent, cyan bubbles. */
val VaporDark = HopColors(
    background = hex(0xFF120A24), surface = hex(0xFF1B1033), raised = hex(0xFF23153F),
    text = hex(0xFFF4EEFF), secondary = hex(0xFFB7A6DA), tertiary = hex(0xFF6E5F94), hairline = hex(0xFF2C1E4D),
    accent = hex(0xFFFF3EA5), onAccent = hex(0xFF120A24), accentText = hex(0xFFFF7DC2), accentSoft = hex(0xFF3A1235),
    danger = hex(0xFFFF6B7D), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
    bubbleMine = hex(0xFF00E5FF), onBubbleMine = hex(0xFF120A24), stage = hex(0xFF0A0516),
    confetti = listOf(hex(0xFFFF3EA5), hex(0xFF00E5FF), hex(0xFFB967FF), hex(0xFFFFF1FF), hex(0xFF7A5CFF)),
)

/** Yellow paper, black ink and black buttons. */
val LemonLight = HopColors(
    background = hex(0xFFFFF6B0), surface = hex(0xFFFFFCE0), raised = hex(0xFFFFEE85),
    text = hex(0xFF111111), secondary = hex(0xFF4A4300), tertiary = hex(0xFF8C8240), hairline = hex(0xFFEADA6A),
    accent = hex(0xFF111111), onAccent = hex(0xFFFFE600), accentText = hex(0xFF111111), accentSoft = hex(0xFFFFE600),
    danger = hex(0xFFB3001B), avatarRim = hex(0x1F111111), scrim = hex(0x66111111), isDark = false, kind = DeepKindColors,
    bubbleMine = hex(0xFF111111), onBubbleMine = hex(0xFFFFE600),
)

/** Black paper with lemon buttons and bubbles. */
val LemonDark = HopColors(
    background = hex(0xFF0D0D0A), surface = hex(0xFF17170F), raised = hex(0xFF1F1F14),
    text = hex(0xFFFFF9D6), secondary = hex(0xFFC9C08A), tertiary = hex(0xFF6B6645), hairline = hex(0xFF2B2A1A),
    accent = hex(0xFFFFE600), onAccent = hex(0xFF111111), accentText = hex(0xFFFFEA3D), accentSoft = hex(0xFF2A2700),
    danger = hex(0xFFFF6B7D), avatarRim = hex(0x1FFFFFFF), scrim = hex(0x99000000), isDark = true, kind = DarkKindColors,
    bubbleMine = hex(0xFFFFE600), onBubbleMine = hex(0xFF111111),
)

/** Warm newsprint, black ink, a red for headlines. */
val NewsprintLight = HopColors(
    background = hex(0xFFF4EFE4), surface = hex(0xFFFBF8F1), raised = hex(0xFFEAE3D3),
    text = hex(0xFF141210), secondary = hex(0xFF57514A), tertiary = hex(0xFF9A9184), hairline = hex(0xFFDCD3C1),
    accent = hex(0xFFC8102E), onAccent = hex(0xFFFFFFFF), accentText = hex(0xFFA50D25), accentSoft = hex(0xFFF6DCD8),
    danger = hex(0xFFA50D25), avatarRim = hex(0x14141210), scrim = hex(0x66141210), isDark = false,
    kind = KindColors(
        reply = hex(0xFF34587F), mention = hex(0xFF5E4C8F), quote = hex(0xFF275F59),
        like = hex(0xFF9A3A50), repost = hex(0xFF366A3F), follow = hex(0xFF735313),
    ),
)

/** Pure black (OLED pixels off) with Hop's orange. */
val AmoledDark = HopColors(
    background = hex(0xFF000000), surface = hex(0xFF0A0A0A), raised = hex(0xFF121212),
    text = hex(0xFFF2F1EE), secondary = hex(0xFF8E8E93), tertiary = hex(0xFF555558), hairline = hex(0xFF1A1A1A),
    accent = hex(0xFFFF6A3D), onAccent = hex(0xFF000000), accentText = hex(0xFFFF6A3D), accentSoft = hex(0xFF1F0E07),
    danger = hex(0xFFFF5A6E), avatarRim = hex(0x1FFFFFFF), scrim = hex(0xB3000000), isDark = true, kind = DarkKindColors,
    stage = hex(0xFF000000), game = GameColors.HopDark,
)

/**
 * Karma chips from one hue's ramp (dark to light, one step per tier). The ink on each chip
 * is [ink] or the ramp's lightest step, whichever reads better on the chip's middle.
 */
private fun monoKarma(ramp: List<Color>, ink: Color): KarmaColors {
    fun tier(i: Int): TierLook {
        val stops = listOf(ramp[i], lerp(ramp[i], ramp[4], 0.08f), lerp(ramp[i], ramp[4], 0.16f))
        val mid = stops[1]
        val onChip = if (contrastRatio(ink, mid) >= contrastRatio(ramp[4], mid)) ink else ramp[4]
        return TierLook(stops, ramp[maxOf(0, i - 1)], onChip)
    }
    return KarmaColors(bronze = tier(0), silver = tier(1), gold = tier(2), platinum = tier(3), diamond = tier(4))
}

/** WCAG 2 contrast ratio of two opaque colours. */
fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance() + 0.05
    val lb = b.luminance() + 0.05
    return if (la > lb) la / lb else lb / la
}
