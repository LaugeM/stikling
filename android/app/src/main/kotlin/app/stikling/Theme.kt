package app.stikling

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private val Light = lightColorScheme(
    primary = Color(0xFF2F7D4F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6F2EA),
    onPrimaryContainer = Color(0xFF1F5A37),
    secondary = Color(0xFF1F5A37),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6F2EA),
    onSecondaryContainer = Color(0xFF1F5A37),
    tertiary = Color(0xFFB85C38),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF6E6DC),
    onTertiaryContainer = Color(0xFF1D2520),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFBE3E0),
    onErrorContainer = Color(0xFFB3261E),
    background = Color(0xFFF6F7F4),
    onBackground = Color(0xFF1D2520),
    surface = Color.White,
    onSurface = Color(0xFF1D2520),
    // Material's own is lilac
    surfaceVariant = Color(0xFFEDF1EB),
    onSurfaceVariant = Color(0xFF5F6B63),
    outline = Color(0xFF5F6B63),
    outlineVariant = Color(0xFFDDE3DC),
    surfaceContainer = Color.White,
    // Dialogs. Material's own shade leaves green button text under 4.5 to 1.
    surfaceContainerHigh = Color.White,
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5FB883),
    onPrimary = Color(0xFF121814),
    primaryContainer = Color(0xFF1F3327),
    onPrimaryContainer = Color(0xFF86D1A4),
    secondary = Color(0xFF86D1A4),
    onSecondary = Color(0xFF121814),
    secondaryContainer = Color(0xFF1F3327),
    onSecondaryContainer = Color(0xFF86D1A4),
    tertiary = Color(0xFFE08A64),
    onTertiary = Color(0xFF121814),
    tertiaryContainer = Color(0xFF36241B),
    onTertiaryContainer = Color(0xFFE3E9E4),
    error = Color(0xFFFF978B),
    onError = Color(0xFF121814),
    errorContainer = Color(0xFF3D1C1A),
    onErrorContainer = Color(0xFFFF978B),
    background = Color(0xFF121814),
    onBackground = Color(0xFFE3E9E4),
    surface = Color(0xFF1A221D),
    onSurface = Color(0xFFE3E9E4),
    surfaceVariant = Color(0xFF232D26),
    onSurfaceVariant = Color(0xFF9AA89F),
    outline = Color(0xFF9AA89F),
    outlineVariant = Color(0xFF2C3830),
    surfaceContainer = Color(0xFF1A221D),
    surfaceContainerHigh = Color(0xFF1A221D),
)

private fun bricolage(weight: FontWeight, width: Float = 100f) = Font(
    R.font.bricolage_grotesque,
    weight = weight,
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight.weight),
        FontVariation.width(width),
    ),
)

private val Bricolage = FontFamily(
    bricolage(FontWeight.Normal),
    bricolage(FontWeight.SemiBold),
    bricolage(FontWeight.Bold),
    bricolage(FontWeight.ExtraBold, width = 88f),
)

/** Bricolage at 80% width, for day counts, so three digits still fit a tile. */
internal val BricolageNarrow = FontFamily(bricolage(FontWeight.Bold, width = 80f))

/** Bricolage for names, card headings and other text read at a glance. */
internal val BricolageFamily = Bricolage

private val PottingBenchTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = Bricolage, fontWeight = FontWeight.Bold,
        fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.02).em,
    ),
    titleLarge = TextStyle(
        fontFamily = Bricolage, fontWeight = FontWeight.Bold,
        fontSize = 22.sp, lineHeight = 28.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Bricolage, fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 22.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Bricolage, fontSize = 12.sp, lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Bricolage, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
    ),
)

@Composable
fun StiklingTheme(
    dynamicColor: Boolean = false,
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (dark) Dark else Light
    val look = (LocalContext.current.applicationContext as? StiklingApplication)?.look?.state?.collectAsStateWithLifecycle()?.value
    val colors = if (look?.highContrast == true) {
        val ink = if (dark) Color.White else Color.Black
        val paper = if (dark) Color.Black else Color.White
        val action = if (dark) Color(0xFFA3F5BB) else Color(0xFF004621)
        palette.copy(
            primary = action, onPrimary = paper, secondary = action, onSecondary = paper,
            onBackground = ink, onSurface = ink, onSurfaceVariant = ink, outline = ink, outlineVariant = ink,
            onPrimaryContainer = ink, onSecondaryContainer = ink, onTertiaryContainer = ink,
            onErrorContainer = ink, background = paper, surface = paper,
        )
    } else if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        val system = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        system.copy(
            error = palette.error,
            onError = palette.onError,
            errorContainer = palette.errorContainer,
            onErrorContainer = palette.onErrorContainer,
        )
    } else {
        palette
    }
    val view = LocalViewConfiguration.current
    val large = look?.largeButtons == true
    val targets = remember(view, large) {
        if (!large) view else object : ViewConfiguration by view {
            override val minimumTouchTargetSize = DpSize(56.dp, 56.dp)
        }
    }
    CompositionLocalProvider(
        LocalViewConfiguration provides targets,
        LocalMinimumInteractiveComponentSize provides if (large) 56.dp else LocalMinimumInteractiveComponentSize.current,
    ) {
        MaterialTheme(colorScheme = colors, typography = PottingBenchTypography, content = content)
    }
}
