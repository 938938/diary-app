package com.localdiary.app

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.UiModeManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.util.TypedValue
import android.view.View
import androidx.activity.ComponentDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.geometry.Offset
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ThemeMode
import com.localdiary.app.ui.theme.DarkColors
import com.localdiary.app.ui.theme.DarkHint
import com.localdiary.app.ui.theme.LightColors
import com.localdiary.app.ui.theme.LightHint
import com.localdiary.app.ui.theme.ThemeChoice
import com.localdiary.app.widget.WriteWidget
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

private const val FOLLOW = "휴대폰 설정 따르기"
private const val LIGHT = "밝게"
private const val DARK = "어둡게"
private const val HINT = "여기에 바로 쓰기"

private val SYSTEM_MODES = mapOf(
    FOLLOW to UiModeManager.MODE_NIGHT_AUTO,
    LIGHT to UiModeManager.MODE_NIGHT_NO,
    DARK to UiModeManager.MODE_NIGHT_YES,
)

/**
 * 화면 모드 고르기(F6)와 다시 만들지 않고 색만 바꾸기(F13). 안드로이드 12부터는 시스템이 고른 모드를 화면의 밤 설정에 덮어써 알려 주지만
 * Robolectric은 하지 않으므로, 앱이 시스템에 알린 값을 확인하고 [choose]가 대신 알린다. 그 아래 버전의 시스템은 아무것도 알리지 않는다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class ThemeTest : HomeScreenTest() {
    private val quick get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction()))
    private val bySystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private var phoneIsDark = false

    /** 앱이 꺼져 있을 때의 휴대폰 설정. 켜져 있으면 [phoneChanges]를 쓴다. */
    private fun phone(night: Boolean) {
        phoneIsDark = night
        RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
    }

    /** 시스템이 켜져 있는 화면에 밤 설정을 알린다. 앱이 맡는다고 매니페스트에 적지 않은 설정이면 시스템은 알리지 않고 화면을 다시 만든다. */
    private fun ActivityScenario<MainActivity>.deliver(night: Boolean) {
        compose.waitForIdle()
        val handled = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0).configChanges
        assertTrue("매니페스트가 uiMode를 맡지 않아 시스템이 화면을 다시 만든다", handled and ActivityInfo.CONFIG_UI_MODE != 0)
        onActivity {
            val config = Configuration(it.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            @Suppress("DEPRECATION") // 실제로는 시스템이 한다.
            it.resources.updateConfiguration(config, it.resources.displayMetrics)
            it.onConfigurationChanged(config)
            val windows = listOfNotNull(it.window, ShadowDialog.getLatestDialog()?.takeIf(Dialog::isShowing)?.window)
            for (window in windows) window.decorView.dispatchConfigurationChanged(config)
        }
        compose.waitForIdle()
    }

    /** 앱을 쓰는 중에 휴대폰 설정이 바뀐다. 고른 모드가 있어도 휴대폰의 값을 한 번 그대로 알려, 어떤 값이 와도 따르지 않는지 본다. */
    private fun ActivityScenario<MainActivity>.phoneChanges(night: Boolean) {
        phone(night)
        deliver(night)
    }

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

    private fun colorsOf(name: String) = when (name) {
        DARK -> DarkColors
        LIGHT -> LightColors
        else -> if (phoneIsDark) DarkColors else LightColors
    }

    /** 열린 창에서 [name]을 고른다. 화면은 그대로 있고 색만 바뀐다. */
    private fun ActivityScenario<MainActivity>.choose(name: String) {
        val before = activity()
        val old = picked()
        click(name)
        compose.waitForIdle()
        if (bySystem) {
            assertEquals(SYSTEM_MODES[name], told())
            // 덮어쓴 것이 풀렸다고 시스템이 알려 줄 때까지는 보던 색 그대로다. 고른 모드는 알림을 기다리지 않는다.
            assertLooks(colorsOf(if (name == FOLLOW) old else name))
            deliver(colorsOf(name) === DarkColors)
        }
        assertSame("화면이 다시 만들어졌다", before, activity())
        assertEquals("창이 그대로 떠 있고 고른 것이 표시된다", name, picked())
        assertLooks(colorsOf(name))
    }

    private fun ActivityScenario<MainActivity>.assertLooks(colors: ColorScheme) = activity().assertLooks(colors)

    /** 화면 바탕, 열린 창, 창 배경, 막대 아이콘, 시스템이 띄우는 글자 메뉴의 밝기가 모두 [colors]의 모드다. */
    private fun MainActivity.assertLooks(colors: ColorScheme) {
        compose.waitForIdle()
        val dark = colors === DarkColors
        // 메인의 왼쪽 아래에는 아무것도 그리지 않는다.
        val pixels = compose.onNode(isRoot() and !isDialog() and !hasAnyDescendant(isDialog())).captureToImage().toPixelMap()
        assertEquals(colors.background, pixels[2, pixels.height - 2])
        // 그 아래 버전에서는 테스트 도구가 창을 그리지 못해 글자 색만 본다.
        if (exists(FOLLOW)) {
            assertEquals(colors.onSurface, compose.onNodeWithText(FOLLOW).color())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val window = compose.onNode(isDialog()).captureToImage().toPixelMap()
                assertEquals("열린 창", colors.surfaceContainerHigh, window[window.width / 2, 4])
            }
        }
        compose.runOnUiThread { assertWindow(dark) }
    }

    private fun MainActivity.assertWindow(dark: Boolean) {
        val background = (if (dark) DarkColors else LightColors).background
        assertEquals("창 배경", background.toArgb(), (window.decorView.background as ColorDrawable).color)
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals("상태 표시줄", !dark, bars.isAppearanceLightStatusBars)
        assertEquals("내비게이션 막대", !dark, bars.isAppearanceLightNavigationBars)
        @SuppressLint("DiscouragedApi") // 안드로이드 9까지는 공개되지 않은 이름이다.
        val isLight = resources.getIdentifier("isLightTheme", "attr", "android")
        for (context in listOf(this, window.decorView.context)) {
            val value = TypedValue()
            assertTrue(context.theme.resolveAttribute(isLight, value, true))
            assertEquals("글자 메뉴", !dark, value.data != 0)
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

    /** 어느 모드에서 어느 모드로 가는 것이든 한 번씩은 지난다. */
    @Test
    fun `어떤 순서로 골라도 화면을 다시 만들지 않고 바로 그 모드가 되고 돌리면 다시 휴대폰을 따른다`() {
        for (night in listOf(false, true)) {
            phone(night)
            inApp { scenario ->
                val first = scenario.activity()
                openDialog()
                for (name in listOf(DARK, LIGHT, DARK, FOLLOW, LIGHT, FOLLOW)) scenario.choose(name)
                closeDialog()
                // 이제 휴대폰 설정이 바뀌면 따라간다.
                scenario.phoneChanges(!night)
                assertSame(first, scenario.activity())
                scenario.assertLooks(colorsOf(FOLLOW))
            }
        }
    }

    @Test
    fun `앱을 쓰는 중 휴대폰 설정이 바뀌면 따르기에서만 따라가고 밝게와 어둡게는 그대로다`() = inApp { scenario ->
        val first = scenario.activity()
        for (name in listOf(FOLLOW, DARK, LIGHT)) {
            openDialog()
            if (name != FOLLOW) scenario.choose(name)
            for (open in listOf(true, false)) {
                if (!open) closeDialog()
                for (night in listOf(true, false, true)) {
                    scenario.phoneChanges(night)
                    assertSame("화면이 다시 만들어졌다", first, scenario.activity())
                    scenario.assertLooks(colorsOf(name))
                }
            }
        }
    }

    @Test
    fun `앱이 가려진 동안 휴대폰 설정이 바뀌어도 돌아오면 그 색이다`() = inApp { scenario ->
        val first = scenario.activity()
        for (night in listOf(true, false)) {
            scenario.pressHome()
            // 시스템은 가려진 화면에는 알리지 않다가 다시 보일 때 알린다.
            scenario.phoneChanges(night)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertSame(first, scenario.activity())
            scenario.assertLooks(colorsOf(FOLLOW))
        }
    }

    @Test
    fun `밝게나 어둡게를 고르고 닫았으면 휴대폰 설정을 바꾸고 켜도 고른 모드다`() {
        for (name in listOf(DARK, LIGHT)) {
            inApp { scenario ->
                openDialog()
                scenario.choose(name)
                closeDialog()
            }
            for (night in listOf(true, false)) {
                phone(night)
                inApp { scenario ->
                    scenario.assertLooks(colorsOf(name))
                    openDialog()
                    assertEquals(name, picked())
                    closeDialog()
                    // 다른 까닭으로 화면이 다시 만들어져도 같다.
                    scenario.recreate()
                    waitForHome()
                    scenario.assertLooks(colorsOf(name))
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
            // 첫 장면 전
            compose.runOnUiThread { controller.get().assertWindow(dark = mode == ThemeMode.DARK) }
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

    /** 시스템은 안드로이드 12부터 덮어쓴 밤 설정을 새로 만든 화면에도 주지만 Robolectric은 휴대폰의 값을 준다. 그래도 고른 모드여야 한다. */
    @Test
    fun `글을 쓰고 창을 연 채 모드를 고른 뒤 화면이 다시 만들어져도 창과 고른 표시와 색과 글이 그대로다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        waitUntil { compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
        quick.performTextInput("쓰던 글\n둘째 줄")
        openDialog()
        scenario.choose(DARK)
        repeat(2) {
            val before = scenario.activity()
            scenario.recreate()
            waitForText(FOLLOW)
            assertNotSame(before, scenario.activity())
            assertEquals(DARK, picked())
            scenario.assertLooks(DarkColors)
            assertEquals("쓰던 글\n둘째 줄", quick.text())
            assertEquals(1, app.store.openUids.size)
        }
        // 다시 만들어진 창에서도 고를 수 있다.
        scenario.choose(LIGHT)
        closeDialog()
        assertEquals("쓰던 글\n둘째 줄", quick.text())
        assertEquals(emptyList<Row>(), app.entryRows())
        click("저장")
        waitUntil { app.entryRows().isNotEmpty() }
        assertEquals("2027-01-08" to "쓰던 글\n둘째 줄", app.entryRows().single().let { it.date to it.content })
    }

    @Test
    fun `글을 쓰는 중에 모드가 바뀌어도 커서, 키보드, 목록의 위치와 열린 창이 그대로다`() {
        repeat(12) { app.addEntry("2027-01-08", "일기 $it\n둘째 줄\n셋째 줄") }
        inApp { scenario ->
            val first = scenario.activity()
            clickDay("2027년 1월 8일")
            waitForText("일기 0\n둘째 줄\n셋째 줄")
            waitUntil { compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
            quick.performTextInput("쓰던 글\n둘째 줄")
            quick.performTextInputSelection(TextRange(2, 5))
            letDraftRun()
            // 화면 모드 창 안에도 위아래로 미는 곳이 있다.
            val entries = compose.onNode(hasScrollToIndexAction() and keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            fun state() = quick.fetchSemanticsNode().config.let {
                listOf(
                    it[SemanticsProperties.EditableText].text, it[SemanticsProperties.TextSelectionRange], it[SemanticsProperties.Focused],
                    entries.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(),
                    quick.fetchSemanticsNode().positionInRoot, spoken("2027년 1월 8일"), scenario.keyboardRequested(),
                    app.entryRows(), app.draftTexts(), app.store.openUids,
                )
            }
            val typing = state()
            assertEquals(listOf("쓰던 글\n둘째 줄", TextRange(2, 5), true), typing.take(3))
            assertEquals(listOf("쓰던 글\n둘째 줄"), app.draftTexts())
            for (night in listOf(true, false)) {
                scenario.phoneChanges(night)
                assertEquals(typing, state())
                assertEquals(colorsOf(FOLLOW).onSurface, quick.color())
            }
            openDialog()
            val withDialog = state()
            for (name in listOf(DARK, LIGHT, FOLLOW)) {
                scenario.choose(name)
                assertEquals(withDialog, state())
            }
            closeDialog()
            assertEquals(typing.take(2), state().take(2))
            // 목록을 내려 입력칸이 보이지 않을 때의 위치.
            pushUp()
            compose.waitForIdle()
            val offset = listOffset()
            assertTrue("내려가지 않았다", offset > typing[3] as Float)
            for (night in listOf(true, false)) {
                scenario.phoneChanges(night)
                assertEquals(offset, listOffset())
            }
            assertSame(first, scenario.activity())
            assertEquals(12, app.entryRows().size)
        }
    }

    // R29

    @Test
    fun `안내 글자는 연한 색이고 입력한 글과 요일과 다른 안내는 원래 색이다`() = inApp { scenario ->
        for (night in listOf(false, true)) {
            scenario.phoneChanges(night)
            val colors = colorsOf(FOLLOW)
            waitForText(HINT)
            assertEquals(if (night) DarkHint else LightHint, compose.onNodeWithText(HINT, useUnmergedTree = true).color())
            assertEquals(colors.onSurface, quick.color())
            assertEquals(colors.onSurfaceVariant, compose.onNodeWithText("월", useUnmergedTree = true).color())
        }
    }

    /** 옆 날짜의 빈 입력칸은 읽어 주는 내용이 없어 그려진 점을 본다. 글자 가운데의 점은 글자 색 그대로다. */
    @Test
    fun `옆 날짜로 미는 동안 보이는 안내 글자도 같은 색이다`() {
        if (!bySystem) return // 화면을 그리는 방법은 버전과 무관하다.
        RuntimeEnvironment.setQualifiers("+xhdpi")
        inApp { scenario ->
            for (night in listOf(false, true)) {
                scenario.phoneChanges(night)
                waitForText(HINT)
                val hint = if (night) DarkHint else LightHint
                val box = quick.fetchSemanticsNode().boundsInRoot
                frameByFrame {
                    list.performTouchInput {
                        down(Offset(width * 0.9f, 60f))
                        repeat(10) { moveBy(Offset(-width * 0.06f, 0f), 30) }
                    }
                    nextFrame()
                    val left = compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().maxOf { it.positionInRoot.x }
                    val pixels = compose.onNode(isRoot()).captureToImage().toPixelMap()
                    assertTrue("옆 날짜가 보이지 않는다: $left", left < pixels.width - 100)
                    val next = (box.top.toInt() until box.bottom.toInt()).flatMap { y ->
                        (left.toInt() until pixels.width).map { pixels[it, y] }
                    }.toSet()
                    assertTrue("안내 글자의 색이 없다", hint in next)
                    val strongest = if (night) next.maxOf { it.red } else next.minOf { it.red }
                    assertEquals("더 진한 글자가 있다", hint.red, strongest)
                    compose.onNode(isRoot()).performTouchInput { repeat(10) { moveBy(Offset(width * 0.06f, 0f), 30) }; up() }
                }
            }
        }
    }

    @Test
    fun `쓰기 화면을 연 채 모드가 바뀌어도 글과 날짜가 그대로다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        click("1월 8일 일기 쓰기")
        waitUntil { hasEditor() }
        editor.performTextInput("쓰던 글")
        for (night in listOf(true, false)) {
            scenario.phoneChanges(night)
            for (remade in listOf(false, true)) {
                if (remade) scenario.recreate()
                waitUntil { hasEditor() }
                assertEquals("쓰던 글", editor.text())
                waitForText("2027년 1월 8일 (금)")
                assertEquals(colorsOf(FOLLOW).onSurface, editor.color())
            }
        }
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `모드를 고르자마자 위젯을 눌러도 입력칸의 글은 저장되고 오늘의 새 일기가 하나만 열린다`() {
        phone(night = false)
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
            if (bySystem) scenario.deliver(night = !held)
            assertSame(before, scenario.activity())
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
            // 위젯은 홈 화면 앱이 그린다. 이 앱에 덮어쓴 모드가 그쪽에는 없다.
            phone(phoneIsDark)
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
