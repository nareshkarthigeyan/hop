package social.hop.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import social.hop.shared.R

internal actual fun interFontFamily(): FontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

internal actual val hopPlatformTextStyle: PlatformTextStyle? = PlatformTextStyle(includeFontPadding = false)

@Composable
internal actual fun hopMarkPainter(): Painter = painterResource(R.drawable.hop_mark)

@Composable
internal actual fun hopWordmarkPainter(): Painter = painterResource(R.drawable.hop_wordmark)
