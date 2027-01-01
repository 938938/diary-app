package com.localdiary.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
