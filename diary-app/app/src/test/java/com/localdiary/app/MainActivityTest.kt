package com.localdiary.app

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.view.WindowCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 지원하는 가장 낮은 버전(26)과 이 Mac에서 시험할 수 있는 가장 높은 버전(35)에서 앱을 켜 본다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 35])
class MainActivityTest {
    @get:Rule(order = 0)
    val mainThread = MainThreadRule()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    @Config(qualifiers = "notnight")
    fun `밝은 설정이면 흰 화면에 어두운 막대 아이콘으로 켜진다`() {
        assertEquals(Color(0xFFFFFFFF), cornerPixel())
        assertBarIconsAreDark(true)
    }

    @Test
    @Config(qualifiers = "night")
    fun `어두운 설정이면 어두운 화면에 밝은 막대 아이콘으로 켜진다`() {
        assertEquals(Color(0xFF121212), cornerPixel())
        assertBarIconsAreDark(false)
    }

    /** 실제 시계를 쓰는 테스트라 날짜에 따라 달력 모양이 다르다. 아무것도 그리지 않는 왼쪽 아래를 본다. */
    private fun cornerPixel(): Color {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        return pixels[2, pixels.height - 2]
    }

    private fun assertBarIconsAreDark(dark: Boolean) = compose.runOnIdle {
        val window = compose.activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals("상태 표시줄", dark, bars.isAppearanceLightStatusBars)
        assertEquals("내비게이션 막대", dark, bars.isAppearanceLightNavigationBars)
    }

    @Test
    fun `앱이 만든 모든 화면은 세로로 고정되어 있다`() {
        val app = compose.activity.packageManager.getPackageInfo(compose.activity.packageName, PackageManager.GET_ACTIVITIES)
        val own = app.activities!!.filter { it.name.startsWith("com.localdiary.app") }
        assertEquals(listOf(MainActivity::class.java.name), own.map { it.name })
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, own.single().screenOrientation)
    }
}
