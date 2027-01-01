package com.localdiary.app

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.ui.graphics.toArgb
import com.localdiary.app.ui.theme.DarkColors
import com.localdiary.app.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot

/** 앱 아이콘과 앱을 지울 때의 선택지(F6). 화면 밀도는 1dp가 1픽셀이다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestDiaryApp::class, sdk = [26, 35], qualifiers = "mdpi")
class AppIconTest {
    private val app = RuntimeEnvironment.getApplication()
    private val icon get() = app.getDrawable(app.applicationInfo.icon) as AdaptiveIconDrawable

    private fun Drawable.paint() = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888).also {
        setBounds(0, 0, 108, 108)
        draw(Canvas(it))
    }

    private fun Bitmap.points() = (0 until 108).flatMap { x -> (0 until 108).map { x to it } }

    @Test
    fun `앞 그림은 안전한 원 안에 있고 작게 줄여도 보일 만큼 크다`() {
        val picture = icon.foreground.paint()
        val painted = picture.points().filter { (x, y) -> Color.alpha(picture.getPixel(x, y)) > 0 }
        assertTrue(painted.all { (x, y) -> hypot(x + 0.5 - 54, y + 0.5 - 54) <= 33 })
        assertEquals("가로 가운데", 107, painted.minOf { it.first } + painted.maxOf { it.first })
        assertEquals("세로 가운데", 107, painted.minOf { it.second } + painted.maxOf { it.second })
        assertTrue(painted.maxOf { it.second } - painted.minOf { it.second } + 1 >= 48)
    }

    @Test
    fun `바탕과 앞 그림은 무채색이고 시작 화면의 두 바탕 어디에서도 묻히지 않는다`() {
        val background = (icon.background as ColorDrawable).color
        val page = icon.foreground.paint().getPixel(68, 74)
        for (color in listOf(background, page)) {
            assertEquals(255, Color.alpha(color))
            assertTrue(Color.red(color) == Color.green(color) && Color.green(color) == Color.blue(color))
        }
        assertTrue(contrast(page, background) > 10)
        // 밝은 시작 화면에는 바탕까지 그려지고, 어두운 시작 화면에는 바탕이 비슷해 앞 그림만 나올 수 있다.
        assertTrue(contrast(background, LightColors.background.toArgb()) > 10)
        assertTrue(contrast(page, DarkColors.background.toArgb()) > 10)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (dark, light) = listOf(Color.luminance(a), Color.luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    @Test
    fun `안드로이드 13부터 쓰는 한 가지 색 그림이 있고 줄이 뚫려 있다`() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val picture = icon.monochrome!!.paint()
        assertEquals("종이", 255, Color.alpha(picture.getPixel(68, 74)))
        assertEquals("책등", 0, Color.alpha(picture.getPixel(43, 54)))
        assertEquals("첫 줄", 0, Color.alpha(picture.getPixel(59, 42)))
    }

    @Test
    fun `위젯과 다른 그림이고 이름이 있으며 앱을 지울 때 일기를 남길지 묻는다`() {
        assertNotEquals(R.drawable.write_widget, app.applicationInfo.icon)
        assertEquals(R.mipmap.ic_launcher, app.applicationInfo.icon)
        assertNotNull(app.applicationInfo.loadLabel(app.packageManager))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val asks = ApplicationInfo::class.java.getMethod("hasFragileUserData").invoke(app.applicationInfo)
            assertEquals(true, asks)
        }
    }
}
