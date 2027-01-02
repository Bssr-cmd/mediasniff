package net.mediasniff.android.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import coil.request.ImageRequest

private val YT_ID_EXTRACT_REGEX = Regex("""(?:v=|youtu\.be/|/shorts/|/live/|/embed/|/vi/)([a-zA-Z0-9_-]{11})""")

fun resolveMediaThumbUrl(
    rawThumb: String?,
    mediaUrl: String? = null,
    pageUrl: String? = null
): String? {
    val clean = rawThumb?.takeIf { it.startsWith("http", ignoreCase = true) }
    if (clean != null) {
        if ("i.ytimg.com/vi/" in clean && "maxres" in clean) {
            val ytId = YT_ID_EXTRACT_REGEX.find(clean)?.groupValues?.getOrNull(1)
            if (ytId != null) return "https://i.ytimg.com/vi/$ytId/hqdefault.jpg"
        }
        return clean
    }
    val ytId = listOfNotNull(pageUrl, mediaUrl)
        .firstNotNullOfOrNull { YT_ID_EXTRACT_REGEX.find(it)?.groupValues?.getOrNull(1) }
    return ytId?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
}

fun buildMediaThumbRequest(
    context: Context,
    thumbUrl: String,
    referer: String? = null,
    headers: Map<String, String> = emptyMap()
): ImageRequest {
    val ua = headers["User-Agent"]
        ?: headers["user-agent"]
        ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    val ref = referer?.takeIf { it.startsWith("http", ignoreCase = true) }
        ?: headers["Referer"]
        ?: headers["referer"]
    return ImageRequest.Builder(context)
        .data(thumbUrl)
        .addHeader("User-Agent", ua)
        .apply {
            if (!ref.isNullOrBlank()) addHeader("Referer", ref)
        }
        .crossfade(true)
        .build()
}

// Stitch Design Tokens — MediaSniff UI Redesign
val BrandBlue = Color(0xFF004AC6)
val BrandBlueDark = Color(0xFF2563EB)
val BrandPurple = Color(0xFF712AE2)
val BrandSuccess = Color(0xFF059669)
val BrandWarning = Color(0xFFD97706)
val BrandDanger = Color(0xFFBA1A1A)

@Immutable
data class MediaSniffExtendedColors(
    val primarySoft: Color,
    val onPrimarySoft: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val surfaceCard: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val outlineVariant: Color,
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    val gradientStart: Color,
    val gradientEnd: Color
)

private val LightExtendedColors = MediaSniffExtendedColors(
    primarySoft = Color(0xFFEEF0FF),
    onPrimarySoft = Color(0xFF002A78),
    secondaryContainer = Color(0xFFF7EDFF),
    onSecondaryContainer = Color(0xFF3F008E),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F3FE),
    surfaceContainer = Color(0xFFEDEDF9),
    surfaceContainerHigh = Color(0xFFE7E7F3),
    surfaceContainerHighest = Color(0xFFE1E2ED),
    outlineVariant = Color(0xFFC3C6D7),
    success = Color(0xFF059669),
    successContainer = Color(0xFFD1FAE5),
    onSuccessContainer = Color(0xFF065F46),
    warning = Color(0xFFD97706),
    warningContainer = Color(0xFFFEF3C7),
    onWarningContainer = Color(0xFF92400E),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    gradientStart = Color(0xFFFAF8FF),
    gradientEnd = Color(0xFFEEF0FF)
)

private val DarkExtendedColors = MediaSniffExtendedColors(
    primarySoft = Color(0xFF003EA8),
    onPrimarySoft = Color(0xFFDBE1FF),
    secondaryContainer = Color(0xFF6001D1),
    onSecondaryContainer = Color(0xFFEADDFF),
    surfaceCard = Color(0xFF191B23),
    surfaceContainerLow = Color(0xFF191B23),
    surfaceContainer = Color(0xFF1D1F27),
    surfaceContainerHigh = Color(0xFF282A32),
    surfaceContainerHighest = Color(0xFF32343D),
    outlineVariant = Color(0xFF434655),
    success = Color(0xFF34D399),
    successContainer = Color(0xFF064E3B),
    onSuccessContainer = Color(0xFFD1FAE5),
    warning = Color(0xFFFBBF24),
    warningContainer = Color(0xFF78350F),
    onWarningContainer = Color(0xFFFEF3C7),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    gradientStart = Color(0xFF11131B),
    gradientEnd = Color(0xFF191E32)
)

val LocalMediaSniffColors = staticCompositionLocalOf { LightExtendedColors }

val MaterialTheme.sniffColors: MediaSniffExtendedColors
    @Composable
    get() = LocalMediaSniffColors.current

private val LightColors = lightColorScheme(
    primary = Color(0xFF004AC6),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2563EB),
    onPrimaryContainer = Color(0xFFEEEFFF),
    secondary = Color(0xFF712AE2),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF7EDFF),
    onSecondaryContainer = Color(0xFF3F008E),
    background = Color(0xFFFAF8FF),
    onBackground = Color(0xFF191B23),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF191B23),
    surfaceVariant = Color(0xFFF3F3FE),
    onSurfaceVariant = Color(0xFF434655),
    outline = Color(0xFF737686),
    outlineVariant = Color(0xFFC3C6D7),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FF),
    onPrimary = Color(0xFF002A78),
    primaryContainer = Color(0xFF2563EB),
    onPrimaryContainer = Color(0xFFEEEFFF),
    secondary = Color(0xFFD2BBFF),
    onSecondary = Color(0xFF3F008E),
    secondaryContainer = Color(0xFF6001D1),
    onSecondaryContainer = Color(0xFFEADDFF),
    background = Color(0xFF11131B),
    onBackground = Color(0xFFE1E2ED),
    surface = Color(0xFF191B23),
    onSurface = Color(0xFFE1E2ED),
    surfaceVariant = Color(0xFF1D1F27),
    onSurfaceVariant = Color(0xFFC3C6D7),
    outline = Color(0xFF8D90A0),
    outlineVariant = Color(0xFF434655),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6)
)

private val StitchTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.3).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.5.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 11.5.sp,
        lineHeight = 15.5.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.1.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.15.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        lineHeight = 13.5.sp,
        letterSpacing = 0.15.sp
    )
)

@Composable
fun MediaSniffTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val extendedColors = if (darkTheme) DarkExtendedColors else LightExtendedColors
    val config = LocalConfiguration.current
    val baseDensity = LocalDensity.current
    // Adapt compact/default-DPI phones (~360dp logical width) to a comfortable ~405dp visual rhythm
    // while leaving large-screen/small-DPI phones (>=405dp) and tablets untouched.
    val compactScale = if (config.screenWidthDp in 280..404) {
        (config.screenWidthDp / 405f).coerceIn(0.88f, 1.0f)
    } else {
        1.0f
    }
    val adjustedDensity = Density(
        density = baseDensity.density * compactScale,
        fontScale = baseDensity.fontScale.coerceIn(0.85f, 1.03f)
    )
    CompositionLocalProvider(
        LocalDensity provides adjustedDensity,
        LocalMediaSniffColors provides extendedColors
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = StitchTypography,
            content = content
        )
    }
}
