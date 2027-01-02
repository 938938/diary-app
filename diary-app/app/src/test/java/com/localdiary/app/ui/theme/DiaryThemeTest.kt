package com.localdiary.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.localdiary.app.R
import com.localdiary.app.MainThreadRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class DiaryThemeTest {
    @get:Rule(order = 0)
    val mainThread = MainThreadRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private lateinit var colors: ColorScheme
    private lateinit var selection: TextSelectionColors

    private fun readTheme() {
        compose.setContent {
            DiaryTheme(isSystemInDarkTheme()) {
                colors = MaterialTheme.colorScheme
                selection = LocalTextSelectionColors.current
            }
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `휴대폰 설정이 밝으면 밝은 구성을 쓴다`() {
        readTheme()
        assertEquals(LightColors.background, colors.background)
        assertEquals(LightColors.onSurface, colors.onSurface)
    }

    @Test
    @Config(qualifiers = "night")
    fun `휴대폰 설정이 어두우면 어두운 구성을 쓴다`() {
        readTheme()
        assertEquals(DarkColors.background, colors.background)
        assertEquals(DarkColors.onSurface, colors.onSurface)
    }

    @Test
    fun `글자를 고를 때의 색은 글자 색과 고른 글자의 바탕이다`() {
        readTheme()
        assertEquals(TextSelectionColors(Color(0xFF1A1A1A), Color(0xFFD9D9D9)), selection)
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `시작 화면 배경은 밝은 구성과 같다`() {
        assertEquals(LightColors.background, backgroundResource())
    }

    @Test
    @Config(qualifiers = "night")
    fun `시작 화면 배경은 어두운 구성과 같다`() {
        assertEquals(DarkColors.background, backgroundResource())
    }

    private fun backgroundResource() = Color(RuntimeEnvironment.getApplication().getColor(R.color.background))
}
