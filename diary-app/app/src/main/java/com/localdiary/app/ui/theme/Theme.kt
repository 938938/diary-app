package com.localdiary.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// 앱의 색 값은 이 파일에만 적는다. 이름과 값은 docs/design.md 1.8, 역할 배정은 4.6을 따른다.

internal val LightColors = diaryColorScheme(
    background = Color(0xFFFFFFFF),
    container = Color(0xFFF5F5F5),
    text = Color(0xFF1A1A1A),
    secondaryText = Color(0xFF595959),
    divider = Color(0xFFD9D9D9),
    buttonBorder = Color(0xFF767676),
    fill = Color(0xFF1A1A1A),
    onFill = Color(0xFFFFFFFF),
    selectedText = Color(0xFFD9D9D9),
    accent = Color(0xFF2A6F73),
    red = Color(0xFFB23A3A),
)

internal val DarkColors = diaryColorScheme(
    background = Color(0xFF121212),
    container = Color(0xFF1E1E1E),
    text = Color(0xFFEDEDED),
    secondaryText = Color(0xFFB3B3B3),
    divider = Color(0xFF3A3A3A),
    buttonBorder = Color(0xFF8C8C8C),
    fill = Color(0xFFEDEDED),
    onFill = Color(0xFF121212),
    selectedText = Color(0xFF4A4A4A),
    accent = Color(0xFF7FBFC2),
    red = Color(0xFFE8918B),
)

internal val LightDisabledText = Color(0xFF8C8C8C)
internal val DarkDisabledText = Color(0xFF6E6E6E)

/** 누를 수 없는 버튼의 글자. 맞는 Material 역할이 없어 따로 둔다. */
val LocalDisabledTextColor = staticCompositionLocalOf { LightDisabledText }

@Composable
fun DiaryTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(
            LocalDisabledTextColor provides if (darkTheme) DarkDisabledText else LightDisabledText,
            LocalTextSelectionColors provides TextSelectionColors(
                handleColor = colors.onSurface,
                backgroundColor = colors.primaryContainer,
            ),
            content = content,
        )
    }
}

/**
 * lightColorScheme()은 빠뜨린 역할을 Material의 보라색으로 채운다.
 * 생성자를 직접 부르면 역할을 하나라도 빠뜨렸을 때 컴파일되지 않는다.
 */
private fun diaryColorScheme(
    background: Color,
    container: Color,
    text: Color,
    secondaryText: Color,
    divider: Color,
    buttonBorder: Color,
    fill: Color,
    onFill: Color,
    selectedText: Color,
    accent: Color,
    red: Color,
) = ColorScheme(
    primary = fill,
    onPrimary = onFill,
    primaryContainer = selectedText,
    onPrimaryContainer = text,
    inversePrimary = onFill,
    secondary = fill,
    onSecondary = onFill,
    secondaryContainer = selectedText,
    onSecondaryContainer = text,
    tertiary = accent,
    onTertiary = onFill,
    tertiaryContainer = selectedText,
    onTertiaryContainer = text,
    background = background,
    onBackground = text,
    surface = background,
    onSurface = text,
    surfaceVariant = container,
    onSurfaceVariant = secondaryText,
    surfaceTint = background,
    inverseSurface = fill,
    inverseOnSurface = onFill,
    error = red,
    onError = onFill,
    errorContainer = selectedText,
    onErrorContainer = text,
    outline = buttonBorder,
    outlineVariant = divider,
    scrim = Color.Black,
    surfaceBright = background,
    surfaceDim = background,
    surfaceContainer = container,
    surfaceContainerHigh = container,
    surfaceContainerHighest = container,
    surfaceContainerLow = container,
    surfaceContainerLowest = background,
    // 4.6의 표에 없는 역할. 앱에서 쓰지 않지만 기본 보라색이 남지 않도록 무채색으로 채운다.
    primaryFixed = selectedText,
    primaryFixedDim = selectedText,
    onPrimaryFixed = text,
    onPrimaryFixedVariant = text,
    secondaryFixed = selectedText,
    secondaryFixedDim = selectedText,
    onSecondaryFixed = text,
    onSecondaryFixedVariant = text,
    tertiaryFixed = selectedText,
    tertiaryFixedDim = selectedText,
    onTertiaryFixed = text,
    onTertiaryFixedVariant = text,
)
