package com.localdiary.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 기대값은 docs/design.md 1.8의 표에서 옮겼다. 안드로이드 없이 JVM에서 실행한다. */
class DiaryColorsTest {
    private val modes = mapOf("밝은 모드" to LightColors, "어두운 모드" to DarkColors)

    @Test
    fun `강조색과 빨강은 tertiary와 error에 있다`() {
        assertHex("#2A6F73", LightColors.tertiary)
        assertHex("#B23A3A", LightColors.error)
        assertHex("#7FBFC2", DarkColors.tertiary)
        assertHex("#E8918B", DarkColors.error)
    }

    @Test
    fun `강조색과 빨강을 뺀 모든 역할은 회색조다`() {
        for ((mode, colors) in modes) {
            val roles = colors.roles()
            // 라이브러리가 바뀌어 역할을 읽지 못하면 아래 검사가 아무것도 확인하지 않고 통과한다.
            assertTrue("읽은 역할: ${roles.keys}", roles.size >= 48 && roles.keys.containsAll(setOf("tertiary", "error")))
            for ((role, color) in roles - setOf("tertiary", "error")) {
                assertTrue("$mode $role ${color.hex()}", color.red == color.green && color.green == color.blue)
                assertEquals("$mode $role 불투명도", 1f, color.alpha)
            }
        }
    }

    @Test
    fun `무채색은 설계의 값이 정해진 역할에 들어 있다`() {
        LightColors.assertRoles(
            "background" to "#FFFFFF", "surface" to "#FFFFFF", "surfaceTint" to "#FFFFFF",
            "surfaceContainer" to "#F5F5F5", "surfaceContainerHigh" to "#F5F5F5",
            "onBackground" to "#1A1A1A", "onSurface" to "#1A1A1A", "onSurfaceVariant" to "#595959",
            "outlineVariant" to "#D9D9D9", "outline" to "#767676",
            "primary" to "#1A1A1A", "onPrimary" to "#FFFFFF", "primaryContainer" to "#D9D9D9",
            "scrim" to "#000000",
        )
        DarkColors.assertRoles(
            "background" to "#121212", "surface" to "#121212", "surfaceTint" to "#121212",
            "surfaceContainer" to "#1E1E1E", "surfaceContainerHigh" to "#1E1E1E",
            "onBackground" to "#EDEDED", "onSurface" to "#EDEDED", "onSurfaceVariant" to "#B3B3B3",
            "outlineVariant" to "#3A3A3A", "outline" to "#8C8C8C",
            "primary" to "#EDEDED", "onPrimary" to "#121212", "primaryContainer" to "#4A4A4A",
            "scrim" to "#000000",
        )
    }

    @Test
    fun `글자와 바탕의 명암비는 4_5 이상이다`() {
        for ((mode, colors) in modes) {
            val texts = mapOf(
                "글자" to colors.onSurface,
                "보조 글자" to colors.onSurfaceVariant,
                "강조색" to colors.tertiary,
                "빨강" to colors.error,
            )
            for ((name, text) in texts) {
                assertReadable("$mode 배경 위의 $name", text, colors.background)
                assertReadable("$mode 작은 창 위의 $name", text, colors.surfaceContainer)
            }
            assertReadable("$mode 채움 위의 글자", colors.onPrimary, colors.primary)
        }
    }

    @Test
    fun `바로 입력칸의 안내 글자는 보조 글자보다 연하고 배경과 3 이상 차이 난다`() {
        assertHex("#8C8C8C", LightHint)
        assertHex("#7F7F7F", DarkHint)
        for ((mode, hint) in mapOf("밝은 모드" to LightHint, "어두운 모드" to DarkHint)) {
            val colors = modes.getValue(mode)
            val ratio = contrast(hint, colors.background)
            println("%s 안내 글자: %.1f".format(mode, ratio))
            assertTrue("$mode 명암비 $ratio", ratio >= 3)
            assertTrue("$mode 보조 글자보다 연하지 않다", ratio < contrast(colors.onSurfaceVariant, colors.background))
        }
    }

