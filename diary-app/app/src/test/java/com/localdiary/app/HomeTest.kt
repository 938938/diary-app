package com.localdiary.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 메인 화면. 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class HomeTest : AppTest() {
    private val list get() = compose.onNode(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    private val pager get() = compose.onNode(keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))

    // 날짜 고르기

    @Test
    fun `새로 켜면 오늘이 선택되고 이번 달과 오늘의 일기가 나온다`() {
        app.addEntry("2027-01-14", "어제 일기")
        app.addEntry("2027-01-15", "오늘 일기")
        inApp {
            waitForText("오늘 일기")
            compose.onNodeWithText("2027년 1월").assertIsDisplayed()
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
            day("2027년 1월 15일").assertIsSelected()
            assertExpanded()
            assertFalse(exists("어제 일기"))
        }
    }

    @Test
    fun `달력은 목록 위에 있고 날짜를 누르면 그날의 일기만 나온다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-08", "지난 일기")
        app.addEntry("2027-01-08", "지난 일기 둘")
        inApp {
            waitForText("오늘 일기")
            val lastDay = day("2027년 1월 31일").getBoundsInRoot()
            assertTrue(lastDay.bottom <= compose.onNodeWithText("오늘 일기").getBoundsInRoot().top)

            clickDay("2027년 1월 8일")
            waitForText("지난 일기")
            compose.onNodeWithText("지난 일기 둘").assertIsDisplayed()
            compose.onNodeWithText("1월 8일 (금)").assertIsDisplayed()
            assertFalse(exists("오늘 일기"))
            day("2027년 1월 8일").assertIsSelected()
            day("2027년 1월 15일").assertIsNotSelected()
        }
    }

    @Test
    fun `고른 날짜의 일기로 저장되고 돌아오면 그 날짜에 새 일기가 보인다`() = inApp {
        for ((day, date) in listOf(3 to "2027-01-03", 15 to "2027-01-15", 28 to "2027-01-28")) {
            clickDay("2027년 1월 ${day}일")
            waitForText(if (day == 15) "오늘 일기 쓰기" else "1월 ${day}일 일기 쓰기")
            click(if (day == 15) "오늘 일기 쓰기" else "1월 ${day}일 일기 쓰기")
            waitUntil { hasEditor() }
            editor.performTextInput("$date 에 쓴 글")
            click("저장")
            waitForHome()
            waitForText("$date 에 쓴 글")
            day("2027년 1월 ${day}일").assertIsSelected()
            assertEquals(date, app.entryRows().last().date)
        }
        assertEquals(3, app.entryRows().size)
    }

    @Test
    fun `쓰기 버튼과 날짜 줄은 올해가 아니면 연도까지 적는다`() = inApp {
        waitForText("오늘 일기 쓰기")
        clickDay("2027년 1월 3일")
        waitForText("1월 3일 일기 쓰기")
        waitForText("1월 3일 (일)")
        turnTo("이전 달", "2026년 12월")
        clickDay("2026년 12월 25일")
        waitForText("2026년 12월 25일 일기 쓰기")
        waitForText("2026년 12월 25일 (금)")
    }

    @Test
    fun `일기가 없는 날은 없다고 적는다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp {
            waitForText("오늘 일기")
            assertFalse(exists("이 날 쓴 일기가 없어요."))
            clickDay("2027년 1월 16일")
            waitForText("이 날 쓴 일기가 없어요.")
            assertFalse(exists("오늘 일기"))
        }
    }

    @Test
    fun `날짜를 바꾼 뒤 그 날짜의 일기를 읽지 못하면 일기가 없다고 하지 않고 알린다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-08", "지난 일기")
        inApp {
            waitForText("오늘 일기")
            app.breakReads("entries")
            clickDay("2027년 1월 8일")
            waitForText("일기를 불러오지 못했어요.")
            compose.onNodeWithText("1월 8일 (금)").assertIsDisplayed()
            assertFalse(exists("오늘 일기") || exists("이 날 쓴 일기가 없어요."))

            app.repairReads("entries")
            clickDay("2027년 1월 15일")
            waitForText("오늘 일기")
        }
    }

    // 달 넘기기

    @Test
    fun `달을 넘겨도 선택한 날짜와 목록은 그대로다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp {
            waitForText("오늘 일기")
            turnTo("다음 달", "2027년 2월")
            turnTo("다음 달", "2027년 3월")
            compose.onNodeWithText("오늘 일기").assertIsDisplayed()
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
            compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
            turnTo("이전 달", "2027년 2월")
            turnTo("이전 달", "2027년 1월")
            day("2027년 1월 15일").assertIsSelected()
        }
    }

    @Test
    fun `화살표를 잇달아 누르면 누른 만큼 넘어간다`() = inApp {
        repeat(3) { compose.onNodeWithContentDescription("다음 달").performClick() }
        waitForText("2027년 4월")
        compose.waitForIdle()
        waitUntil { hasDay("2027년 4월 30일") }
        assertTrue(exists("2027년 4월"))
    }

    @Test
    fun `달력을 옆으로 밀면 달이 바뀌고 선택한 날짜는 그대로다`() = inApp {
        pager.performTouchInput { swipeLeft() }
        waitForText("2027년 2월")
        waitUntil { hasDay("2027년 2월 28일") && !hasDay("2027년 1월 15일") }
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
        pager.performTouchInput { swipeRight() }
        waitForText("2027년 1월")
        waitUntil { hasDay("2027년 1월 15일") }
        day("2027년 1월 15일").assertIsSelected()
    }

    @Test
    fun `12월 다음은 이듬해 1월이고 2월의 날 수가 맞다`() {
        app.clock.set("2027-12-15T09:00")
        inApp {
            turnTo("다음 달", "2028년 1월")
            turnTo("다음 달", "2028년 2월")
            waitUntil { hasDay("2028년 2월 29일 화요일") }
            assertFalse(hasDay("2028년 2월 30일") || hasDay("2028년 3월 1일"))
        }
        app.clock.set("2027-02-15T09:00")
        inApp {
            assertTrue(hasDay("2027년 2월 28일 일요일"))
            assertFalse(hasDay("2027년 2월 29일"))
            // 2027년 2월 1일은 월요일이라 둘째 칸이다.
            val cell = day("2027년 2월 1일").getBoundsInRoot()
            assertEquals(1, ((cell.left.value - 8) / (cell.right - cell.left).value + 0.5f).toInt())
        }
    }

    @Test
    fun `달력의 끝에서는 더 넘기는 화살표를 누를 수 없다`() {
        app.clock.set("2100-12-10T09:00")
        inApp {
            compose.onNodeWithContentDescription("다음 달").assertIsNotEnabled()
            compose.onNodeWithContentDescription("이전 달").assertIsEnabled()
        }
    }

    @Test
    fun `오늘 버튼은 다른 날짜나 다른 달을 볼 때만 있고 누르면 오늘로 돌아온다`() = inApp {
        assertFalse(exists("오늘"))
        clickDay("2027년 1월 8일")
        waitForText("오늘")
        click("오늘")
        waitUntil { !exists("오늘") }
        day("2027년 1월 15일").assertIsSelected()

        turnTo("이전 달", "2026년 12월")
        waitForText("오늘")
        click("오늘")
        waitForText("2027년 1월")
        waitUntil { !exists("오늘") }

        turnTo("이전 달", "2026년 12월")
        clickDay("2026년 12월 15일")
        waitForText("2026년 12월 15일 (화)")
        click("오늘")
        waitForText("1월 15일 (금) · 오늘")
        waitForText("2027년 1월")
        waitUntil { !exists("오늘") }
        day("2027년 1월 15일").assertIsSelected()
    }

    // 날짜 칸

    @Test
    fun `첫 일기를 쓰면 점이 생기고 마지막 일기를 지우면 사라진다`() = inApp {
        assertFalse(day("2027년 1월 15일").marks().dot)
        writeEntry("하나")
        waitUntil { spoken("2027년 1월 15일").endsWith("일기 1개") }
        assertTrue(day("2027년 1월 15일").marks().dot)
        assertFalse(day("2027년 1월 14일").marks().dot)
        writeEntry("둘")
        waitUntil { spoken("2027년 1월 15일").endsWith("일기 2개") }

        delete("하나")
        waitUntil { spoken("2027년 1월 15일").endsWith("일기 1개") }
        assertTrue(day("2027년 1월 15일").marks().dot)
        delete("둘")
        waitUntil { spoken("2027년 1월 15일").endsWith("일기 없음") }
        assertFalse(day("2027년 1월 15일").marks().dot)
    }

    @Test
    fun `화면 읽기 기능은 날짜와 요일, 오늘, 선택, 일기 개수를 읽는다`() {
        repeat(2) { app.addEntry("2027-01-15", "일기 $it") }
        inApp {
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 2개") }
            day("2027년 1월 15일").assertContentDescriptionEquals("2027년 1월 15일 금요일, 오늘, 일기 2개").assertIsSelected()
            day("2027년 1월 16일").assertContentDescriptionEquals("2027년 1월 16일 토요일, 일기 없음").assertIsNotSelected()
        }
    }

    @Test
    @Config(qualifiers = "+notnight-xhdpi")
    fun `밝은 모드에서 채움, 테두리, 점, 일요일이 겹쳐도 모두 보인다`() =
        checkDayMarks(Palette(fill = Color(0xFF1A1A1A), accent = Color(0xFF2A6F73), red = Color(0xFFB23A3A)))

    @Test
    @Config(qualifiers = "+night-xhdpi")
    fun `어두운 모드에서 채움, 테두리, 점, 일요일이 겹쳐도 모두 보인다`() =
        checkDayMarks(Palette(fill = Color(0xFFEDEDED), accent = Color(0xFF7FBFC2), red = Color(0xFFE8918B)))

    private fun checkDayMarks(palette: Palette) {
        // 오늘이 일요일이다.
        app.clock.set("2027-01-17T09:00")
        app.addEntry("2027-01-17", "오늘 일기")
        app.addEntry("2027-01-10", "지난 일기")
        inApp {
            waitUntil { spoken("2027년 1월 17일").endsWith("1개") && spoken("2027년 1월 10일").endsWith("1개") }
            fun marks(day: Int) = day("2027년 1월 ${day}일").marks(palette)
            assertEquals("선택한 오늘", Marks(filled = true, ring = "바깥", dot = true, red = false), marks(17))
            assertEquals("일기가 있는 일요일", Marks(filled = false, ring = null, dot = true, red = true), marks(10))
            assertEquals("일기가 없는 일요일", Marks(filled = false, ring = null, dot = false, red = true), marks(24))
            assertEquals("토요일", Marks(filled = false, ring = null, dot = false, red = false), marks(16))

            clickDay("2027년 1월 10일")
            waitForText("지난 일기")
            assertEquals("선택하지 않은 오늘", Marks(filled = false, ring = "숫자 둘레", dot = true, red = true), marks(17))
            assertEquals("선택한 일요일", Marks(filled = true, ring = null, dot = true, red = false), marks(10))
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `글자 크기를 가장 크게 해도 날짜 숫자와 버튼이 잘리지 않는다`() = inApp {
        val selected = day("2027년 1월 15일").captureToImage().toPixelMap()
        val circle = selected.columns { it == Color(0xFF1A1A1A) }
        assertTrue("동그라미 $circle / ${selected.width}", circle.first() > 4 && circle.last() < selected.width - 4)

        turnTo("이전 달", "2026년 12월")
        for (day in listOf(20, 28, 30)) {
            val pixels = day("2026년 12월 ${day}일").captureToImage().toPixelMap()
            val ink = pixels.columns { it != pixels[0, 0] }
            assertTrue("$day: $ink / ${pixels.width}", ink.first() > 8 && ink.last() < pixels.width - 8)
        }
        clickDay("2026년 12월 25일")
        waitForText("2026년 12월 25일 일기 쓰기")
        val button = compose.onNodeWithText("2026년 12월 25일 일기 쓰기").getUnclippedBoundsInRoot()
        assertTrue("$button", button.left.value >= 0 && button.right.value <= 360)
        val today = compose.onNodeWithText("오늘").getUnclippedBoundsInRoot()
        assertTrue("$today", today.right.value <= 360 && today.right > today.left)
    }

    // 목록

    @Test
    @Config(sdk = [26, 35], qualifiers = "+xhdpi")
    fun `목록의 일기는 세 줄까지 보이고 넘으면 셋째 줄에 줄임표가 그려진다`() {
        val three = "가\n\n다"
        val cut = listOf("라\n마\n바\n사", "줄바꿈 없이 긴 글 ".repeat(40), "자\n차\n\n카")
        for (text in listOf(three) + cut) app.addEntry("2027-01-15", text)
        // 셋째 줄에 줄임표만 있어야 하는 글과 견줄, 줄임표가 없는 글.
        app.addEntry("2027-01-15", "자\n차")
        inApp {
            waitForText(three)
            pushUp()
            val whole = compose.onNodeWithText(three).layout()
            assertEquals(3, whole.lineCount)
            assertFalse(whole.isLineEllipsized(2))
            for (text in cut) {
                val layout = compose.onNodeWithText(text).layout()
                assertEquals(text, 3, layout.lineCount)
                assertTrue(text, layout.isLineEllipsized(2))
            }
            // 빈 셋째 줄에도 줄임표가 실제로 그려진다.
            val blankThird = compose.onNodeWithText("자\n차\n\n카")
            val pixels = blankThird.captureToImage().toPixelMap()
            val third = blankThird.layout().let { it.getLineTop(2).toInt()..<it.getLineBottom(2).toInt() }
            val padding = (pixels.height - blankThird.layout().size.height) / 2
            val ink = third.sumOf { y -> (0 until pixels.width).count { x -> pixels[x, y + padding] != pixels[0, 0] } }
            assertTrue("셋째 줄에 그려진 점 $ink", ink in 4..400)
        }
    }

    @Test
    fun `생략된 일기를 누르면 읽기 화면에 전체가 나온다`() {
        val text = "하나\n둘\n\n넷\n다섯"
        app.addEntry("2027-01-15", text)
        inApp {
            click(text)
            waitForText("수정")
            waitUntil { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
            assertEquals(5, compose.onNodeWithText(text).layout().lineCount)
        }
    }

    // 스크롤하면 줄어드는 달력

    @Test
    fun `목록을 끝까지 밀어도 달력의 한 주와 날짜가 남고 마지막 일기가 버튼에 가려지지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            assertExpanded()
            repeat(12) { pushUp() }

            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            compose.onNodeWithText("2027년 1월").assertIsDisplayed()
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
            for (day in 10..16) day("2027년 1월 ${day}일").assertIsDisplayed()
            val last = compose.onNodeWithText("일기 20번").assertIsDisplayed().getBoundsInRoot()
            val button = compose.onNodeWithText("오늘 일기 쓰기").getBoundsInRoot()
            assertTrue("$last $button", last.bottom <= button.top)

            repeat(12) { pullDown() }
            compose.onNodeWithText("일기 1번").assertIsDisplayed()
            assertExpanded()
        }
    }

    @Test
    fun `목록보다 달력이 먼저 줄고, 펼칠 때는 목록이 맨 위에 닿은 뒤에 펼쳐진다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            // 달력이 줄어드는 거리보다 조금 짧게 민다.
            drag(-200f)
            compose.onNodeWithText("일기 1번").assertIsDisplayed()
            assertEquals(0f, listOffset(), 0f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")

            drag(-150f)
            assertTrue(listOffset() > 0f)
            drag(100f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `던진 힘으로 목록이 맨 위에 닿은 것만으로는 펼쳐지지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            pushUp()
            drag(-250f)
            val before = listOffset()
            assertTrue("$before", before > 200f)
            list.performTouchInput { swipe(Offset(centerX, top + 10), Offset(centerX, top + 160), 40) }
            compose.waitForIdle()
            assertEquals(0f, listOffset(), 0f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `일기를 읽고 돌아오면 보던 자리와 줄어든 달력이 그대로다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp { scenario ->
            waitForText("일기 1번")
            repeat(2) { pushUp() }
            compose.waitForIdle()
            val before = listOffset()
            assertTrue(before > 0f)
            val shown = (1..20).first { runCatching { compose.onNodeWithText("일기 ${it}번").assertIsDisplayed() }.isSuccess }
            click("일기 ${shown + 2}번")
            waitForText("수정")
            scenario.pressBack()
            waitForHome()
            waitUntil { exists("일기 ${shown + 2}번") && !exists("수정") }
            assertEquals(before, listOffset(), 0f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `조금만 밀고 놓으면 원래대로 돌아간다`() = inApp {
        waitForText("이 날 쓴 일기가 없어요.")
        drag(-60f)
        assertExpanded()
        drag(-200f)
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        drag(60f)
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
    }

    @Test
    fun `짧고 빠르게 밀면 절반을 넘지 않아도 줄고 펼쳐진다`() = inApp {
        waitForText("이 날 쓴 일기가 없어요.")
        // 천천히 밀면 원래대로 돌아가는 거리다.
        drag(-80f)
        assertExpanded()
        list.performTouchInput { swipe(Offset(centerX, bottom - 100), Offset(centerX, bottom - 200), 50) }
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        list.performTouchInput { swipe(Offset(centerX, top + 10), Offset(centerX, top + 110), 50) }
        assertExpanded()
    }

    @Test
    fun `줄어든 달력에서 날짜를 누르면 줄어든 채 그날의 첫 일기부터 나온다`() {
        repeat(20) { app.addEntry("2027-01-15", "금요일 ${it + 1}번") }
        repeat(20) { app.addEntry("2027-01-13", "수요일 ${it + 1}번") }
        inApp {
            waitForText("금요일 1번")
            repeat(4) { pushUp() }
            clickDay("2027년 1월 13일")
            waitForText("수요일 1번")
            compose.onNodeWithText("수요일 1번").assertIsDisplayed()
            assertFolded("2027년 1월 13일", others = "2027년 1월 8일")

            // 일기가 없는 날에서도 당기면 펼쳐진다.
            clickDay("2027년 1월 12일")
            waitForText("이 날 쓴 일기가 없어요.")
            assertFolded("2027년 1월 12일", others = "2027년 1월 8일")
            pullDown()
            assertExpanded()
        }
    }

    @Test
    fun `일기가 짧은 날도 밀면 줄고 당기면 펼쳐진다`() {
        app.addEntry("2027-01-15", "짧은 일기")
        inApp {
            waitForText("짧은 일기")
            pushUp()
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            compose.onNodeWithText("짧은 일기").assertIsDisplayed()
            pullDown()
            assertExpanded()
        }
    }

    @Test
    fun `다른 달을 보다가 목록을 밀면 선택한 날짜의 주와 그 달로 돌아온다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp {
            waitForText("오늘 일기")
            turnTo("다음 달", "2027년 2월")
            turnTo("다음 달", "2027년 3월")
            pushUp()
            waitForText("2027년 1월")
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            assertFalse(hasDay("2027년 3월"))
        }
    }

    @Test
    fun `줄어든 달력에서 달을 넘기면 펼쳐진 달이 나오고 선택한 날짜는 그대로다`() = inApp {
        waitForText("이 날 쓴 일기가 없어요.")
        pushUp()
        turnTo("다음 달", "2027년 2월")
        waitUntil { hasDay("2027년 2월 1일") && hasDay("2027년 2월 28일") }
        for (day in listOf(1, 14, 28)) day("2027년 2월 ${day}일").assertIsDisplayed()
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()

        pushUp()
        waitForText("2027년 1월")
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        turnTo("이전 달", "2026년 12월")
        for (day in listOf(1, 31)) day("2026년 12월 ${day}일").assertIsDisplayed()

        pushUp()
        waitForText("2027년 1월")
        pager.performTouchInput { swipeLeft() }
        waitForText("2027년 2월")
        for (day in listOf(1, 28)) day("2027년 2월 ${day}일").assertIsDisplayed()
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
    }

    @Test
    fun `줄어든 채 다른 달의 날짜에서 오늘로 돌아와도 줄어든 상태가 유지된다`() = inApp {
        turnTo("이전 달", "2026년 12월")
        clickDay("2026년 12월 15일")
        waitForText("2026년 12월 15일 (화)")
        pushUp()
        assertFolded("2026년 12월 15일", others = "2026년 12월 8일")
        click("오늘")
        waitForText("1월 15일 (금) · 오늘")
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
    }

    @Test
    fun `달력을 옆으로 밀던 중에 화면이 다시 만들어져도 한 달만 보인다`() = inApp { scenario ->
        pager.performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(-width * 0.03f, 0f)) }
        }
        scenario.recreate()
        waitForText("1월 15일 (금) · 오늘")
        assertOneMonth()
    }

    @Test
    fun `화살표를 눌러 넘어가던 중에 화면이 다시 만들어져도 한 달만 보인다`() = inApp { scenario ->
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("다음 달").performClick()
        compose.mainClock.advanceTimeBy(100)
        scenario.recreate()
        compose.mainClock.autoAdvance = true
        waitForText("1월 15일 (금) · 오늘")
        assertOneMonth()
    }

    @Test
    fun `마우스 휠로 조금씩 밀어도 두 달 사이나 중간 높이에 멈추지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            for (amount in listOf(1f, 3f, 5f, -1f, -30f, 1f)) {
                list.performMouseInput { moveTo(center); scroll(amount) }
                assertSettled()
            }
            for (amount in listOf(0.5f, 1f, 4f)) {
                pager.performMouseInput { moveTo(center); scroll(amount, ScrollWheel.Horizontal) }
                assertOneMonth()
            }
        }
    }

    @Test
    fun `화면 읽기 기능으로 조금씩 밀어도 두 달 사이나 중간 높이에 멈추지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            for (distance in listOf(50f, 150f, 100f, -120f, -400f, -60f)) {
                list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> assertTrue(scroll(0f, distance)) }
                assertSettled()
            }
            for (distance in listOf(60f, 250f)) {
                pager.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> assertTrue(scroll(distance, 0f)) }
                compose.waitForIdle()
                assertOneMonth()
            }
        }
    }

    @Test
    fun `달력을 옆으로 짧고 빠르게 튕겨도 펼친 달력과 줄어든 달력 모두 달이 넘어간다`() {
        for (folded in listOf(false, true)) for (half in listOf(60f, 100f, 150f)) for (millis in listOf(80L, 120L, 200L)) {
            for ((direction, month) in listOf(1 to "2027년 2월", -1 to "2026년 12월")) {
                inApp {
                    waitForText("이 날 쓴 일기가 없어요.")
                    if (folded) pushUp()
                    pager.performTouchInput {
                        val side = Offset(half * direction, 0f)
                        swipe(center + side, center - side, millis)
                    }
                    compose.waitForIdle()
                    val case = "줄어듦 $folded, 거리 ${half * 2}, ${millis}ms, 방향 $direction"
                    assertTrue(case, exists(month))
                    assertOneMonth()
                    assertSettled()
                    assertTrue("$case: 펼쳐지지 않았다", hasDay("$month 1일") && hasDay("$month 28일"))
                    compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun `달을 넘겨 펼쳐지던 중에 목록을 당겼다 놓아도 넘긴 달이 펼쳐진다`() = inApp {
        waitForText("이 날 쓴 일기가 없어요.")
        pushUp()
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("다음 달").performClick()
        // 아직 절반도 펼쳐지지 않았을 때 당긴다.
        compose.mainClock.advanceTimeBy(16)
        list.performTouchInput {
            down(Offset(centerX, top + 10))
            moveBy(Offset(0f, viewConfiguration.touchSlop + 1))
            moveBy(Offset(0f, 2f))
        }
        compose.mainClock.advanceTimeByFrame()
        list.performTouchInput {
            advanceEventTime(300)
            up()
        }
        compose.mainClock.autoAdvance = true
        waitForText("2027년 2월")
        assertOneMonth()
        assertSettled()
        assertTrue(exists("2027년 2월") && hasDay("2027년 2월 28일"))
    }

    @Test
    fun `선택한 주에 다른 달의 날짜가 있으면 그 자리는 비어 있다`() = inApp {
        // 1월 1일은 금요일, 31일은 일요일이다.
        for ((selected, shown, hidden) in listOf(
            Triple("2027년 1월 1일", listOf(1, 2), listOf("2026년 12월 31일", "2027년 1월 3일")),
            Triple("2027년 1월 31일", listOf(31), listOf("2027년 2월 1일", "2027년 1월 30일")),
        )) {
            clickDay(selected)
            pushUp()
            for (day in shown) day("2027년 1월 ${day}일").assertIsDisplayed()
            for (date in hidden) assertFalse(date, hasDay(date))
            pullDown()
            assertExpanded()
        }
    }

    @Test
    fun `달력을 위아래로 밀어도 줄고 펼쳐진다`() = inApp {
        pager.performTouchInput { swipe(Offset(centerX, bottom - 10), Offset(centerX, top + 10), 400) }
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        pager.performTouchInput { swipe(Offset(centerX, top), Offset(centerX, top + 300), 400) }
        assertExpanded()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun `가로 화면에서도 달력을 밀면 일기가 보인다`() {
        app.addEntry("2027-01-15", "가로에서 읽는 일기")
        inApp {
            waitForText("2027년 1월")
            compose.onNodeWithText("2027년 1월").performTouchInput { }
            pager.performTouchInput { swipe(Offset(centerX, 200f), Offset(centerX, 0f), 400) }
            waitForText("가로에서 읽는 일기")
            compose.onNodeWithText("가로에서 읽는 일기").assertIsDisplayed()
            day("2027년 1월 15일").assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun `가로 화면에서 펼친 달력의 첫 주가 요일 줄과 겹치지 않는다`() = checkLowScreen()

    @Test
    @Config(qualifiers = "w800dp-h360dp-land", fontScale = 2f)
    fun `가로 화면에서 글자가 가장 커도 첫 주가 요일 줄과 겹치지 않는다`() = checkLowScreen()

    /** 2027년 1월은 여섯 주다. */
    private fun checkLowScreen() = inApp {
        val weekdays = compose.onNodeWithText("월").getUnclippedBoundsInRoot()
        val firstWeek = day("2027년 1월 1일").getUnclippedBoundsInRoot()
        assertTrue("$weekdays $firstWeek", firstWeek.top >= weekdays.bottom)
        assertTrue("$weekdays", weekdays.top >= compose.onNodeWithText("2027년 1월").getUnclippedBoundsInRoot().bottom)
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
        day("2027년 1월 1일").assertIsDisplayed()
        clickDay("2027년 1월 1일")
        waitForText("1월 1일 (금)")
    }

    @Test
    fun `화면 읽기 기능으로도 줄이고 펼친다`() = inApp {
        val title = compose.onNodeWithText("2027년 1월")
        title.performSemanticsAction(SemanticsActions.Collapse)
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        title.performSemanticsAction(SemanticsActions.Expand)
        assertExpanded()
    }

    // 상태 지키기

    @Test
    fun `화면을 돌려도 고른 날짜, 보던 달, 줄어든 상태가 그대로다`() = inApp { scenario ->
        clickDay("2027년 1월 20일")
        turnTo("다음 달", "2027년 2월")
        scenario.recreate()
        waitForText("2027년 2월")
        compose.onNodeWithText("1월 20일 (수)").assertIsDisplayed()
        day("2027년 2월 28일").assertIsDisplayed()

        pushUp()
        scenario.recreate()
        waitForText("1월 20일 (수)")
        assertFolded("2027년 1월 20일", others = "2027년 1월 8일")
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 고른 날짜와 보던 달이 그대로다`() = throughSystemKill(
        before = {
            clickDay("2027년 1월 20일")
            turnTo("다음 달", "2027년 2월")
        },
    ) {
        waitForText("2027년 2월")
        waitForText("1월 20일 (수)")
        compose.onNodeWithText("1월 20일 일기 쓰기").assertIsDisplayed()
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 줄어든 상태가 그대로다`() = throughSystemKill(
        before = {
            clickDay("2027년 1월 20일")
            waitForText("1월 20일 (수)")
            pushUp()
        },
    ) {
        waitForText("1월 20일 (수)")
        assertFolded("2027년 1월 20일", others = "2027년 1월 8일")
    }

    @Test
    fun `앱을 새로 켜면 오늘과 펼친 달력으로 시작한다`() {
        inApp {
            clickDay("2027년 1월 20일")
            pushUp()
        }
        inApp {
            day("2027년 1월 15일").assertIsSelected()
            assertExpanded()
        }
    }

    // 날짜가 바뀔 때

    @Test
    fun `다음 날 돌아오면 오늘이 선택되고, 같은 날 돌아오면 그대로다`() {
        app.addEntry("2027-01-16", "새 날의 일기")
        app.clock.set("2027-01-15T09:00")
        inApp { scenario ->
            clickDay("2027년 1월 8일")
            turnTo("이전 달", "2026년 12월")
            scenario.hideAndShow()
            compose.onNodeWithText("1월 8일 (금)").assertIsDisplayed()
            compose.onNodeWithText("2026년 12월").assertIsDisplayed()

            scenario.returnAt("2027-01-16T07:00")
            waitForText("1월 16일 (토) · 오늘")
            waitForText("새 날의 일기")
            compose.onNodeWithText("2027년 1월").assertIsDisplayed()
            day("2027년 1월 16일").assertIsSelected()
            waitUntil { !exists("오늘") }
        }
    }

    @Test
    fun `줄어든 채 다른 달의 다음 날 돌아오면 줄어든 채 오늘의 주가 나온다`() {
        app.clock.set("2026-12-15T09:00")
        inApp { scenario ->
            waitForText("이 날 쓴 일기가 없어요.")
            pushUp()
            assertFolded("2026년 12월 15일", others = "2026년 12월 8일")
            scenario.returnAt("2027-01-16T07:00")
            waitForText("1월 16일 (토) · 오늘")
            waitForText("2027년 1월")
            assertFolded("2027년 1월 16일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `시스템이 앱을 끝낸 뒤 다음 날 돌아와도 오늘이 선택된다`() = throughSystemKill(
        before = { clickDay("2027년 1월 8일") },
        away = { app.clock.set("2027-01-16T07:00") },
    ) {
        waitForText("1월 16일 (토) · 오늘")
        day("2027년 1월 16일").assertIsSelected()
    }

    @Test
    fun `빈 새 일기 화면으로 다음 날 돌아오면 오늘이 선택된 메인이 나온다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("  \n")
        scenario.returnAt("2027-01-16T07:00")
        waitForHome()
        waitForText("1월 16일 (토) · 오늘")
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `시스템이 앱을 끝낸 뒤 다음 날 돌아와도 빈 새 일기 화면은 닫힌다`() = throughSystemKill(
        before = { openNewEntry() },
        away = { app.clock.set("2027-01-16T07:00") },
    ) {
        waitForHome()
        waitForText("1월 16일 (토) · 오늘")
    }

    @Test
    fun `빈 새 일기 화면은 같은 날 돌아오면 그대로 있다`() = inApp { scenario ->
        openNewEntry()
        scenario.returnAt("2027-01-15T23:00")
        compose.waitForIdle()
        assertTrue(hasEditor())
        compose.onNodeWithText("2027년 1월 15일 (금)").assertExists()
    }

    @Test
    fun `글이 있는 쓰기 화면으로 다음 날 돌아와 저장하면 메인이 저장한 날짜를 보여준다`() {
        for ((name, leave) in mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
            "저장" to { click("저장") },
            "뒤로 가기" to { it.pressBack() },
        )) {
            app.clock.set("2027-01-15T22:00")
            inApp { scenario ->
                openNewEntry()
                editor.performTextInput("$name 전날 쓰던 글")
                scenario.returnAt("2027-01-16T07:00")
                compose.waitForIdle()
                assertEquals("$name 전날 쓰던 글", editor.text())
                compose.onNodeWithText("2027년 1월 15일 (금)").assertExists()
                leave(scenario)
                waitForHome()
                waitForText("$name 전날 쓰던 글")
                compose.onNodeWithText("1월 15일 (금)").assertIsDisplayed()
                day("2027년 1월 15일").assertIsSelected()
                day("2027년 1월 16일").assertIsNotSelected()
                assertEquals("2027-01-15", app.entryRows().last().date)
            }
        }
    }

    @Test
    fun `다음 날 돌아와 저장이 한 번 실패해도 다시 저장하면 저장한 날짜가 선택된다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("전날 쓰던 글")
        scenario.returnAt("2027-01-16T07:00")
        app.breakEntryWrites()
        click("저장")
        waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        assertEquals("전날 쓰던 글", editor.text())
        assertEquals(emptyList<Any>(), app.entryRows())

        app.repairEntryWrites()
        click("저장")
        waitForHome()
        waitForText("전날 쓰던 글")
        compose.onNodeWithText("1월 15일 (금)").assertIsDisplayed()
        day("2027년 1월 15일").assertIsSelected()
        assertEquals("2027-01-15", app.entryRows().single().date)
    }

    @Test
    fun `저장하고 메인으로 돌아올 때 오늘이 잠깐도 보이지 않는다`() {
        app.addEntry("2027-01-16", "새 날의 일기")
        app.clock.set("2027-01-15T22:00")
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("전날 쓰던 글")
            scenario.returnAt("2027-01-16T07:00")
            compose.waitForIdle()
            // 가려진 메인이 오늘의 일기를 읽어 둔 뒤 더 읽지 않게 되는 시간(5초)이 지났다.
            passTime(6_000)
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("저장").performClick()
            var frames = 0
            while (!exists("1월 15일 (금)")) {
                assertTrue("메인이 나오지 않는다", frames++ < 500)
                assertFalse(exists("1월 16일 (토) · 오늘") || exists("새 날의 일기") || exists("오늘 일기 쓰기"))
                compose.mainClock.advanceTimeByFrame()
                await { app.store.inOrder {}.await() }
            }
            repeat(30) {
                assertFalse(exists("1월 16일 (토) · 오늘") || exists("새 날의 일기") || exists("오늘 일기 쓰기"))
                compose.mainClock.advanceTimeByFrame()
            }
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `다음 날 돌아와 버리거나 저장된 것이 없으면 오늘이 선택된다`() {
        app.addEntry("2027-01-15", "원래 일기")
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("버릴 글")
            scenario.returnAt("2027-01-16T07:00")
            click("취소")
            click("버리기")
            waitForHome()
            waitForText("1월 16일 (토) · 오늘")

            clickDay("2027년 1월 15일")
            openEdit("원래 일기")
            scenario.returnAt("2027-01-17T07:00")
            scenario.pressBack()
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            waitForText("1월 17일 (일) · 오늘")
            assertEquals(listOf("원래 일기"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `시스템이 앱을 끝낸 뒤 다음 날 돌아와 저장해도 저장한 날짜가 선택된다`() = throughSystemKill(
        before = {
            openNewEntry()
            editor.performTextInput("전날 쓰던 글")
        },
        away = { app.clock.set("2027-01-16T07:00") },
    ) {
        waitUntil { hasEditor() }
        click("저장")
        waitForHome()
        waitForText("전날 쓰던 글")
        day("2027년 1월 15일").assertIsSelected()
    }

    @Test
    fun `다음 날 돌아온 뒤 시스템이 앱을 끝내도 저장한 날짜가 선택된다`() = throughSystemKill(
        before = {
            openNewEntry()
            editor.performTextInput("전날 쓰던 글")
        },
        away = { app.clock.set("2027-01-16T07:00") },
        again = true,
    ) {
        waitUntil { hasEditor() }
        click("저장")
        waitForHome()
        waitForText("전날 쓰던 글")
        day("2027년 1월 15일").assertIsSelected()
    }

    @Test
    fun `고치던 일기를 다음 날 저장하면 읽기 화면을 거쳐 그 날짜의 메인으로 온다`() {
        app.addEntry("2027-01-08", "지난 일기")
        inApp { scenario ->
            clickDay("2027년 1월 8일")
            openEdit("지난 일기")
            editor.performTextInput(" 고침")
            scenario.returnAt("2027-01-16T07:00")
            click("저장")
            waitForText("지난 일기 고침")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            waitForText("지난 일기 고침")
            waitForText("1월 8일 (금)")
            day("2027년 1월 8일").assertIsSelected()
        }
    }

    @Test
    fun `같은 날 저장한 것으로는 메인의 날짜가 바뀌지 않는다`() {
        app.addEntry("2027-01-08", "지난 일기")
        inApp { scenario ->
            clickDay("2027년 1월 8일")
            click("지난 일기")
            waitForText("수정")
            // 읽는 중에 날짜가 바뀌어 메인은 오늘이 되었고, 고치는 동안에는 바뀌지 않았다.
            scenario.returnAt("2027-01-16T07:00")
            click("수정")
            waitUntil { hasEditor() }
            editor.performTextInput(" 고침")
            scenario.hideAndShow()
            click("저장")
            waitForText("지난 일기 고침")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            waitForText("1월 16일 (토) · 오늘")
        }
    }

    @Test
    fun `모두 지운 수정 화면은 새 일기가 아니므로 다음 날에도 닫지 않는다`() {
        app.addEntry("2027-01-15", "원래 일기")
        inApp { scenario ->
            openEdit("원래 일기")
            editor.performTextClearance()
            scenario.returnAt("2027-01-16T07:00")
            compose.waitForIdle()
            assertEquals("", editor.text())
        }
        assertEquals(listOf("원래 일기"), app.entryRows().map { it.content })
    }

    @Test
    fun `보고 있는 중에 자정이 지나면 오늘 표시만 옮겨 간다`() {
        app.clock.set("2027-01-15T23:59:30")
        inApp {
            waitUntil { spoken("2027년 1월 15일").contains("오늘") }
            app.clock.set("2027-01-16T00:00:01")
            compose.mainClock.advanceTimeBy(31_000)
            waitUntil { spoken("2027년 1월 16일").contains("오늘") }
            assertFalse(spoken("2027년 1월 15일").contains("오늘"))
            day("2027년 1월 15일").assertIsSelected()
            waitForText("1월 15일 (금)")
            waitForText("1월 15일 일기 쓰기")
            waitForText("오늘")
        }
    }

    /** 한 달만 화면에 꼭 맞게 보인다. */
    private fun assertOneMonth() {
        compose.waitForIdle()
        val page = pager.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        assertEquals("페이지 위치", 0f, page % pager.fetchSemanticsNode().size.width, 0f)
        val days = compose.onAllNodes(keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes()
        val months = days.map { it.config[SemanticsProperties.ContentDescription].single().substringBefore("월") }.toSet()
        assertEquals(months.toString(), 1, months.size)
        assertTrue(days.all { it.positionInRoot.x >= 7f && it.positionInRoot.x + it.size.width <= 377f })
    }

    /** 달력이 다 펼쳐졌거나 한 주로 줄어 있다. */
    private fun assertSettled() {
        compose.waitForIdle()
        val height = pager.fetchSemanticsNode().size.height
        val days = compose.onAllNodes(keyIsDefined(SemanticsProperties.Selected)).fetchSemanticsNodes()
        val week = days.first().size.height
        val weeks = days.map { it.positionInRoot.y }.toSet().size
        assertEquals("달력 높이 $height, 한 주 $week, 주 $weeks", (week * weeks).toFloat(), height.toFloat(), 6f)
    }

    private fun assertExpanded() {
        compose.waitForIdle()
        for (day in listOf(1, 8, 15, 22, 31)) day("2027년 1월 ${day}일").assertIsDisplayed()
    }

    /** [selected]가 있는 한 주만 남아 있다. [others]는 다른 주의 날짜다. */
    private fun assertFolded(selected: String, others: String) {
        compose.waitForIdle()
        day(selected).assertIsDisplayed().assertIsSelected()
        assertFalse(hasDay(others))
        val week = day(selected).getBoundsInRoot()
        val calendar = pager.getBoundsInRoot()
        assertEquals((week.bottom - week.top).value, (calendar.bottom - calendar.top).value, 1f)
    }

    private fun turnTo(arrow: String, month: String) {
        compose.onNodeWithContentDescription(arrow).performClick()
        waitForText(month)
        compose.waitForIdle()
    }

    private fun delete(text: String) {
        click(text)
        waitForText("수정")
        click("삭제")
        waitForText("그대로 두기")
        compose.onAllNodesWithText("삭제")[1].performClick()
        waitForHome()
        waitUntil { !exists(text) }
    }

    private fun pushUp() = list.performTouchInput { swipe(Offset(centerX, bottom - 100), Offset(centerX, top - 300), 400) }

    private fun pullDown() = list.performTouchInput { swipe(Offset(centerX, top + 10), Offset(centerX, top + 400), 400) }

    /** 천천히 밀고 멈춘 뒤 놓는다. 던지는 힘이 없다. */
    private fun drag(distance: Float) {
        list.performTouchInput {
            val start = Offset(centerX, if (distance < 0) bottom - 100 else top + 10)
            down(start)
            // 눌렀다가 움직였다고 인정받는 거리는 목록이 쓰지 않는다.
            moveBy(Offset(0f, if (distance < 0) -viewConfiguration.touchSlop else viewConfiguration.touchSlop))
            dragSlowly(distance)
            advanceEventTime(500)
            up()
        }
        compose.waitForIdle()
    }

    private fun TouchInjectionScope.dragSlowly(distance: Float) = repeat(20) { moveBy(Offset(0f, distance / 20), 30) }

    private fun listOffset(): Float =
        list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun spoken(date: String): String =
        day(date).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)!!.single()

    private fun ActivityScenario<MainActivity>.returnAt(seoulTime: String) {
        pressHome()
        app.clock.set(seoulTime)
        moveToState(Lifecycle.State.RESUMED)
    }

    // 날짜 칸에 그려진 것 읽기

    private class Palette(val fill: Color, val accent: Color, val red: Color)

    private data class Marks(val filled: Boolean, val ring: String?, val dot: Boolean, val red: Boolean)

    private fun SemanticsNodeInteraction.marks(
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

    private fun PixelMap.rows(match: (Color) -> Boolean) =
        (0 until height).filter { y -> (0 until width).any { match(this[it, y]) } }

    private fun PixelMap.columns(match: (Color) -> Boolean) =
        (0 until width).filter { x -> (0 until height).any { match(this[x, it]) } }
}
