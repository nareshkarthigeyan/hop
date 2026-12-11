package social.hop.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import social.hop.shared.R

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

private val base = TextStyle(
    fontFamily = Inter,
    // Inter's contextual alternates and the open digits read better on screens.
    fontFeatureSettings = "cv11, ss03",
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

@Immutable
data class HopType(
    /** Onboarding and empty-state headlines. */
    val display: TextStyle,
    /** Screen titles and profile names. */
    val title: TextStyle,
    /** Names in rows. */
    val headline: TextStyle,
    /** Section headers in lists and settings: sentence case, never all caps. */
    val section: TextStyle,
    /** Top bar titles. */
    val barTitle: TextStyle,
    /** Post text. */
    val body: TextStyle,
    /** The focal post in a thread. */
    val bodyLarge: TextStyle,
    /** Secondary lines: handles, timestamps, bios in lists. */
    val callout: TextStyle,
    /** Buttons and tabs. */
    val label: TextStyle,
    /** Small print, counters. */
    val caption: TextStyle,
    /** Monospaced-feel figures for counts: tabular numbers. */
    val numeric: TextStyle,
)

val HopTypography = HopType(
    display = base.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.022).em),
    title = base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.017).em),
    headline = base.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.009).em),
    section = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.006).em),
    barTitle = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.012).em),
    body = base.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.009).em),
    bodyLarge = base.copy(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.014).em),
    callout = base.copy(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.006).em),
    label = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.006).em),
    caption = base.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.em),
    numeric = base.copy(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum, cv11"),
)
