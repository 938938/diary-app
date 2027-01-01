package com.localdiary.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import com.localdiary.app.MainActivity
import com.localdiary.app.R
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.data.DiaryDatabase
import com.localdiary.app.ui.theme.DarkColors
import com.localdiary.app.ui.theme.LightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

private const val ANDROID = "http://schemas.android.com/apk/res/android"

/** 홈 화면에 놓인 위젯의 모양과 누르면 보내는 것(설계 1.6). 화면 밀도는 1dp가 1픽셀이다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestDiaryApp::class, sdk = [26, 35], qualifiers = "mdpi")
class WriteWidgetTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp

    /** 홈 화면처럼 위젯을 놓고 그려진 것을 돌려준다. */
    private fun place(): View {
        val widgets = shadowOf(AppWidgetManager.getInstance(app))
        return widgets.getViewFor(widgets.createWidget(WriteWidget::class.java, R.layout.write_widget))
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { group.getChildAt(it).all() } } ?: emptyList())

    private fun View.draw(width: Int, height: Int): Bitmap {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, height)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    }

    /** 칠해진 곳의 왼쪽, 위, 오른쪽, 아래. */
    private fun Bitmap.painted(): List<Int> {
        val points = (0 until width).flatMap { x -> (0 until height).map { x to it } }.filter { (x, y) -> Color.alpha(getPixel(x, y)) > 128 }
        return listOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first } + 1, points.maxOf { it.second } + 1)
    }

    private fun Bitmap.colors() = (0 until width).flatMap { x -> (0 until height).map { getPixel(x, it) } }.filter { Color.alpha(it) == 255 }

    @Test
    fun `누르면 날짜 없이 이 앱의 쓰기 동작만 보내고 다른 앱이 바꿀 수 없다`() {
        place().performClick()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(ComponentName(app, MainActivity::class.java), intent.component)
        assertEquals(WriteWidget.WRITE_TODAY, intent.action)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        assertEquals(flags, intent.flags and flags)
        assertTrue(intent.extras?.isEmpty ?: true)
        assertEquals(null, intent.data)

        val pending = PendingIntent.getActivity(app, 0, Intent(intent).setFlags(0), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        assertTrue(shadowOf(pending).isImmutable)
    }

    @Test
    fun `위젯을 놓고 눌러도 일기 파일을 만들거나 열지 않는다`() {
        place().performClick()
        assertFalse(app.getDatabasePath(DiaryDatabase.FILE_NAME).exists())
    }

    @Test
    fun `보이는 글자가 없고 화면 읽기 기능은 오늘 일기 쓰기라고 읽으며 칸 전체가 눌린다`() {
        val views = place().all()
        assertEquals(emptyList<View>(), views.filterIsInstance<TextView>())
        assertEquals(listOf("오늘 일기 쓰기"), views.mapNotNull { it.contentDescription?.toString() })
        val pressed = views.single { it.hasOnClickListeners() }
        pressed.rootView.draw(80, 100)
        assertEquals(80 to 100, pressed.width to pressed.height)
    }

    @Test
    fun `바탕과 그림은 칸 가운데에 있고 칸이 길쭉하거나 작아도 늘어나거나 잘리지 않는다`() {
        val widget = place()
        for ((cell, expected) in mapOf(
            (80 to 100) to listOf(12, 22, 68, 78),
            (57 to 90) to listOf(0, 17, 56, 73),
            (40 to 60) to listOf(0, 10, 40, 50),
        )) {
            val painted = widget.draw(cell.first, cell.second).painted()
            painted.zip(expected).forEach { (actual, wanted) -> assertTrue("$cell: $painted", actual - wanted in -1..1) }
        }
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun `휴대폰이 밝으면 테마의 밝은 색이고 무채색이다`() = checkColors(LightColors.surfaceContainer.toArgb(), LightColors.onSurface.toArgb())

    @Test
    @Config(qualifiers = "+night")
    fun `휴대폰이 어두우면 테마의 어두운 색이고 무채색이다`() = checkColors(DarkColors.surfaceContainer.toArgb(), DarkColors.onSurface.toArgb())

    private fun checkColors(background: Int, pencil: Int) {
        assertEquals(background, app.getColor(R.color.container))
        assertEquals(pencil, app.getColor(R.color.text))
        val preview = ImageView(app).apply { setImageResource(info().getAttributeResourceValue(ANDROID, "previewImage", 0)) }
        for (view in listOf(place(), preview)) {
            val colors = view.draw(56, 56).colors()
            // 나머지는 두 색의 경계에 섞인 색이다.
            assertEquals(listOf(background, pencil), colors.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(2).map { it.key })
            assertTrue(colors.all { Color.red(it) == Color.green(it) && Color.green(it) == Color.blue(it) })
        }
    }

    @Test
    fun `한 칸이고 늘릴 수 없으며 스스로 갱신하지 않고 고르는 화면에도 같은 모양이 나온다`() {
        val info = info()
        assertEquals(1, info.getAttributeIntValue(ANDROID, "targetCellWidth", 0))
        assertEquals(1, info.getAttributeIntValue(ANDROID, "targetCellHeight", 0))
        assertEquals("40.0dip", info.getAttributeValue(ANDROID, "minWidth"))
        assertEquals("40.0dip", info.getAttributeValue(ANDROID, "minHeight"))
        assertEquals("none", 0, info.getAttributeIntValue(ANDROID, "resizeMode", -1))
        assertEquals(0, info.getAttributeIntValue(ANDROID, "updatePeriodMillis", -1))
        assertEquals(R.layout.write_widget, info.getAttributeResourceValue(ANDROID, "initialLayout", 0))
        assertEquals(R.layout.write_widget, info.getAttributeResourceValue(ANDROID, "previewLayout", 0))
        assertEquals(R.drawable.write_widget, info.getAttributeResourceValue(ANDROID, "previewImage", 0))
    }

    @Test
    fun `고르는 화면의 이름은 오늘 일기 쓰기이고 다른 앱이 위젯을 부를 수 없다`() {
        val receiver = app.packageManager.getReceiverInfo(ComponentName(app, WriteWidget::class.java), PackageManager.GET_META_DATA)
        assertEquals("오늘 일기 쓰기", receiver.loadLabel(app.packageManager).toString())
        assertEquals(R.xml.write_widget_info, receiver.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER))
        assertFalse(receiver.exported)
    }

    private fun info() = app.resources.getXml(R.xml.write_widget_info).also { while (it.next() != XmlPullParser.START_TAG) continue }
}
