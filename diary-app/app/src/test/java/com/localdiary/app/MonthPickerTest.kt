package com.localdiary.app

import android.app.Dialog
import android.view.MotionEvent
import androidx.activity.ComponentDialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 달을 넘기는 방법: 화살표 없이 밀기(R26)와 연·월 바로 가기(R27). */
@RunWith(RobolectricTestRunner::class)
class MonthPickerTest : HomeScreenTest() {
    @Test
    fun `이전 달과 다음 달 버튼이 없다`() = inApp {
        waitForText("여기에 바로 쓰기")
        assertFalse(compose.onAllNodesWithContentDescription("달", substring = true).fetchSemanticsNodes()
            .any { SemanticsActions.OnClick in it.config && SemanticsProperties.Selected !in it.config })
        // 메인에서 누를 수 있는 것은 연·월, 날짜, 바로 입력칸, 쓰기 버튼뿐이다.
        val buttons = compose.onAllNodes(keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
            .filter { SemanticsProperties.Selected !in it.config }
        assertEquals(
            setOf("2027년 1월", "여기에 바로 쓰기", "오늘 일기 쓰기"),
            buttons.map { it.config[SemanticsProperties.Text].single().text }.toSet(),
        )
    }

    @Test
    fun `화면 읽기 기능의 넘기기로 펼친 달력과 줄어든 달력 모두 달이 바뀐다`() {
        for (folded in listOf(false, true)) inApp {
            if (folded) pushUp()
            pager.performSemanticsAction(SemanticsActions.PageRight)
            waitForText("2027년 2월")
            assertOneMonth()
            assertSettled()
            assertTrue(hasDay("2027년 2월 1일") && hasDay("2027년 2월 28일"))
            pager.performSemanticsAction(SemanticsActions.PageLeft)
            waitForText("2027년 1월")
            pager.performSemanticsAction(SemanticsActions.PageLeft)
            waitForText("2026년 12월")
            assertOneMonth()
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
        }
    }

    @Test
    fun `화면 읽기 기능은 연·월이 누르는 것임을 알고, 펼치고 줄이는 동작도 그대로 있다`() = inApp {
        val title = compose.onNodeWithText("2027년 1월").fetchSemanticsNode().config
        assertEquals(Role.Button, title[SemanticsProperties.Role])
        assertEquals("다른 달 고르기", title[SemanticsActions.OnClick].label)
        assertEquals("한 주로 줄이기", title[SemanticsActions.Collapse].label)
        assertTrue(SemanticsProperties.Heading in title)
        pushUp()
        compose.waitForIdle()
        assertEquals("한 달 펼치기", compose.onNodeWithText("2027년 1월").fetchSemanticsNode().config[SemanticsActions.Expand].label)
    }

    @Test
    fun `창은 보던 연도로 열리고 보던 달과 이번 달을 표시한다`() = inApp {
        openPicker("2027년 1월")
        compose.onNodeWithText("2027년").assertIsDisplayed()
        month("2027년 1월, 이번 달").assertIsSelected()
        for (number in 2..12) month("2027년 ${number}월").assertIsNotSelected()
        click("닫기")

        previousMonth("2026년 12월")
        openPicker("2026년 12월")
        compose.onNodeWithText("2026년").assertIsDisplayed()
        month("2026년 12월").assertIsSelected()
        compose.onNodeWithContentDescription("다음 연도").performClick()
        month("2027년 1월, 이번 달").assertIsNotSelected()
        assertEquals("다른 해의 같은 달은 표시하지 않는다", 0, compose.onAllNodes(pickedMonth()).fetchSemanticsNodes().size)
    }

    @Test
    @Config(qualifiers = "+notnight-xhdpi")
    fun `밝은 모드에서 보던 달은 채움, 이번 달은 강조색 테두리다`() =
        checkMonthMarks(fill = Color(0xFF1A1A1A), accent = Color(0xFF2A6F73))

    @Test
    @Config(qualifiers = "+night-xhdpi")
    fun `어두운 모드에서 보던 달은 채움, 이번 달은 강조색 테두리다`() =
        checkMonthMarks(fill = Color(0xFFEDEDED), accent = Color(0xFF7FBFC2))

    private fun checkMonthMarks(fill: Color, accent: Color) = inApp {
        fun marks(month: String): Pair<Boolean, Boolean> {
            compose.waitForIdle()
            val pixels = month(month).captureToImage().toPixelMap()
            val colors = (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { pixels[it, y] } }
            return (colors.count { it == fill } > colors.size / 6) to (colors.count { it == accent } > 20)
        }
        openPicker("2027년 1월")
        assertEquals("보던 이번 달", true to true, marks("2027년 1월, 이번 달"))
        assertEquals("다른 달", false to false, marks("2027년 2월"))
        click("닫기")
        nextMonth("2027년 2월")
        openPicker("2027년 2월")
        assertEquals("이번 달", false to true, marks("2027년 1월, 이번 달"))
        assertEquals("보던 달", true to false, marks("2027년 2월"))
    }

    @Test
    fun `달을 고르면 창이 닫히고 그 달이 펼쳐지며 선택한 날짜는 그대로다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        for (folded in listOf(false, true)) inApp {
            waitForText("오늘 일기")
            if (folded) pushUp()
            openPicker("2027년 1월")
            repeat(2) { compose.onNodeWithContentDescription("다음 연도").performClick() }
            compose.onNodeWithContentDescription("이전 연도").performClick()
            month("2028년 2월").performClick()
            assertShows("2028년 2월", 1, 29)
            assertSelectionKept()

            // 여기에서 밀면 이어서 넘어가고, 목록을 밀면 선택한 날짜로 돌아온다.
            nextMonth("2028년 3월")
            pushUp()
            waitForText("2027년 1월")
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `고른 달은 사이의 달을 거치지 않고 바로 펼쳐진다`() = inApp {
        pushUp()
        openPicker("2027년 1월")
        frameByFrame {
            month("2027년 6월").performClick()
            repeat(2) { nextFrame() }
            repeat(40) {
                assertTrue(hasDay("2027년 6월 1일") && hasDay("2027년 6월 30일"))
                assertFalse((1..5).any { hasDay("2027년 ${it}월 20일") })
                nextFrame()
            }
        }
        assertShows("2027년 6월", 1, 30)
    }

    @Test
    fun `보던 달을 다시 골라도 그 달이 펼쳐진다`() = inApp {
        pushUp()
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        openPicker("2027년 1월")
        month("2027년 1월, 이번 달").performClick()
        waitUntil { !exists("닫기") }
        assertExpanded()
        assertSettled()
        day("2027년 1월 15일").assertIsSelected()
        assertFalse("오늘을 보고 있다", exists("오늘"))

        nextMonth("2027년 2월")
        openPicker("2027년 2월")
        month("2027년 2월").performClick()
        assertShows("2027년 2월", 1, 28)
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
    }

    @Test
    fun `달이 넘어가거나 줄어들던 중에 골라도 고른 달이 꼭 맞게 펼쳐진다`() {
        for (moving in listOf("넘기던 중", "줄어들던 중", "줄어든 채 넘기던 중")) inApp {
            waitForText("이 날 쓴 일기가 없어요.")
            if (moving == "줄어든 채 넘기던 중") pushUp()
            openPicker("2027년 1월")
            frameByFrame {
                // 창이 달력을 가리므로 창이 뜨기 직전에 시작한 움직임이 남은 경우다.
                if (moving == "줄어들던 중") {
                    compose.onNodeWithText("2027년 1월").performSemanticsAction(SemanticsActions.Collapse)
                } else {
                    pager.performTouchInput { swipeLeft() }
                }
                compose.mainClock.advanceTimeBy(64)
                month("2027년 9월").performClick()
            }
            assertShows("2027년 9월", 1, 30)
            assertSelectionKept()
        }
    }

    @Test
    fun `연도 목록은 보던 연도에서 열리고 먼 연도의 달로 갈 수 있다`() = inApp {
        openPicker("2027년 1월")
        click("2027년")
        waitForText("2026년")
        compose.onNode(hasText("2027년") and keyIsDefined(SemanticsProperties.Selected)).assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText("2028년").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasContentDescription("이전 연도")).fetchSemanticsNodes().size)

        chooseYear("1950년")
        month("1950년 6월").performClick()
        assertShows("1950년 6월", 1, 30)
        assertSelectionKept()
        click("오늘")
        waitForText("2027년 1월")
        waitUntil { !exists("오늘") }
    }

    @Test
    fun `첫 해와 마지막 해에서는 더 넘기는 화살표를 누를 수 없다`() = inApp {
        openPicker("2027년 1월")
        for ((year, end, other) in listOf(
            Triple(1900, "이전 연도", "다음 연도"),
            Triple(2100, "다음 연도", "이전 연도"),
        )) {
            click(if (year == 1900) "2027년" else "1900년")
            chooseYear("${year}년")
            compose.onNodeWithContentDescription(end).assertIsNotEnabled()
            compose.onNodeWithContentDescription(other).assertIsEnabled().performClick()
            compose.onNodeWithContentDescription(end).assertIsEnabled().performClick()
            compose.onNodeWithContentDescription(end).assertIsNotEnabled()
        }
        month("2100년 12월").performClick()
        assertShows("2100년 12월", 1, 31)
        pager.performTouchInput { swipeLeft() }
        assertShows("2100년 12월", 1, 31)
    }

    @Test
    fun `닫기, 뒤로 가기, 창 바깥을 누르면 아무것도 바뀌지 않는다`() {
        for ((name, close) in mapOf<String, () -> Unit>(
            "닫기" to { click("닫기") },
            "뒤로 가기" to { (dialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() },
            "창 바깥" to { tapOutside(dialog()) },
        )) for (folded in listOf(false, true)) inApp {
            waitForText("이 날 쓴 일기가 없어요.")
            if (folded) pushUp() else nextMonth("2027년 2월")
            val title = if (folded) "2027년 1월" else "2027년 2월"
            openPicker(title)
            compose.onNodeWithContentDescription("다음 연도").performClick()
            waitForText("2028년")
            close()
            waitUntil { !exists("닫기") }
            assertTrue(name, exists(title))
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
            if (folded) assertFolded("2027년 1월 15일", others = "2027년 1월 8일") else assertShows(title, 1, 28)
            // 다시 열면 고르던 연도가 아니라 보던 연도다.
            openPicker(title)
            compose.onNodeWithText("2027년").assertIsDisplayed()
        }
    }

    @Test
    fun `창이 열린 채 화면이 다시 만들어져도 창과 고르던 연도가 남는다`() = inApp { scenario ->
        openPicker("2027년 1월")
        repeat(3) { compose.onNodeWithContentDescription("다음 연도").performClick() }
        scenario.recreate()
        waitForText("2030년")
        compose.onNodeWithText("닫기").assertIsDisplayed()
        click("2030년")
        waitForText("2031년")
        scenario.recreate()
        waitForText("2031년")
        compose.onNode(hasText("2030년") and keyIsDefined(SemanticsProperties.Selected)).assertIsSelected()
        click("2031년")
        month("2031년 5월").performClick()
        assertShows("2031년 5월", 1, 31)
        assertSelectionKept()
    }

    @Test
    fun `창이 열린 채 다음 날 돌아오면 오늘이 선택되고 창에서 이어서 고를 수 있다`() {
        app.clock.set("2027-01-31T22:00")
        app.addEntry("2027-02-01", "새 날의 일기")
        inApp { scenario ->
            openPicker("2027년 1월")
            click("2027년")
            chooseYear("2026년")
            scenario.returnAt("2027-02-01T07:00")
            waitForText("새 날의 일기")
            compose.onNodeWithText("2026년").assertIsDisplayed()
            compose.onNodeWithText("2월 1일 (월) · 오늘").assertExists()
            month("2026년 12월").performClick()
            waitUntil { !exists("닫기") }
            assertShows("2026년 12월", first = 1, last = 31)
            compose.onNodeWithText("2월 1일 (월) · 오늘").assertIsDisplayed()
            compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
            click("오늘")
            waitForText("2027년 2월")
            day("2027년 2월 1일").assertIsSelected()
        }
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 창과 고르던 연도가 남는다`() = throughSystemKill(
        before = {
            openPicker("2027년 1월")
            compose.onNodeWithContentDescription("이전 연도").performClick()
            waitForText("2026년")
        },
    ) {
        waitForText("2026년")
        month("2026년 3월").performClick()
        assertShows("2026년 3월", 1, 31)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp", fontScale = 2f)
    fun `글자가 가장 커도 열두 달과 닫기를 모두 누를 수 있고 글자가 잘리지 않는다`() = checkEveryMonth()

    @Test
    @Config(qualifiers = HALF_SCREEN, fontScale = 2f)
    fun `나눠 쓰는 화면에서 글자가 가장 커도 열두 달과 닫기를 모두 누를 수 있다`() = checkEveryMonth()

    private fun checkEveryMonth() = inApp {
        for (number in 1..12) {
            openPicker(compose.onNode(hasText("월", substring = true) and hasRoleButton()).fetchSemanticsNode()
                .config[SemanticsProperties.Text].single().text)
            val name = "2027년 ${number}월" + if (number == 1) ", 이번 달" else ""
            val cell = month(name).performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$name $cell", cell.bottom.value - cell.top.value >= 47.5f && cell.right.value - cell.left.value >= 47.5f)
            compose.onNodeWithText("닫기").assertIsDisplayed()
            if (number == 12) {
                val pixels = month(name).captureToImage().toPixelMap()
                val ink = (0 until pixels.width).filter { x -> (0 until pixels.height).any { pixels[x, it] != pixels[0, 0] } }
                assertTrue("$ink / ${pixels.width}", ink.first() > 1 && ink.last() < pixels.width - 2)
            }
            month(name).performClick()
            waitUntil { !exists("닫기") }
            waitForText("2027년 ${number}월")
            assertEquals(number != 1, exists("오늘"))
        }
        openPicker("2027년 12월")
        click("닫기")
        waitUntil { !exists("닫기") }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp", fontScale = 2f)
    fun `글자가 가장 커도 연·월이 잘리지 않고 오늘 버튼이 밀려나지 않는다`() = inApp {
        nextMonth("2027년 2월")
        openPicker("2027년 2월")
        compose.onNodeWithContentDescription("다음 연도").performClick()
        month("2028년 12월").performClick()
        waitForText("2028년 12월")
        compose.waitForIdle()
        val title = compose.onNodeWithText("2028년 12월")
        assertFalse(title.layout().hasVisualOverflow)
        val today = compose.onNodeWithText("오늘").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$today", today.right.value <= 360 && title.getUnclippedBoundsInRoot().right <= today.left)
    }

    // 도구

    private fun openPicker(title: String) {
        click(title)
        waitForText("닫기")
    }

    private fun month(name: String) = compose.onNode(hasContentDescription(name) and keyIsDefined(SemanticsProperties.Selected))

    private fun pickedMonth() = SemanticsMatcher("창에서 고른 달") {
        it.config.getOrElse(SemanticsProperties.Selected) { false } &&
            it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }.any { text -> "일" !in text }
    }

    private fun hasRoleButton() = SemanticsMatcher("버튼") {
        it.config.getOrElseNullable(SemanticsProperties.Role) { null } == Role.Button
    }

    private fun chooseYear(year: String) {
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
            .performScrollToNode(hasText(year))
        compose.onNode(hasText(year) and keyIsDefined(SemanticsProperties.Selected)).performClick()
        compose.waitForIdle()
    }

    /** [month]가 펼쳐져 [first]일부터 [last]일까지 보인다. */
    private fun assertShows(month: String, first: Int, last: Int) {
        waitUntil { !exists("닫기") }
        waitForText(month)
        assertOneMonth()
        assertSettled()
        for (day in listOf(first, last)) day("$month ${day}일").assertIsDisplayed()
    }

    private fun assertSelectionKept() {
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
        compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
        compose.onNodeWithText("오늘").assertIsDisplayed()
    }

    private fun dialog(): Dialog = ShadowDialog.getLatestDialog()

    private fun tapOutside(dialog: Dialog) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, -50f, -50f, 0)
            dialog.onTouchEvent(event)
            event.recycle()
        }
    }
}
