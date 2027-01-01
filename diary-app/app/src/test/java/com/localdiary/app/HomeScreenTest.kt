package com.localdiary.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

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
        list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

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

    /** 시계를 멈추고 [test]를 실행한다. 움직이는 도중을 볼 때 쓴다. */
    protected fun frameByFrame(test: () -> Unit) {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        test()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }
}
