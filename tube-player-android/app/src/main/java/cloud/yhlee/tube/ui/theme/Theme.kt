package cloud.yhlee.tube.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val EmeraldPrimary = Color(0xFF22C55E)
val EmeraldDark = Color(0xFF16A34A)
val EmeraldContainer = Color(0xFF133322)
val DarkBg = Color(0xFF0D1114)
val DarkSurface = Color(0xFF141A1F)
val DarkCard = Color(0xFF1B232A)
val DarkOutline = Color(0xFF2B3640)
val TextPrimary = Color(0xFFF3F6F9)
val TextSecondary = Color(0xFF9AA8B6)
val LiveRed = Color(0xFFEF4444)

private val YhTubeDarkColorScheme = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color(0xFF041C0D),
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF041B29),
    background = DarkBg,
    onBackground = TextPrimary,
    surface = DarkSurface,
    onSurface = TextPrimary,
    surfaceVariant = DarkCard,
    onSurfaceVariant = TextSecondary,
    outline = DarkOutline,
    error = LiveRed,
    onError = Color.White
)

@Composable
fun YhTubeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = YhTubeDarkColorScheme,
        content = content
    )
}
