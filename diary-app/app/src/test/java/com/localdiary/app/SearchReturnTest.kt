package com.localdiary.app

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.localdiary.app.ui.search.SearchViewModel
import com.localdiary.app.widget.WriteWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

private const val GUIDE = "찾고 싶은 글자를 입력하세요."
private const val SAVE_FAILED = "저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."
private const val GO = "이 날짜로 이동"

/** 검색 결과에서 그 날짜로 갔다가 돌아오기(R31, F15). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class SearchReturnTest : HomeScreenTest() {
    private val quick get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction()))
    private val results get() = compose.onNode(hasScrollToIndexAction())

    // 1, 14: 모양

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드의 달력 그림은 버튼 테두리 색이고 결과를 늘리지 않으며 날짜와 함께 읽힌다`() = checkButton(Color(0xFF767676))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드의 달력 그림은 버튼 테두리 색이고 결과를 늘리지 않으며 날짜와 함께 읽힌다`() = checkButton(Color(0xFF8C8C8C))

    private fun checkButton(color: Color) {
        app.addEntry("2026-12-25", "한강공원")
        app.addEntry("2026-10-03", "공원")
        inApp {
            searchFor("공원")
            waitForText("2개 찾음")
            val buttons = compose.onAllNodes(hasContentDescription(GO, substring = true)).fetchSemanticsNodes()
            assertEquals(
                listOf("2026년 12월 25일 (금), $GO", "2026년 10월 3일 (토), $GO"),
                buttons.map { it.config[SemanticsProperties.ContentDescription].single() },
            )
            for (button in buttons) {
                assertTrue("${button.size}", button.size.width >= 48 && button.size.height >= 48)
                assertEquals(Role.Button, button.config[SemanticsProperties.Role])
                assertTrue(SemanticsActions.OnClick in button.config)
            }
            val date = part("2026년 12월 25일 (금)").getUnclippedBoundsInRoot()
            val text = part("한강공원").getUnclippedBoundsInRoot()
            assertEquals("날짜와 글 사이", 4f, (text.top - date.bottom).value, 0.5f)
            val row = compose.onNode(hasText("한강공원") and keyIsDefined(SemanticsActions.OnClick)).getUnclippedBoundsInRoot()
            // 위아래 여백 16, 날짜와 글 사이 4를 빼면 글자뿐이다.
            val letters = (date.bottom - date.top) + (text.bottom - text.top)
            assertEquals("결과의 높이", 36f + letters.value, (row.bottom - row.top).value, 1f)
            val button = goTo("2026년 12월 25일").getUnclippedBoundsInRoot()
            assertEquals("날짜 줄의 가운데", ((date.top + date.bottom) / 2).value, ((button.top + button.bottom) / 2).value, 1f)
            assertEquals("그림은 글의 오른쪽 끝에 맞춘다", 364f, button.right.value - 14f, 1f)
            val pixels = goTo("2026년 12월 25일").captureToImage().toPixelMap()
            val drawn = (0 until pixels.width).flatMap { x -> (0 until 24).map { y -> pixels[x, y] } }.toSet()
            // 선 가장자리의 점은 바탕과 섞여 연하다. 비슷한 점이 있는지만 보면 더 진한 색으로 바뀐 것을 놓친다.
            val strongest = if (color.red > 0.5f) drawn.maxBy { it.red } else drawn.minBy { it.red }
            assertTrue("그림에서 가장 진한 점: $strongest", near(strongest, color))
        }
    }

    private fun near(a: Color, b: Color) = listOf(a.red - b.red, a.green - b.green, a.blue - b.blue).all { it in -0.06f..0.06f }

    @Test
    @Config(qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun `글자가 가장 커도 날짜와 달력 그림이 겹치지 않는다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp {
            searchFor("공원")
            waitForText("1개 찾음")
            val date = part("2026년 12월 25일 (금)").assertIsDisplayed()
            assertFalse(date.layout().isCut())
            val icon = goTo("2026년 12월 25일").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(date.getUnclippedBoundsInRoot().right.value <= icon.left.value + 14)
            assertTrue(icon.right.value <= 320)
        }
    }

    @Test
    fun `그림의 가장자리를 눌러도 날짜로 가고 그 밖의 글을 누르면 읽기 화면이다`() {
        app.addEntry("2026-12-25", "한강공원 " + "긴 글 ".repeat(40))
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            val spot = goTo("2026년 12월 25일").getUnclippedBoundsInRoot()
            fun tap(x: Float, y: Float) = compose.onNode(isRoot()).performTouchInput { click(Offset(x, y)) }
            for ((x, y) in listOf(spot.left.value + 2 to spot.top.value + 2, spot.right.value - 2 to spot.bottom.value - 2)) {
                tap(x, y)
                waitForHomeAt("2026년 12월 25일")
                scenario.backToResults("1개 찾음")
            }
            for ((x, y) in listOf(spot.left.value - 4 to spot.top.value + 24, spot.right.value - 24 to spot.bottom.value + 4)) {
                tap(x, y)
                waitForText("수정")
                waitUntil { !hasEditor() }
                scenario.pressBack()
                waitUntil { hasEditor() && !exists("수정") }
            }
        }
    }

    // 2: 도착한 메인

    @Test
    fun `과거, 미래, 다른 해의 날짜로 가면 그 달이 펼쳐지고 그날의 첫 일기부터 보인다`() {
        for (date in listOf("2019-02-28", "2026-12-25", "2027-01-03", "2027-01-15", "2031-08-09")) {
            repeat(12) { app.addEntry(date, "$date 공원 ${it + 1}번") }
        }
        val places = mapOf<String, () -> Unit>(
            "처음 그대로" to { },
            "줄어든 달력과 내린 목록" to { repeat(3) { pushUp() }; assertTrue(listOffset() > 0f) },
            "다른 달을 보는 중" to { nextMonth("2027년 2월") },
        )
        for ((place, prepare) in places) inApp { scenario ->
            waitForText("2027-01-15 공원 1번")
            prepare()
            searchFor("공원")
            waitForText("60개 찾음")
            fun goTo(date: String) =
                compose.onAllNodes(hasContentDescription("$date (", substring = true) and hasContentDescription(GO, substring = true))[1]
            for ((index, date) in listOf(1 to "2031년 8월 9일", 20 to "2027년 1월 15일", 30 to "2027년 1월 3일", 40 to "2026년 12월 25일", 55 to "2019년 2월 28일")) {
                results.performScrollToIndex(index)
                compose.waitForIdle()
                goTo(date).performClick()
                waitForHomeAt(date)
                assertSettled()
                val month = date.substringBefore("월") + "월"
                assertTrue("$place: $date", exists(month) && hasDay("$month 1일") && hasDay("$month 28일"))
                assertEquals("$place: $date", 0f, listOffset(), 0f)
                val (y, m, d) = Regex("\\d+").findAll(date).map { it.value.padStart(2, '0') }.toList()
                waitUntil { exists("$y-$m-$d 공원 1번") }
                // 목록을 내려 둔 채 돌아갔다가 같은 날짜로 다시 와도 첫 일기부터다.
                repeat(3) { pushUp() }
                compose.waitForIdle()
                assertTrue(listOffset() > 0f)
                scenario.backToResults("")
                goTo(date).performClick()
                waitForHomeAt(date)
                assertSettled()
                assertTrue("$place: $date", hasDay("$month 1일") && hasDay("$month 28일"))
                assertEquals("$place: $date", 0f, listOffset(), 0f)
                scenario.backToResults("")
            }
        }
    }

    /** 메인이 사라지는 중이면 목록이 화면에 남아 있어, 기억해 둔 자리를 버리는 것만으로는 첫 일기로 가지 않는다. */
    @Test
    fun `검색으로 돌아오는 전환이 끝나기 전에 같은 날짜를 다시 눌러도 첫 일기부터 보인다`() {
        repeat(12) { app.addEntry("2026-12-25", "공원 ${it + 1}번") }
        for (frames in listOf(2, 3, 5, 8, 12, 20, 60)) inApp { scenario ->
            fun press() = compose.onAllNodes(hasContentDescription(GO, substring = true))[1].performClick()
            searchFor("공원")
            waitForText("12개 찾음")
            press()
            waitForHomeAt("2026년 12월 25일")
            waitForText("공원 1번")
            repeat(3) { pushUp() }
            compose.waitForIdle()
            assertTrue(listOffset() > 0f)
            frameByFrame {
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                framesUntil { compose.onAllNodes(hasContentDescription(GO, substring = true)).fetchSemanticsNodes().size > 1 }
                repeat(frames) { nextFrame() }
                press()
                repeat(3) { nextFrame() }
            }
            waitForHomeAt("2026년 12월 25일")
            assertSettled()
            assertEquals("$frames", 0f, listOffset(), 0f)
            waitForText("공원 1번")
        }
    }

    // 3, 4: 돌아오기

    @Test
    fun `뒤로 가면 검색어와 결과와 보던 자리가 그대로이고 또 가면 마지막으로 보던 날짜의 메인, 그다음은 닫힌다`() {
        addMany(60)
        inApp { scenario ->
            searchFor("공원")
            val before = scrollTo31()
            goTo("2000년 2월 1일").performClick()
            waitForHomeAt("2000년 2월 1일")
            clickDay("2000년 2월 3일")
            waitForHomeAt("2000년 2월 3일")
            passTime(10_000)
            scenario.backToResults("")
            assertEquals(before, compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot())
            // 돌아온 결과도 눌린다.
            click("31번째 공원")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitUntil { hasEditor() && !exists("수정") }
            assertEquals(before, compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot())
            scenario.pressBack()
            waitForHomeAt("2000년 2월 3일")
            scenario.assertBackCloses()
        }
    }

    // 5: 이동한 메인에서 한 일

    @Test
    fun `메인에서 무엇을 하고 와도 뒤로 가면 보던 결과다`() {
        app.addEntry("2026-12-25", "한강공원")
        app.addEntry("2027-01-15", "공원 오늘")
        val doings = mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
            "다른 날짜" to { clickDay("2026년 12월 3일"); waitForHomeAt("2026년 12월 3일") },
            "하루 밀기" to {
                compose.onNodeWithText("한강공원").performTouchInput { swipe(Offset(300f, centerY), Offset(60f, centerY), 80) }
                waitForHomeAt("2026년 12월 26일")
            },
            "달 넘기기" to { nextMonth("2027년 1월") },
            "오늘" to { click("오늘"); waitForHomeAt("2027년 1월 15일") },
            "읽기" to { click("한강공원"); waitForText("수정"); it.leaveTo("2026년 12월 25일") },
            "쓰기" to {
                compose.onNodeWithText("일기 쓰기", substring = true).performClick()
                waitUntil { hasEditor() }
                it.leaveTo("2026년 12월 25일")
            },
            "휴지통" to { openTrash(); waitForText("휴지통이 비어 있어요."); it.leaveTo("2026년 12월 25일") },
            "백업" to { openBackup(); it.leaveTo("2026년 12월 25일") },
            "연·월 창" to { click("2026년 12월"); waitForText("닫기"); click("닫기"); waitUntil { !exists("닫기") } },
            "다시 만들어짐" to { it.recreate(); waitForHomeAt("2026년 12월 25일") },
            "앱을 나갔다 옴" to { it.hideAndShow() },
        )
        for ((name, act) in doings) inApp { scenario ->
            searchFor("공원")
            waitForText("2개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            act(scenario)
            assertFalse(name, hasEditor())
            scenario.backToResults("2개 찾음")
            scenario.pressBack()
            waitForHome()
            scenario.assertBackCloses()
        }
    }

    @Test
    fun `그 사이에 고치거나 지운 일기가 결과와 개수에 반영되어 있다`() {
        app.addEntry("2026-12-25", "공원 지울 일기")
        app.addEntry("2026-12-25", "공원 고칠 일기")
        app.addEntry("2026-12-20", "공원 남을 일기")
        inApp { scenario ->
            searchFor("공원")
            waitForText("3개 찾음")
            goTo("2026년 12월 20일").performClick()
            waitForHomeAt("2026년 12월 20일")
            clickDay("2026년 12월 25일")
            click("공원 지울 일기")
            click("삭제")
            waitForText("그대로 두기")
            compose.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
            waitForHomeAt("2026년 12월 25일")
            openEdit("공원 고칠 일기")
            editor.performTextReplacement("공원 고친 일기")
            click("저장")
            waitUntil { !hasEditor() && exists("수정") }
            scenario.leaveTo("2026년 12월 25일")
            scenario.backToResults("2개 찾음")
            waitUntil { exists("공원 고친 일기") }
            assertFalse(exists("공원 지울 일기") || exists("공원 고칠 일기"))
        }
    }

    // 6, 12: 바로 입력칸

    @Test
    fun `이동한 메인에서 쓰던 글은 먼저 저장되고 그다음 뒤로 가기에서 결과로 간다`() {
        app.addEntry("2026-12-25", "한강공원")
        // 앱이 가려졌다 보이면 뒤로 가기를 받는 차례가 바뀔 수 있다.
        for (hide in listOf(false, true)) inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            quick.performTextInput("쓰던 글 $hide")
            waitForText("넓게 쓰기")
            if (hide) scenario.hideAndShow()

            app.breakEntryWrites()
            scenario.pressBack()
            waitForNotice(SAVE_FAILED)
            compose.waitForIdle()
            assertEquals("쓰던 글 $hide", quick.text())
            assertEquals("2026년 12월 25일", selectedDay())
            assertFalse(hasEditor())
            app.repairEntryWrites()

            scenario.pressBack()
            waitUntil { !exists("넓게 쓰기") }
            compose.waitForIdle()
            assertFalse("저장하자마자 검색으로 갔다", hasEditor())
            assertEquals("2026년 12월 25일", selectedDay())
            assertEquals(listOf("2026-12-25"), app.entryRows().filter { it.content == "쓰던 글 $hide" }.map { it.date })
            scenario.backToResults("1개 찾음")
            assertEquals(emptyList<String>(), app.draftTexts())
        }
        assertEquals(3, app.entryRows().size)
    }

    @Test
    fun `글 없이 입력칸만 선택했으면 선택이 풀린 뒤에 결과로 간다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            quick.performClick()
            waitForText("넓게 쓰기")
            scenario.pressBack()
            waitUntil { !exists("넓게 쓰기") }
            assertFalse(hasEditor())
            scenario.backToResults("1개 찾음")
        }
    }

    @Test
    fun `검색하기 전에 쓰던 글은 쓰던 날짜의 일기 하나로 남는다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            waitUntil { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
            quick.performTextInput("공원 가기 전에 쓴 글")
            waitForText("넓게 쓰기")
            searchFor("한강")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            assertEquals("", quick.text())
            scenario.backToResults("1개 찾음")
        }
        assertEquals(
            listOf("2026-12-25" to "한강공원", "2027-01-15" to "공원 가기 전에 쓴 글"),
            app.entryRows().map { it.date to it.content },
        )
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    // 7: 쌓이지 않음

    @Test
    fun `메인에서 검색을 누르면 빈 검색이 새로 열리고 되풀이해도 화면이 쌓이지 않는다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            repeat(5) {
                openSearch()
                waitForText(GUIDE)
                assertEquals("", editor.text())
                assertTrue(scenario.keyboardRequested())
                type("공원")
                waitForText("1개 찾음")
                goTo("2026년 12월 25일").performClick()
                waitForHomeAt("2026년 12월 25일")
            }
            openSearch()
            waitForText(GUIDE)
            assertEquals("", editor.text())
            scenario.pressBack()
            waitForHomeAt("2026년 12월 25일")
            scenario.assertBackCloses()
        }
        // 갔다가 돌아오기를 되풀이해도 같다.
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            repeat(5) {
                goTo("2026년 12월 25일").performClick()
                waitForHomeAt("2026년 12월 25일")
                scenario.backToResults("1개 찾음")
            }
            scenario.pressBack()
            waitForHomeAt("2026년 12월 25일")
            scenario.assertBackCloses()
        }
    }

    // 8: 위젯

    @Test
    fun `위젯을 누르면 오늘의 새 일기가 열리고 보던 검색은 없어진다`() {
        app.addEntry("2026-12-25", "한강공원")
        val places = mapOf<String, () -> Unit>(
            "이동한 메인" to { },
            "이동한 메인에서 읽기" to { click("한강공원"); waitForText("수정") },
            "이동한 메인에서 오늘 쓰기" to { click("오늘"); waitForHomeAt("2027년 1월 15일"); openNewEntry() },
            "이동하지 않은 검색" to { },
        )
        for ((place, go) in places) inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            if (place != "이동하지 않은 검색") {
                goTo("2026년 12월 25일").performClick()
                waitForHomeAt("2026년 12월 25일")
                waitForText("한강공원")
            }
            go()
            scenario.pressWidget()
            waitUntil { hasEditor() && exists("2027년 1월 15일 (금)") && !exists("1개 찾음") && !exists("수정") }
            assertEquals(place, "", editor.text())
            scenario.leaveTo("2027년 1월 15일")
            scenario.assertBackCloses()
        }
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `달력 그림을 누르고 키보드를 기다리는 동안 위젯을 누르면 그 날짜로 가지 않는다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            scenario.keyboardHeight(300)
            frameByFrame {
                goTo("2026년 12월 25일").performClick()
                waitForHide(scenario)
                scenario.sendWidget()
                // 쓰기 화면이 열린 뒤에야 키보드가 내려갔다는 신호가 온다. 검색 화면은 아직 사라지는 중이다.
                framesUntil { exists("2027년 1월 15일 (금)") }
                scenario.keyboardHeight(0)
            }
            waitUntil { hasEditor() && exists("2027년 1월 15일 (금)") && !exists("1개 찾음") }
            scenario.leaveTo("2027년 1월 15일")
            scenario.assertBackCloses()
        }
    }

    @Test
    fun `위젯을 눌렀지만 쓰던 글을 저장하지 못해 머물면 보던 검색도 남는다`() {
        app.addEntry("2026-12-25", "한강공원")
        for (wide in listOf(false, true)) inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            val text = "쓰던 글 $wide"
            if (wide) {
                compose.onNodeWithText("일기 쓰기", substring = true).performClick()
                waitUntil { hasEditor() }
                editor.performTextInput(text)
            } else {
                quick.performTextInput(text)
                waitForText("넓게 쓰기")
            }
            app.breakEntryWrites()
            scenario.pressWidget()
            waitForNotice(SAVE_FAILED)
            compose.waitForIdle()
            app.repairEntryWrites()
            click("저장")
            waitForHomeAt("2026년 12월 25일")
            waitUntil { !exists("넓게 쓰기") }
            assertEquals(1, app.entryRows().count { it.content == text && it.date == "2026-12-25" })
            scenario.backToResults("1개 찾음")
        }
    }

    // 9: 다음 날

    @Test
    fun `다음 날 돌아오면 오늘이 선택되고 뒤로 가면 닫히며 같은 날이면 결과로 간다`() {
        app.addEntry("2026-12-25", "한강공원")
        for (text in listOf("", "전날 쓰던 글")) inApp { scenario ->
            app.clock.set("2027-01-15T09:00")
            searchFor("공원")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            scenario.returnAt("2027-01-15T23:50")
            scenario.backToResults("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            waitForText("한강공원")
            if (text.isNotEmpty()) {
                quick.performTextInput(text)
                waitForText("넓게 쓰기")
            }
            scenario.returnAt("2027-01-16T08:00")
            waitForHomeAt("2027년 1월 16일")
            waitUntil { !exists("넓게 쓰기") }
            scenario.assertBackCloses()
        }
        assertEquals(listOf("한강공원", "전날 쓰던 글"), app.entryRows().map { it.content })
        assertTrue(app.entryRows().all { it.date == "2026-12-25" })
    }

    // 10: 잇달아 누르기

    @Test
    fun `달력 그림과 결과를 잇달아 누르면 먼저 누른 것만 된다`() {
        app.addEntry("2026-12-25", "한강공원")
        app.addEntry("2026-10-03", "공원 가을")
        val date: () -> Unit = { goTo("2026년 12월 25일").performClick() }
        val other: () -> Unit = { goTo("2026년 10월 3일").performClick() }
        val read: () -> Unit = { compose.onNodeWithText("공원 가을").performClick() }
        for (presses in listOf(listOf(date, date), listOf(date, other), listOf(date, read), listOf(read, date))) inApp { scenario ->
            searchFor("공원")
            waitForText("2개 찾음")
            // 키보드가 내려가기를 기다리는 동안 누른다. 바로 이동하면 두 번째는 사라진 화면을 누른 것이 된다.
            scenario.keyboardHeight(300)
            frameByFrame {
                for (press in presses) {
                    press()
                    nextFrame()
                }
                assertTrue("기다리지 않고 나갔다", hasEditor() && !homeShown() && !exists("수정"))
                scenario.keyboardHeight(0)
                repeat(5) { nextFrame() }
            }
            if (presses[0] === read) {
                waitForText("수정")
                waitUntil { !hasEditor() }
                scenario.pressBack()
                waitUntil { hasEditor() && !exists("수정") }
                waitForText("2개 찾음")
            } else {
                waitForHomeAt("2026년 12월 25일")
                assertFalse(exists("수정"))
                scenario.backToResults("2개 찾음")
            }
            scenario.pressBack()
            waitForHome()
            scenario.assertBackCloses()
        }
    }

    @Test
    fun `화면이 바뀌는 내내 달력 그림을 다시 눌러도 한 번만 이동한다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            val action = goTo("2026년 12월 25일").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            frameByFrame {
                repeat(40) {
                    compose.runOnUiThread { action() }
                    nextFrame()
                }
            }
            waitForHomeAt("2026년 12월 25일")
            scenario.backToResults("1개 찾음")
            // 되살린 화면이 반응한다.
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            scenario.backToResults("1개 찾음")
        }
    }

    @Test
    fun `달력 그림을 누르고 어느 순간에 뒤로 가도 앱이 닫히거나 빈 화면이 되지 않는다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            for (frames in listOf(0, 1, 2, 3, 4, 5, 6, 8, 12, 20, 35)) {
                waitForText("1개 찾음")
                frameByFrame {
                    goTo("2026년 12월 25일").performClick()
                    repeat(frames) { nextFrame() }
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                }
                compose.waitForIdle()
                assertFalse("$frames: 앱이 닫혔다", scenario.isClosing())
                // 이동이 끝나기 전이면 메인에 있고, 끝난 뒤면 결과로 돌아온다.
                waitUntil { hasEditor() != homeShown() }
                if (homeShown()) {
                    assertEquals("$frames", "2026년 12월 25일", selectedDay())
                    scenario.backToResults("1개 찾음")
                }
                assertEquals("공원", editor.text())
            }
        }
    }

    @Test
    fun `결과로 돌아오는 도중에 뒤로 가기를 또 눌러도 앱이 닫히지 않는다`() {
        app.addEntry("2026-12-25", "한강공원")
        for (frames in listOf(0, 1, 2, 3, 4, 5, 6, 8, 12, 20, 35)) inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            goTo("2026년 12월 25일").performClick()
            waitForHomeAt("2026년 12월 25일")
            frameByFrame {
                repeat(2) {
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    repeat(frames) { nextFrame() }
                }
            }
            compose.waitForIdle()
            assertFalse("$frames: 앱이 닫혔다", scenario.isClosing())
            waitUntil { hasEditor() != homeShown() }
            if (hasEditor()) {
                waitForText("1개 찾음")
                scenario.pressBack()
            }
            waitForHomeAt("2026년 12월 25일")
            scenario.assertBackCloses()
        }
    }

    // 11: 시스템이 앱을 끝냄

    @Test
    fun `이동한 메인에서 시스템이 앱을 끝냈다 되살려도 결과와 보던 자리로 돌아간다`() {
        addMany(60)
        var before = 0f
        fun back() = compose.runOnUiThread {
            val shown = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
            (shown as MainActivity).onBackPressedDispatcher.onBackPressed()
        }
        for (twice in listOf(false, true)) throughSystemKill(
            before = {
                searchFor("공원")
                before = scrollTo31().top.value
                goTo("2000년 2월 1일").performClick()
                waitForHomeAt("2000년 2월 1일")
            },
            again = if (twice) ({ homeShown() }) else null,
        ) {
            waitForHomeAt("2000년 2월 1일")
            compose.waitForIdle()
            back()
            waitUntil { hasEditor() && !homeShown() }
            assertEquals("공원", editor.text())
            waitForText("31번째 공원")
            compose.waitForIdle()
            assertEquals(before, compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot().top.value, 1f)
            editor.assertIsNotFocused()
            back()
            waitForHomeAt("2000년 2월 1일")
        }
    }

    // 13: 키보드

    @Test
    fun `키보드가 올라온 채 달력 그림을 누르면 다 내려간 뒤에 메인이 나온다`() {
        app.addEntry("2026-12-25", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            scenario.keyboardHeight(300)
            frameByFrame {
                goTo("2026년 12월 25일").performClick()
                waitForHide(scenario)
                repeat(5) { nextFrame() }
                assertFalse(homeShown())
                scenario.keyboardHeight(0)
                framesUntil { homeShown() }
            }
            waitForHomeAt("2026년 12월 25일")
            assertFalse(scenario.keyboardRequested())
            scenario.backToResults("1개 찾음")
        }
    }

    // 도구

    private fun type(query: String) {
        editor.performTextReplacement(query)
        compose.waitForIdle()
        passTime(SearchViewModel.SEARCH_IDLE_MILLIS)
    }

    private fun searchFor(query: String) {
        openSearch()
        type(query)
    }

    /** [date]의 결과에 있는 달력 그림. */
    private fun goTo(date: String) = compose.onNode(hasContentDescription("$date (", substring = true) and hasContentDescription(GO, substring = true))

    private fun part(text: String) =
        compose.onNode(hasText(text) and !keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true)

    private fun homeShown() = compose.onAllNodes(hasText("일기 쓰기", substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun selectedDay() = compose.onNode(expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNode()
        .config[SemanticsProperties.ContentDescription].single().substringBefore("일") + "일"

    /** 다른 화면이 다 사라진 메인에 [date]가 선택되어 있다. 달력이 줄었거나 다른 달을 보는 중이 아니어야 한다. */
    private fun waitForHomeAt(date: String) {
        waitForHome()
        waitUntil { hasDay(date) && selectedDay() == date }
        compose.waitForIdle()
        assertFalse(hasEditor())
    }

    /** 메인에서 뒤로 가면 "공원"이나 "한강"을 찾던 검색 화면이 그대로 나온다. */
    private fun ActivityScenario<MainActivity>.backToResults(count: String) {
        pressBack()
        waitUntil { hasEditor() && !homeShown() }
        compose.waitForIdle()
        assertTrue(editor.text() in listOf("공원", "한강"))
        if (count.isNotEmpty()) waitForText(count)
        editor.assertIsNotFocused()
        assertFalse(keyboardRequested())
        assertFalse(isClosing())
    }

    private fun ActivityScenario<MainActivity>.leaveTo(date: String) {
        pressBack()
        waitUntil { !exists("수정") }
        waitForHomeAt(date)
    }

    private fun ActivityScenario<MainActivity>.isClosing(): Boolean {
        var closing = state == Lifecycle.State.DESTROYED
        if (!closing) onActivity { closing = it.isFinishing }
        return closing
    }

    private fun ActivityScenario<MainActivity>.assertBackCloses() {
        compose.waitForIdle()
        assertFalse(isClosing())
        assertFalse(hasEditor())
        pressBack()
        assertTrue("앱이 닫히지 않는다", isClosing())
    }

    private fun ActivityScenario<MainActivity>.pressWidget() {
        pressHome()
        sendWidget()
        moveToState(Lifecycle.State.RESUMED)
    }

    private fun ActivityScenario<MainActivity>.sendWidget() =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(WriteWidget.WRITE_TODAY)) }

    /** 31번째 결과까지 내린 뒤 그 글이 놓인 자리. 키보드는 내려 둔다. */
    private fun scrollTo31() = run {
        waitForText("60개 찾음")
        editor.performImeAction()
        results.performScrollToIndex(30)
        waitForText("31번째 공원")
        compose.waitForIdle()
        compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot()
    }

    /** "1번째 공원"부터 2000년 1월 2일에서 시작해 하루에 하나씩. 나중 것이 위에 온다. */
    private fun addMany(count: Int) {
        for (i in 1..count) app.addEntry("${LocalDate.of(2000, 1, 1).plusDays(i.toLong())}", "${i}번째 공원")
    }
}
