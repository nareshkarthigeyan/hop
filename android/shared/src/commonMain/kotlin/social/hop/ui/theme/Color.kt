package social.hop.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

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
)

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
)

// ---- 0.4: colour palettes -------------------------------------------------------
//
// Every palette keeps every role. Rules (checked by PaletteContrastTest):
// text, secondary, accentText and the kind colours reach WCAG AA (4.5:1) on
// background, surface and raised; onAccent reaches 4.5:1 on accent; the accent
// is a shape colour (3:1 on the background; Hop's own persimmon is the brand
// exception at 2.9:1 on paper, see brand/BRAND.md).

enum class HopPalette(val title: String, val light: HopColors, val dark: HopColors) {
    Hop("Hop", LightColors, DarkColors),
    Ocean("Ocean", OceanLight, OceanDark),
    Forest("Forest", ForestLight, ForestDark),
    Plum("Plum", PlumLight, PlumDark),
    Mono("Mono", MonoLight, MonoDark);

    fun colors(dark: Boolean): HopColors = if (dark) this.dark else light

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
