package io.github.sylphs74.pocketsecretary.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.sylphs74.pocketsecretary.data.Palette
import io.github.sylphs74.pocketsecretary.data.ThemeMode
import io.github.sylphs74.pocketsecretary.theme.vscode.AppPalette

/** 会話表示用のフォント設定（UI フォントとは別に選べる）。 */
data class ChatStyle(val family: FontFamily?, val scale: Float)

val LocalChatStyle = staticCompositionLocalOf { ChatStyle(null, 1f) }

private data class Tones(
    val primary: Color, val onPrimary: Color, val primaryContainer: Color, val onPrimaryContainer: Color,
    val secondary: Color, val secondaryContainer: Color, val onSecondaryContainer: Color,
    val tertiary: Color, val tertiaryContainer: Color, val onTertiaryContainer: Color,
    val background: Color, val surfaceVariant: Color, val onSurfaceVariant: Color, val outline: Color,
)

private fun Tones.light(): ColorScheme = lightColorScheme(
    primary = primary, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
    secondary = secondary, secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
    tertiary = tertiary, tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
    background = background, surface = background, surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
    outline = outline,
    surfaceContainerLowest = background, surfaceContainerLow = surfaceVariant.copy(alpha = 0.35f).compositeOver(background),
    surfaceContainer = surfaceVariant.copy(alpha = 0.55f).compositeOver(background),
    surfaceContainerHigh = surfaceVariant.copy(alpha = 0.75f).compositeOver(background),
    surfaceContainerHighest = surfaceVariant,
)

private fun Tones.dark(pureBlack: Boolean): ColorScheme {
    val bg = if (pureBlack) Color.Black else background
    return darkColorScheme(
        primary = primary, onPrimary = onPrimary, primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
        secondary = secondary, secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary, tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
        background = bg, surface = bg, surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant, outline = outline,
        surfaceContainerLowest = bg, surfaceContainerLow = surfaceVariant.copy(alpha = 0.35f).compositeOver(bg),
        surfaceContainer = surfaceVariant.copy(alpha = 0.5f).compositeOver(bg),
        surfaceContainerHigh = surfaceVariant.copy(alpha = 0.7f).compositeOver(bg),
        surfaceContainerHighest = surfaceVariant,
    )
}

private fun Color.compositeOver(bg: Color): Color {
    val a = alpha
    return Color(red * a + bg.red * (1 - a), green * a + bg.green * (1 - a), blue * a + bg.blue * (1 - a), 1f)
}

private fun c(hex: Long) = Color(hex)

private val lightTones = mapOf(
    Palette.AI to Tones(
        c(0xFF1F3A5F), c(0xFFFFFFFF), c(0xFFD3E3FD), c(0xFF0A1D36),
        c(0xFF55606E), c(0xFFD9E3F2), c(0xFF121C28),
        c(0xFF8A5A00), c(0xFFFFDEA6), c(0xFF2C1A00),
        c(0xFFF8F9FC), c(0xFFDFE3EB), c(0xFF43474E), c(0xFF73777F),
    ),
    Palette.MATCHA to Tones(
        c(0xFF3D6B2E), c(0xFFFFFFFF), c(0xFFBEEFA7), c(0xFF0B2100),
        c(0xFF55624C), c(0xFFD9E7CB), c(0xFF131F0D),
        c(0xFF7A5634), c(0xFFFFDCC0), c(0xFF2D1600),
        c(0xFFF7F9F0), c(0xFFDFE4D7), c(0xFF43483E), c(0xFF73796D),
    ),
    Palette.SAKURA to Tones(
        c(0xFF9C3F64), c(0xFFFFFFFF), c(0xFFFFD9E3), c(0xFF3E0020),
        c(0xFF74565F), c(0xFFFFD9E2), c(0xFF2B151C),
        c(0xFF3F6A4E), c(0xFFC1F0CE), c(0xFF002111),
        c(0xFFFFF8F8), c(0xFFF2DDE2), c(0xFF514347), c(0xFF837377),
    ),
    Palette.KOHAKU to Tones(
        c(0xFF8B5000), c(0xFFFFFFFF), c(0xFFFFDCBE), c(0xFF2D1600),
        c(0xFF725A42), c(0xFFFFDCBE), c(0xFF291806),
        c(0xFF57633A), c(0xFFDBE9B4), c(0xFF151F00),
        c(0xFFFFF8F4), c(0xFFF2DFD1), c(0xFF51443A), c(0xFF847469),
    ),
    Palette.SUMI to Tones(
        c(0xFF2B2B2B), c(0xFFFFFFFF), c(0xFFE2E2E2), c(0xFF1B1B1B),
        c(0xFF5E5E5E), c(0xFFE4E4E4), c(0xFF1B1B1B),
        c(0xFFB3261E), c(0xFFF9DEDC), c(0xFF410E0B),
        c(0xFFF7F5F0), c(0xFFE3E1DC), c(0xFF47464F), c(0xFF78767A),
    ),
)