    /** 기대값은 1.0의 모든 역할이다. 안내 글자를 연하게 하면서 다른 색이 함께 바뀌면 안 된다. */
    @Test
    fun `모든 역할의 색이 1_0과 같다`() {
        fun expected(
            background: String, container: String, text: String, secondary: String, divider: String, border: String,
            fill: String, onFill: String, selected: String, accent: String, red: String,
        ) = listOf(
            background to "background surface surfaceBright surfaceDim surfaceContainerLowest surfaceTint",
            container to "surfaceVariant surfaceContainer surfaceContainerLow surfaceContainerHigh surfaceContainerHighest",
            text to "onBackground onSurface onPrimaryContainer onSecondaryContainer onTertiaryContainer onErrorContainer " +
                "onPrimaryFixed onPrimaryFixedVariant onSecondaryFixed onSecondaryFixedVariant onTertiaryFixed onTertiaryFixedVariant",
            secondary to "onSurfaceVariant", divider to "outlineVariant", border to "outline",
            fill to "primary secondary inverseSurface",
            onFill to "onPrimary onSecondary onTertiary onError inverseOnSurface inversePrimary",
            selected to "primaryContainer secondaryContainer tertiaryContainer errorContainer primaryFixed primaryFixedDim " +
                "secondaryFixed secondaryFixedDim tertiaryFixed tertiaryFixedDim",
            accent to "tertiary", red to "error", "#000000" to "scrim",
        ).flatMap { (hex, roles) -> roles.split(" ").map { it to hex } }.toMap().toSortedMap()
        val light = expected(
            "#FFFFFF", "#F5F5F5", "#1A1A1A", "#595959", "#D9D9D9", "#767676", "#1A1A1A", "#FFFFFF", "#D9D9D9", "#2A6F73", "#B23A3A",
        )
        val dark = expected(
            "#121212", "#1E1E1E", "#EDEDED", "#B3B3B3", "#3A3A3A", "#8C8C8C", "#EDEDED", "#121212", "#4A4A4A", "#7FBFC2", "#E8918B",
        )
        for ((colors, roles) in listOf(LightColors to light, DarkColors to dark)) {
            assertEquals(roles, colors.roles().mapValues { it.value.hex() }.toSortedMap())
        }
        assertHex("#8C8C8C", LightDisabledText)
        assertHex("#6E6E6E", DarkDisabledText)
    }

    @Test
    fun `연한 색은 메인의 안내 글자에만 쓴다`() {
        val used = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { file ->
            file.readLines().filter { "LocalHintColor" in it && !it.startsWith("import") }.map { file.name to it.trim() }
        }.filter { it.first != "Theme.kt" }.toList()
        assertEquals(listOf("QuickInputView.kt" to "color = LocalHintColor.current,"), used)
    }

    private fun assertReadable(what: String, text: Color, background: Color) {
        val ratio = contrast(text, background)
        println("%s: %.1f".format(what, ratio))
        assertTrue("$what 명암비 $ratio", ratio >= 4.5)
    }

    /** WCAG 2의 명암비. https://www.w3.org/TR/WCAG22/#dfn-contrast-ratio */
    private fun contrast(a: Color, b: Color): Double {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun ColorScheme.assertRoles(vararg expected: Pair<String, String>) {
        val roles = roles()
        for ((role, hex) in expected) assertEquals(role, hex, roles.getValue(role).hex())
    }

    /** 라이브러리에 새로 생긴 역할도 놓치지 않도록 이름을 적지 않고 게터를 모두 읽는다. 예: getPrimary-0d7_KjU */
    private fun ColorScheme.roles(): Map<String, Color> = ColorScheme::class.java.methods
        .filter { it.name.startsWith("get") && it.returnType == Long::class.java && it.parameterCount == 0 }
        .associate { method ->
            val role = method.name.removePrefix("get").substringBefore('-').replaceFirstChar(Char::lowercase)
            role to Color((method.invoke(this) as Long).toULong())
        }

    private fun assertHex(expected: String, actual: Color) = assertEquals(expected, actual.hex())

    private fun Color.hex() = "#%06X".format(toArgb() and 0xFFFFFF)
}
