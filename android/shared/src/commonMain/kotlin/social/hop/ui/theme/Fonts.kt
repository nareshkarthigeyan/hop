package social.hop.ui.theme

import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily

/** Inter (regular, medium, semibold, bold), bundled with the app. */
internal expect fun interFontFamily(): FontFamily

/** Android: no extra font padding. */
internal expect val hopPlatformTextStyle: PlatformTextStyle?

/** The Hop "h" mark and the wordmark, from the bundled vector drawables. */
@Composable
internal expect fun hopMarkPainter(): Painter

@Composable
internal expect fun hopWordmarkPainter(): Painter
