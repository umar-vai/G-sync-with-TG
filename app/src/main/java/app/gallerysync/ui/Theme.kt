package app.gallerysync.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

val Success = Color(0xFF16A34A)
val Warning = Color(0xFFD97706)

/** Light / dark choice. */
enum class ThemeMode(val label: String) {
    SYSTEM("ফোনের মতো"),
    LIGHT("লাইট"),
    DARK("ডার্ক"),
    BLACK("কালো (AMOLED)"),
}

/** Accent colours. Each has a light and a dark variant tuned for readable contrast. */
enum class Accent(
    val label: String,
    val light: Color, val lightContainer: Color, val onLightContainer: Color,
    val dark: Color, val darkContainer: Color, val onDarkContainer: Color,
) {
    BLUE("নীল", Color(0xFF1E5BFF), Color(0xFFE3EAFF), Color(0xFF0A1F66), Color(0xFF9DB7FF), Color(0xFF1F3270), Color(0xFFDCE4FF)),
    TEAL("সবুজাভ", Color(0xFF00796B), Color(0xFFD7F2EE), Color(0xFF00382F), Color(0xFF6FD8C8), Color(0xFF0B4A42), Color(0xFFCFF5EF)),
    PURPLE("বেগুনি", Color(0xFF6D3FD6), Color(0xFFEDE5FF), Color(0xFF2A0F6B), Color(0xFFC6B1FF), Color(0xFF3F2A7A), Color(0xFFEBE2FF)),
    ORANGE("কমলা", Color(0xFFC2410C), Color(0xFFFFE7D9), Color(0xFF4A1503), Color(0xFFFFB38A), Color(0xFF6A2A10), Color(0xFFFFE3D3)),
    ROSE("গোলাপি", Color(0xFFBE185D), Color(0xFFFFE3EE), Color(0xFF4A0822), Color(0xFFFFA8C8), Color(0xFF6B1A3B), Color(0xFFFFDDE9)),
    DYNAMIC("ওয়ালপেপার", Color(0xFF1E5BFF), Color(0xFFE3EAFF), Color(0xFF0A1F66), Color(0xFF9DB7FF), Color(0xFF1F3270), Color(0xFFDCE4FF)),
}

private fun lightScheme(a: Accent): ColorScheme = lightColorScheme(
    primary = a.light,
    onPrimary = Color.White,
    primaryContainer = a.lightContainer,
    onPrimaryContainer = a.onLightContainer,
    secondary = Color(0xFF4A5578),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E9F4),
    onSecondaryContainer = Color(0xFF1C2340),
    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF12152A),
    surface = Color(0xFFF6F7FB),
    onSurface = Color(0xFF12152A),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEFF1F8),
    surfaceContainerHigh = Color(0xFFE8EBF4),
    surfaceContainerHighest = Color(0xFFE1E4EE),
    surfaceVariant = Color(0xFFE6E9F2),
    onSurfaceVariant = Color(0xFF555C78),
    outline = Color(0xFF8A90A8),
    outlineVariant = Color(0xFFDDE1EC),
    error = Color(0xFFC62828),
    onError = Color.White,
    errorContainer = Color(0xFFFDECEA),
    onErrorContainer = Color(0xFF6B1510),
)

private fun darkScheme(a: Accent, black: Boolean): ColorScheme {
    val bg = if (black) Color.Black else Color(0xFF0F1220)
    val card = if (black) Color(0xFF0E0E10) else Color(0xFF181B2C)
    return darkColorScheme(
        primary = a.dark,
        onPrimary = Color(0xFF0B0F1F),
        primaryContainer = a.darkContainer,
        onPrimaryContainer = a.onDarkContainer,
        secondary = Color(0xFFB9C1DE),
        onSecondary = Color(0xFF1C2340),
        secondaryContainer = Color(0xFF2A3150),
        onSecondaryContainer = Color(0xFFDDE2F7),
        background = bg,
        onBackground = Color(0xFFECEEF7),
        surface = bg,
        onSurface = Color(0xFFECEEF7),
        surfaceContainerLowest = card,
        surfaceContainerLow = card,
        surfaceContainer = if (black) Color(0xFF151518) else Color(0xFF1E2235),
        surfaceContainerHigh = if (black) Color(0xFF1C1C20) else Color(0xFF262B42),
        surfaceContainerHighest = if (black) Color(0xFF242428) else Color(0xFF2E344D),
        surfaceVariant = if (black) Color(0xFF1F1F24) else Color(0xFF2A2F48),
        onSurfaceVariant = Color(0xFFB4BAD3),
        outline = Color(0xFF7D839C),
        outlineVariant = if (black) Color(0xFF2A2A30) else Color(0xFF30364F),
        error = Color(0xFFFF8A80),
        onError = Color(0xFF3B0906),
        errorContainer = Color(0xFF4A1612),
        onErrorContainer = Color(0xFFFFDAD5),
    )
}

@Composable
fun AppTheme(mode: ThemeMode = ThemeMode.SYSTEM, accent: Accent = Accent.BLUE, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.BLACK -> true
    }
    val black = mode == ThemeMode.BLACK
    var scheme = if (dark) darkScheme(accent, black) else lightScheme(accent)
    if (accent == Accent.DYNAMIC && Build.VERSION.SDK_INT >= 31) {
        val ctx = LocalContext.current
        val d = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        // Wallpaper colours for accents; keep our own readable backgrounds.
        scheme = scheme.copy(
            primary = d.primary, onPrimary = d.onPrimary,
            primaryContainer = d.primaryContainer, onPrimaryContainer = d.onPrimaryContainer,
        )
    }
    MaterialTheme(
        colorScheme = scheme,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
        ),
    ) {
        // The Surface sets the default text/icon colour for the whole app, so nothing falls back to black.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = scheme.background,
            contentColor = scheme.onBackground,
            content = content,
        )
    }
}
