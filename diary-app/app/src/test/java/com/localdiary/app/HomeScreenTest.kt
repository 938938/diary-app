package com.localdiary.app

import android.app.Dialog
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog

/** 세로로 든 폰의 화면을 위아래로 나눠 썼을 때의 크기. */
const val HALF_SCREEN = "w384dp-h360dp"

/** 메인 화면 테스트의 공통 부분. 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
abstract class HomeScreenTest : AppTest() {
    protected val list get() = compose.onNode(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    protected val pager get() = compose.onNode(keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))

    /** 한 달만 화면에 꼭 맞게 보인다. */
    protected fun assertOneMonth() {
        compose.waitForIdle()
        val page = pager.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        assertEquals("페이지 위치", 0f, page % pager.fetchSemanticsNode().size.width, 0f)
        val days = compose.onAllNodes(keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes()
        val months = days.map { it.config[SemanticsProperties.ContentDescription].single().substringBefore("월") }.toSet()
        assertEquals(months.toString(), 1, months.size)
        assertTrue(days.all { it.positionInRoot.x >= 7f && it.positionInRoot.x + it.size.width <= 377f })
    }

    /** 달력이 다 펼쳐졌거나 한 주로 줄어 있다. */
    protected fun assertSettled() {
        compose.waitForIdle()
        val height = pager.fetchSemanticsNode().size.height
        val days = compose.onAllNodes(keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes()
        val week = days.first().size.height
        val weeks = days.map { it.positionInRoot.y }.toSet().size
        assertEquals("달력 높이 $height, 한 주 $week, 주 $weeks", (week * weeks).toFloat(), height.toFloat(), 6f)
    }

    protected fun assertExpanded() {
        compose.waitForIdle()
        for (day in listOf(1, 8, 15, 22, 31)) day("2027년 1월 ${day}일").assertIsDisplayed()
    }

    /** [selected]가 있는 한 주만 남아 있다. [others]는 다른 주의 날짜다. */
    protected fun assertFolded(selected: String, others: String) {
        compose.waitForIdle()
        day(selected).assertIsDisplayed().assertIsSelected()
        assertFalse(hasDay(others))
        val week = day(selected).getBoundsInRoot()
        val calendar = pager.getBoundsInRoot()
        assertEquals((week.bottom - week.top).value, (calendar.bottom - calendar.top).value, 1f)
    }

    /** 달력을 옆으로 밀어 [month]로 간다. */
    protected fun nextMonth(month: String) = turn(month) { swipeLeft() }

    protected fun previousMonth(month: String) = turn(month) { swipeRight() }

    protected fun turn(month: String, swipe: TouchInjectionScope.() -> Unit) {
        pager.performTouchInput(swipe)
        waitForText(month)
        compose.waitForIdle()
    }

    /** 일기를 처음 읽는 동안에는 목록이 없다. */
    private fun loadedList() = list.also {
        waitUntil { compose.onAllNodes(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().isNotEmpty() }
    }

    protected fun pushUp() = loadedList().performTouchInput { swipe(Offset(centerX, bottom - 100), Offset(centerX, top - 300), 400) }

    protected fun pullDown() = loadedList().performTouchInput { swipe(Offset(centerX, top + 10), Offset(centerX, top + 400), 400) }

    protected fun listOffset(): Float =
        loadedList().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    protected fun spoken(date: String): String =
        day(date).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)!!.single()

    protected fun ActivityScenario<MainActivity>.returnAt(seoulTime: String) {
        pressHome()
        app.clock.set(seoulTime)
        moveToState(Lifecycle.State.RESUMED)
    }

    /** 시계를 멈춘 채 한 장면만 넘긴다. 저장처럼 다른 스레드에서 하는 일은 끝내 둔다. */
    protected fun nextFrame() {
        compose.mainClock.advanceTimeByFrame()
        await { app.store.inOrder {}.await() }
    }

    /** [done]이 될 때까지 한 장면씩 넘긴다. DB를 읽는 시간은 일정하지 않으므로 장면 수가 아니라 실제 시간으로 그만둔다. */
    protected fun framesUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!done()) {
            assertTrue("10초 안에 되지 않았다", System.nanoTime() < deadline)
            nextFrame()
            Thread.sleep(2)
        }
    }

    /** 맨 윗줄에 `←`가 있는 두 화면이 바뀌는 중이라 둘 다 있다. */
    protected fun bothShown() = compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().size == 2

    /** 지금 보이는 [text]를 누르는 동작. 화면이 바뀌는 도중의 늦은 누름처럼 아무 때나 부를 수 있다. */
    protected fun pressing(text: String): () -> Unit {
        val action = compose.onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        return { compose.runOnUiThread { action() } }
    }

    /** 시계를 멈추고 [test]를 실행한다. 움직이는 도중을 볼 때 쓴다. */
    protected fun frameByFrame(test: () -> Unit) {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        test()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    // 키보드. 테스트에는 실제 키보드가 없다. 차지한 높이는 [keyboardHeight]로 알려 주고, 내리라고 했는지는 입력기에 온 요청으로 본다.

    protected fun ActivityScenario<MainActivity>.keyboardRequested(): Boolean {
        var requested = false
        onActivity { requested = shadowOf(it.getSystemService(InputMethodManager::class.java)).isSoftInputVisible }
        return requested
    }

    protected fun ActivityScenario<MainActivity>.keyboardHeight(height: Int) = onActivity { it.keyboardHeight(height) }

    /** 키보드가 아래에서 [height]만큼 차지했다고 알린다. */
    protected fun MainActivity.keyboardHeight(height: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, height))
            .setVisible(WindowInsetsCompat.Type.ime(), height > 0)
            .build()
        ViewCompat.dispatchApplyWindowInsets(findViewById<ViewGroup>(android.R.id.content).getChildAt(0), insets)
    }

    /** 키보드를 내리라고 할 때까지 장면을 넘긴다. */
    protected fun waitForHide(scenario: ActivityScenario<MainActivity>) {
        var frames = 0
        while (scenario.keyboardRequested()) {
            if (frames++ == 10) fail("키보드를 내리지 않는다. ${stuckState()}")
            nextFrame()
        }
    }

    /** 누름, 저장, 화면 가운데 어디에서 멈췄는지 가릴 수 있는 것들. 글은 적지 않는다. */
    private fun stuckState(): String {
        val fields = compose.onAllNodes(keyIsDefined(SemanticsProperties.EditableText)).fetchSemanticsNodes()
        val focused = fields.map { it.config.getOrNull(SemanticsProperties.Focused) }
        val save = compose.onAllNodesWithText("저장").fetchSemanticsNodes().map { SemanticsProperties.Disabled !in it.config }
        return "일기 ${app.entryRows().size}개, 임시 글 ${app.draftTexts().size}개, 입력칸 선택 $focused, [저장] 켜짐 $save, " +
            "쓰던 글 길이 ${fields.map { it.config[SemanticsProperties.EditableText].length }}, 화면 시계 ${compose.mainClock.currentTime}"
    }

    /** 메인의 `⋮` 메뉴에서 휴지통을 연다. */
    protected fun openTrash() {
        compose.onNodeWithContentDescription("메뉴").performClick()
        click("휴지통")
    }

    /** 메인의 `⋮` 메뉴에서 "백업·복구"를 누른다. 쓰던 글을 저장하지 못하면 열리지 않는다. */
    protected fun pressBackupMenu() {
        compose.onNodeWithContentDescription("메뉴").performClick()
        click("백업·복구")
    }

    protected fun openBackup() {
        pressBackupMenu()
        waitForText("백업 파일 만들기")
    }

    protected fun openSearch() {
        compose.onNodeWithContentDescription("검색").performClick()
        waitUntil { hasEditor() }
    }

    // 달이나 날짜를 고르는 창

    protected fun month(name: String) = compose.onNode(hasContentDescription(name) and keyIsDefined(SemanticsProperties.Selected))

    protected fun chooseYear(year: String) {
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
            .performScrollToNode(hasText(year))
        compose.onNode(hasText(year) and keyIsDefined(SemanticsProperties.Selected)).performClick()
        compose.waitForIdle()
    }

    protected fun dialog(): Dialog = ShadowDialog.getLatestDialog()

    protected fun tapOutside(dialog: Dialog) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, -50f, -50f, 0)
            dialog.onTouchEvent(event)
            event.recycle()
        }
    }

    // 날짜 칸에 그려진 것 읽기

    protected class Palette(val fill: Color, val accent: Color, val red: Color)

    protected data class Marks(val filled: Boolean, val ring: String?, val dot: Boolean, val red: Boolean)

    protected fun SemanticsNodeInteraction.marks(
        palette: Palette = Palette(Color(0xFF1A1A1A), Color(0xFF2A6F73), Color(0xFFB23A3A)),
    ): Marks {
        compose.waitForIdle()
        val pixels = captureToImage().toPixelMap()
        // 점은 동그라미가 들어가는 정사각형보다 아래에 있다.
        val circleBottom = pixels.height * 41 / 50
        val accentRows = pixels.rows { it == palette.accent }
        val ringTop = accentRows.firstOrNull { it < circleBottom }
        val filled = (0 until circleBottom).sumOf { y -> (0 until pixels.width).count { pixels[it, y] == palette.fill } }
        return Marks(
            filled = filled > pixels.height * pixels.height / 5,
            ring = ringTop?.let { if (it < pixels.height / 20) "바깥" else "숫자 둘레" },
            dot = accentRows.any { it >= circleBottom },
            red = pixels.rows { it == palette.red }.isNotEmpty(),
        )
    }

    protected fun PixelMap.rows(match: (Color) -> Boolean) =
        (0 until height).filter { y -> (0 until width).any { match(this[it, y]) } }

    protected fun PixelMap.columns(match: (Color) -> Boolean) =
        (0 until width).filter { x -> (0 until height).any { match(this[x, it]) } }
}
