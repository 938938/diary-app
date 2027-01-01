package com.localdiary.app

import android.app.UiModeManager
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.util.TypedValue
import android.view.View
import androidx.activity.ComponentDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ThemeMode
import com.localdiary.app.ui.theme.DarkColors
import com.localdiary.app.ui.theme.LightColors
import com.localdiary.app.ui.theme.ThemeChoice
import com.localdiary.app.widget.WriteWidget
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

private const val FOLLOW = "휴대폰 설정 따르기"
private const val LIGHT = "밝게"
private const val DARK = "어둡게"

/**
 * 화면 모드 고르기(F6). 안드로이드 12부터는 시스템이 화면을 다시 만들지만 Robolectric은 하지 않으므로
 * 앱이 시스템에 알린 값을 확인하고 [choose]가 대신 다시 만든다. 그 아래 버전에서는 앱이 스스로 다시 만든다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class ThemeTest : HomeScreenTest() {
    private val quick get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction()))
    private val bySystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun phone(night: Boolean) = RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")

    /** 앱을 완전히 닫았다 켤 때처럼 파일에서 새로 읽은 값. */
    private fun saved() = Settings(app).themeMode()

    private fun prefs() = app.getSharedPreferences(Settings.FILE_NAME, Context.MODE_PRIVATE)

    private fun openDialog() {
        compose.onNodeWithContentDescription("메뉴").performClick()
        click("화면 모드")
        waitForText(FOLLOW)
    }

    private fun closeDialog() {
        click("닫기")
        waitUntil { !exists(FOLLOW) }
    }

    private fun picked() = compose.onAllNodes(expectValue(SemanticsProperties.Selected, true) and hasAnyAncestor(isDialog()))
        .fetchSemanticsNodes().single().config[SemanticsProperties.Text].single().text

    private fun ActivityScenario<MainActivity>.activity(): MainActivity {
        lateinit var activity: MainActivity
        onActivity { activity = it }
        return activity
    }

    /** 열린 창에서 [name]을 고르고 화면이 다시 만들어지기를 기다린다. */
    private fun ActivityScenario<MainActivity>.choose(name: String) {
        val before = activity()
        click(name)
        compose.waitForIdle()
        if (bySystem) {
            assertSame("시스템이 할 일을 앱이 한 번 더 한다", before, activity())
            recreate()
        }
        waitUntil { activity() !== before }
        waitForText(FOLLOW)
        assertEquals("창이 그대로 떠 있고 고른 것이 표시된다", name, picked())
    }

    private fun ActivityScenario<MainActivity>.assertLooks(colors: ColorScheme) = activity().assertLooks(colors)

    /** 화면 바탕, 창 바탕, 시작 화면이 쓰는 테마 값, 막대 아이콘이 모두 [colors]의 모드다. */
    private fun MainActivity.assertLooks(colors: ColorScheme) {
        compose.waitForIdle()
        val dark = colors === DarkColors
        // 메인의 왼쪽 아래에는 아무것도 그리지 않는다.
        val pixels = compose.onNode(isRoot() and !isDialog() and !hasAnyDescendant(isDialog())).captureToImage().toPixelMap()
        assertEquals(colors.background, pixels[2, pixels.height - 2])
        compose.runOnUiThread {
            assertEquals(colors.background.toArgb(), (window.decorView.background as ColorDrawable).color)
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals("상태 표시줄", !dark, bars.isAppearanceLightStatusBars)
            assertEquals("내비게이션 막대", !dark, bars.isAppearanceLightNavigationBars)
            val value = TypedValue()
            theme.resolveAttribute(android.R.attr.windowLightStatusBar, value, true)
            assertEquals(!dark, value.data != 0)
        }
    }

    private fun told() = shadowOf(app.getSystemService(UiModeManager::class.java)).applicationNightMode

    // 1, 2

    @Test
    fun `처음에는 휴대폰 설정을 따르고 밝은 폰이면 밝고 어두운 폰이면 어둡다`() {
        for ((night, colors) in listOf(false to LightColors, true to DarkColors)) {
            phone(night)
            inApp { scenario ->
                scenario.assertLooks(colors)
                openDialog()
                assertEquals(FOLLOW, picked())
                closeDialog()
            }
        }
        assertEquals(ThemeMode.SYSTEM, saved())
    }

    @Test
    fun `고르면 휴대폰 설정과 상관없이 바로 그 모드가 되고 돌리면 다시 휴대폰을 따른다`() {
        for (night in listOf(false, true)) {
            phone(night)
            val phoneColors = if (night) DarkColors else LightColors
            inApp { scenario ->
                openDialog()
                for ((name, colors) in listOf(DARK to DarkColors, LIGHT to LightColors, DARK to DarkColors, FOLLOW to phoneColors)) {
                    scenario.choose(name)
                    scenario.assertLooks(colors)
                    if (bySystem) {
                        val expected = mapOf(
                            FOLLOW to UiModeManager.MODE_NIGHT_AUTO,
                            LIGHT to UiModeManager.MODE_NIGHT_NO,
                            DARK to UiModeManager.MODE_NIGHT_YES,
                        )
                        assertEquals(expected[name], told())
                    }
                }
                closeDialog()
                // 이제 휴대폰 설정이 바뀌면 따라간다.
                phone(!night)
                scenario.recreate()
                waitForHome()
                scenario.assertLooks(if (night) LightColors else DarkColors)
            }
        }
    }

    /** Robolectric은 켜진 화면에 휴대폰 설정을 그대로 덮어써 고른 모드를 지운다. 실제 시스템과 달라, 닫은 동안에만 바꾼다. */
    @Test
    fun `밝게나 어둡게를 고른 뒤에는 휴대폰 설정이 바뀌어도 그대로다`() {
        for ((name, colors) in listOf(DARK to DarkColors, LIGHT to LightColors)) {
            inApp { scenario ->
                openDialog()
                scenario.choose(name)
                closeDialog()
            }
            for (night in listOf(true, false)) {
                phone(night)
                inApp { scenario ->
                    scenario.assertLooks(colors)
                    openDialog()
                    assertEquals(name, picked())
                    closeDialog()
                }
            }
        }
    }

    @Test
    fun `화면이 다시 만들어져도 쓰지 않던 입력칸이 저절로 선택되지 않는다`() = inApp { scenario ->
        repeat(2) {
            scenario.recreate()
            waitForHome()
            compose.waitForIdle()
            assertFalse(exists("넓게 쓰기"))
            assertExpanded()
        }
        quick.performTextInput("눌러서 쓰는 것은 그대로 된다")
        waitForText("넓게 쓰기")
        click("저장")
        waitForText("눌러서 쓰는 것은 그대로 된다")
        waitUntil { !exists("넓게 쓰기") }
    }

    @Test
    fun `이미 고른 것을 다시 눌러도 화면을 다시 만들지 않는다`() = inApp { scenario ->
        val before = scenario.activity()
        openDialog()
        compose.onNode(hasText(FOLLOW)).performClick()
        compose.waitForIdle()
        assertSame(before, scenario.activity())
        assertEquals(FOLLOW, picked())
    }

    // 3

    @Test
    fun `고른 모드는 새로 켜도 첫 화면부터 적용되고 시스템에도 다시 알린다`() {
        for ((mode, colors, system) in listOf(
            Triple(ThemeMode.DARK, DarkColors, UiModeManager.MODE_NIGHT_YES),
            Triple(ThemeMode.LIGHT, LightColors, UiModeManager.MODE_NIGHT_NO),
        )) {
            phone(night = mode == ThemeMode.LIGHT)
            Settings(app).recordThemeMode(mode)
            // 파일에서 새로 읽는 새 앱과 같다.
            val fresh = ThemeChoice(app, Settings(app))
            assertEquals(mode, fresh.mode.value)
            app.theme.choose(mode)
            // 일기를 남기고 지웠다 깔면 시스템만 고른 모드를 잊는다.
            if (bySystem) app.getSystemService(UiModeManager::class.java).setApplicationNightMode(UiModeManager.MODE_NIGHT_AUTO)
            val controller = Robolectric.buildActivity(MainActivity::class.java).create()
            compose.runOnUiThread {
                val window = controller.get().window
                assertEquals("첫 장면 전", colors.background.toArgb(), (window.decorView.background as ColorDrawable).color)
            }
            if (bySystem) assertEquals(system, told())
            controller.start().postCreate(null).resume().visible()
            waitForHome()
            controller.get().assertLooks(colors)
            controller.pause().stop().destroy()
            await { app.store.inOrder {}.await() }
        }
    }

    @Test
    fun `고른 모드는 정해 둔 이름으로 설정 파일에만 적힌다`() {
        inApp { scenario ->
            for ((name, text) in listOf(DARK to "dark", LIGHT to "light", DARK to "dark", FOLLOW to "system")) {
                if (!exists(FOLLOW)) openDialog()
                scenario.choose(name)
                assertEquals(text, prefs().getString("theme_mode", null))
                val file = File(app.dataDir, "shared_prefs/settings.xml")
                waitUntil { file.exists() && ">$text<" in file.readText() }
            }
            closeDialog()
        }
    }

    @Test
    fun `저장된 값이 없거나 잘못되면 휴대폰 설정을 따르고 멈추지 않는다`() {
        assertEquals(ThemeMode.SYSTEM, saved())
        for (write in listOf<(SharedPreferences.Editor) -> Unit>(
            { it.putString("theme_mode", "sepia") },
            { it.putString("theme_mode", "") },
            { it.putString("theme_mode", "DARK") },
            { it.putInt("theme_mode", 2) },
        )) {
            prefs().edit().clear().also(write).commit()
            assertEquals(ThemeMode.SYSTEM, saved())
        }
        phone(night = true)
        inApp { it.assertLooks(DarkColors) }
    }

    @Test
    fun `설정 파일이 깨져 있어도 켜지고 모드를 고를 수 있다`() {
        File(app.dataDir, "shared_prefs").apply { mkdirs() }.resolve("settings.xml").writeText("<쓰레기")
        inApp { scenario ->
            openDialog()
            assertEquals(FOLLOW, picked())
            scenario.choose(DARK)
            scenario.assertLooks(DarkColors)
            closeDialog()
        }
        assertEquals(ThemeMode.DARK, saved())
    }

    // 4

    @Test
    fun `모드를 바꿔도 선택한 날짜, 보던 달, 입력칸의 글이 그대로이고 저장되지 않는다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        waitUntil { compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
        quick.performTextInput("쓰던 글\n둘째 줄")
        pullDown()
        nextMonth("2027년 2월")
        openDialog()
        for (name in listOf(DARK, LIGHT, FOLLOW)) {
            scenario.choose(name)
            assertTrue(exists("2027년 2월"))
            assertEquals("쓰던 글\n둘째 줄", quick.text())
            assertEquals(1, app.store.openUids.size)
        }
        closeDialog()
        assertEquals(emptyList<Row>(), app.entryRows())
        waitForText("1월 8일 (금)")
        click("저장")
        waitUntil { app.entryRows().isNotEmpty() }
        assertEquals("2027-01-08" to "쓰던 글\n둘째 줄", app.entryRows().single().let { it.date to it.content })
    }

    @Test
    fun `쓰기 화면을 연 채 모드가 바뀌어도 글과 날짜가 그대로다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        click("1월 8일 일기 쓰기")
        waitUntil { hasEditor() }
        editor.performTextInput("쓰던 글")
        for (night in listOf(true, false)) {
            phone(night)
            scenario.recreate()
            waitUntil { hasEditor() }
            assertEquals("쓰던 글", editor.text())
            waitForText("2027년 1월 8일 (금)")
            assertEquals(if (night) DarkColors.onSurface else LightColors.onSurface, editor.color())
        }
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `모드를 고르자마자 위젯을 눌러도 입력칸의 글은 저장되고 오늘의 새 일기가 하나만 열린다`() {
        for (held in listOf(false, true)) inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitUntil { compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
            quick.performTextInput("쓰던 글 $held")
            openDialog()
            val gate = CompletableDeferred<Unit>()
            if (held) app.store.inOrder { gate.await() }
            val before = scenario.activity()
            click(if (held) LIGHT else DARK)
            scenario.onActivity {
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(WriteWidget.WRITE_TODAY))
            }
            if (bySystem) scenario.recreate()
            waitUntil { scenario.activity() !== before }
            compose.waitForIdle()
            gate.complete(Unit)
            waitUntil { hasEditor() && exists("2027년 1월 15일 (금)") }
            assertEquals("", editor.text())
            assertFalse("작은 창이 새 화면을 가린다", exists(FOLLOW))
            assertEquals(1, app.store.openUids.size)
            assertEquals("2027-01-08" to "쓰던 글 $held", app.entryRows().last().let { it.date to it.content })
            scenario.pressBack()
            waitForHome()
            compose.waitForIdle()
            assertFalse("쓰기 화면이 또 열렸다", hasEditor())
            assertFalse("창이 되살아났다", exists(FOLLOW))
        }
        assertEquals(2, app.entryRows().size)
    }

    // 5

    @Test
    fun `모드를 바꿔도 일기 파일과 백업 파일의 내용은 같다`() {
        app.addEntry("2027-01-15", "일기")
        fun backup(): String {
            val file = Uri.parse("content://files/theme")
            app.backup.backUp(file)
            waitUntil { file in app.backupFiles.contents && app.backup.state.value !is BackupState.Working }
            app.backup.dismiss()
            return app.backupFiles.contents.remove(file)!!.decodeToString()
        }
        val before = backup()
        app.theme.choose(ThemeMode.DARK)
        assertEquals(before, backup())
    }

    // A13

    @Test
    fun `앱에서 모드를 바꿔도 위젯은 휴대폰 설정의 색 그대로다`() {
        fun widget(): IntArray {
            val widgets = shadowOf(AppWidgetManager.getInstance(app))
            val view = widgets.getViewFor(widgets.createWidget(WriteWidget::class.java, R.layout.write_widget))
            val exactly = View.MeasureSpec.makeMeasureSpec(60, View.MeasureSpec.EXACTLY)
            view.measure(exactly, exactly)
            view.layout(0, 0, 60, 60)
            val bitmap = Bitmap.createBitmap(60, 60, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            return IntArray(3600).also { bitmap.getPixels(it, 0, 60, 0, 0, 60, 60) }
        }
        for ((night, colors, other) in listOf(Triple(false, LightColors, DARK), Triple(true, DarkColors, LIGHT))) {
            phone(night)
            val before = widget()
            assertTrue(colors.surfaceContainer.toArgb() in before.toSet())
            inApp { scenario ->
                openDialog()
                scenario.choose(other)
                assertArrayEquals(before, widget())
                closeDialog()
            }
            assertArrayEquals(before, widget())
        }
    }

    // 창과 시작 화면

    @Test
    fun `창은 고를 것 세 개와 닫기뿐이고 바깥이나 뒤로 가기로도 닫히며 두 모드에서 무채색이다`() = inApp { scenario ->
        openDialog()
        val rows = compose.onAllNodes(keyIsDefined(SemanticsProperties.Selected) and hasAnyAncestor(isDialog())).fetchSemanticsNodes()
        assertEquals(listOf(FOLLOW, LIGHT, DARK), rows.map { it.config[SemanticsProperties.Text].single().text })
        assertTrue(rows.all { it.size.height >= 48 })
        for (name in listOf(DARK, LIGHT)) {
            scenario.choose(name)
            // 그 아래 버전에서는 테스트 도구가 창을 그리지 못한다.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) continue
            val pixels = compose.onNode(isDialog()).captureToImage().toPixelMap()
            val colored = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { pixels[it, y] } }.toSet()
                .filter { it.red != it.green || it.green != it.blue }
            assertEquals(emptyList<Color>(), colored)
        }
        tapOutside(dialog())
        waitUntil { !exists(FOLLOW) }
        openDialog()
        compose.runOnUiThread { (dialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        waitUntil { !exists(FOLLOW) }
        assertFalse(scenario.activity().isFinishing)
    }

    @Test
    fun `시작 미리보기는 고른 모드를 모르는 안드로이드 11 이하에서만 끈다`() {
        val values = app.obtainStyledAttributes(R.style.Theme_Diary, intArrayOf(android.R.attr.windowDisablePreview))
        assertEquals(!bySystem, values.getBoolean(0, bySystem))
        values.recycle()
    }
}