private val darkTones = mapOf(
    Palette.AI to Tones(
        c(0xFFA6C8FF), c(0xFF0B305F), c(0xFF234776), c(0xFFD3E3FD),
        c(0xFFBDC7D6), c(0xFF3D4756), c(0xFFD9E3F2),
        c(0xFFFFB955), c(0xFF684300), c(0xFFFFDEA6),
        c(0xFF111418), c(0xFF43474E), c(0xFFC3C6CF), c(0xFF8D9199),
    ),
    Palette.MATCHA to Tones(
        c(0xFFA3D38D), c(0xFF0F3904), c(0xFF255218), c(0xFFBEEFA7),
        c(0xFFBDCBB0), c(0xFF3E4A36), c(0xFFD9E7CB),
        c(0xFFEDBD93), c(0xFF5F3F1F), c(0xFFFFDCC0),
        c(0xFF11140E), c(0xFF43483E), c(0xFFC3C8BB), c(0xFF8D9286),
    ),
    Palette.SAKURA to Tones(
        c(0xFFFFB0C9), c(0xFF5F1135), c(0xFF7E284C), c(0xFFFFD9E3),
        c(0xFFE2BDC6), c(0xFF5B3F47), c(0xFFFFD9E2),
        c(0xFFA5D4B3), c(0xFF0E3822), c(0xFFC1F0CE),
        c(0xFF191113), c(0xFF514347), c(0xFFD5C2C6), c(0xFF9E8C90),
    ),
    Palette.KOHAKU to Tones(
        c(0xFFFFB870), c(0xFF4A2800), c(0xFF693C00), c(0xFFFFDCBE),
        c(0xFFE1C1A4), c(0xFF594330), c(0xFFFFDCBE),
        c(0xFFBFCD9A), c(0xFF2A3410), c(0xFFDBE9B4),
        c(0xFF19120C), c(0xFF51443A), c(0xFFD5C3B5), c(0xFF9E8E81),
    ),
    Palette.SUMI to Tones(
        c(0xFFE2E2E2), c(0xFF1B1B1B), c(0xFF474747), c(0xFFE2E2E2),
        c(0xFFC6C6C6), c(0xFF464646), c(0xFFE4E4E4),
        c(0xFFF2B8B5), c(0xFF8C1D18), c(0xFFF9DEDC),
        c(0xFF131313), c(0xFF444444), c(0xFFC8C6C4), c(0xFF928F8C),
    ),
)

/** パレット選択画面のサンプル色。 */
fun paletteSwatch(p: Palette, dark: Boolean): List<Color> {
    val t = (if (dark) darkTones else lightTones)[p] ?: return listOf(c(0xFF6750A4), c(0xFF625B71), c(0xFF7D5260))
    return listOf(t.primary, t.primaryContainer, t.tertiary)
}

private fun Typography.withFamily(f: FontFamily?): Typography {
    if (f == null) return this
    fun TextStyle.ff() = copy(fontFamily = f)
    return copy(
        displayLarge = displayLarge.ff(), displayMedium = displayMedium.ff(), displaySmall = displaySmall.ff(),
        headlineLarge = headlineLarge.ff(), headlineMedium = headlineMedium.ff(), headlineSmall = headlineSmall.ff(),
        titleLarge = titleLarge.ff(), titleMedium = titleMedium.ff(), titleSmall = titleSmall.ff(),
        bodyLarge = bodyLarge.ff(), bodyMedium = bodyMedium.ff(), bodySmall = bodySmall.ff(),
        labelLarge = labelLarge.ff(), labelMedium = labelMedium.ff(), labelSmall = labelSmall.ff(),
    )
}

/** VS Code テーマから変換した配色を Material 3 の ColorScheme に。明暗はテーマ側で決まる。 */
fun AppPalette.toColorScheme(pureBlack: Boolean): ColorScheme {
    fun k(v: Long) = Color(v.toInt() or 0xFF000000.toInt())
    val bg = if (dark && pureBlack) Color.Black else k(background)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = k(primary), onPrimary = k(onPrimary), primaryContainer = k(primaryContainer), onPrimaryContainer = k(onPrimaryContainer),
        secondary = k(secondary), onSecondary = k(onSecondary), secondaryContainer = k(secondaryContainer), onSecondaryContainer = k(onSecondaryContainer),
        tertiary = k(tertiary), onTertiary = k(onTertiary), tertiaryContainer = k(tertiaryContainer), onTertiaryContainer = k(onTertiaryContainer),
        background = bg, onBackground = k(onBackground), surface = bg, onSurface = k(onBackground),
        surfaceVariant = k(surfaceVariant), onSurfaceVariant = k(onSurfaceVariant), outline = k(outline), outlineVariant = k(surfaceVariant),
        surfaceContainerLowest = bg, surfaceContainerLow = k(surfaceContainerLow), surfaceContainer = k(surfaceContainer),
        surfaceContainerHigh = k(surfaceContainerHigh), surfaceContainerHighest = k(surfaceContainerHighest),
        surfaceBright = k(surfaceContainerHighest), surfaceDim = bg,
        inverseSurface = k(onBackground), inverseOnSurface = k(background), inversePrimary = k(primaryContainer),
        error = k(error), onError = k(onError),
    )
}

@Composable
fun SecretaryTheme(
    mode: ThemeMode,
    palette: Palette,
    pureBlack: Boolean,
    uiFont: FontFamily?,
    chat: ChatStyle,
    vsPalette: AppPalette? = null,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val ctx = LocalContext.current
    val scheme = when {
        palette == Palette.VSCODE && vsPalette != null -> vsPalette.toColorScheme(pureBlack)
        palette == Palette.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (dark) {
                val d = dynamicDarkColorScheme(ctx)
                if (pureBlack) d.copy(background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black) else d
            } else dynamicLightColorScheme(ctx)
        }
        dark -> (darkTones[palette] ?: darkTones.getValue(Palette.AI)).dark(pureBlack)
        else -> (lightTones[palette] ?: lightTones.getValue(Palette.AI)).light()
    }
    // 服の色をテーマに合わせる設定のポケットセクレタリーのため、テーマの色を知らせる
    androidx.compose.runtime.SideEffect { io.github.sylphs74.pocketsecretary.mascot.OutfitTint.publish(scheme.primary.toArgb()) }
    androidx.compose.runtime.CompositionLocalProvider(LocalChatStyle provides chat) {
        MaterialTheme(colorScheme = scheme, typography = Typography().withFamily(uiFont), content = content)
    }
}
