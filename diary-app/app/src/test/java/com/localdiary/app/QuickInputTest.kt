package com.localdiary.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.MAX_ENTRY_LENGTH
import com.localdiary.app.data.Writing
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val EMPTY = "이 날 쓴 일기가 없어요."
private const val HINT = "여기에 바로 쓰기"
private const val SAVE_FAILED = "저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."
private const val DRAFT_FAILED = "쓰던 글을 임시로 저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."
private const val SEARCH_GUIDE = "찾고 싶은 글자를 입력하세요."
private val BAR = setOf("취소", "넓게 쓰기", "저장")

/** 메인 화면에서 바로 쓰기(R14). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class QuickInputTest : HomeScreenTest() {
    private val inList = hasAnyAncestor(hasScrollToIndexAction())
    private val quick get() = compose.onNode(hasSetTextAction() and inList)

    // 저장

    @Test
    fun `켰을 때, 날짜를 눌렀을 때, 다른 화면에서 돌아왔을 때 입력칸이 선택되지 않는다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp { scenario ->
            waitForText("오늘 일기")
            fun check(moment: String) {
                compose.waitForIdle()
                assertFalse("$moment: 키보드", scenario.keyboardRequested())
                quick.assertIsNotFocused()
                assertEquals(moment, "", quick.text())
            }
            check("켰을 때")
            clickDay("2027년 1월 8일")
            waitForText("1월 8일 (금)")
            check("날짜를 눌렀을 때")
            click("오늘")
            click("오늘 일기")
            waitForText("수정")
            scenario.pressBack()
            waitUntil { !exists("수정") }
            waitForHome()
            check("읽고 돌아왔을 때")
            writeEntry("쓰기 화면의 일기")
            check("쓰고 돌아왔을 때")
            scenario.hideAndShow()
            check("앱으로 돌아왔을 때")
        }
    }

    @Test
    fun `과거, 오늘, 미래 날짜에서 저장하면 선택한 날짜의 새 일기가 하나씩 생기고 입력칸이 빈다`() {
        app.addEntry("2027-01-15", "먼저 쓴 일기")
        inApp {
            for ((day, date) in listOf(3 to "2027-01-03", 15 to "2027-01-15", 28 to "2027-01-28")) {
                unfold()
                clickDay("2027년 1월 ${day}일")
                waitForText(if (day == 15) "먼저 쓴 일기" else EMPTY)
                type("${day}일에 쓴 글")
                click("저장")
                waitForEntry("${day}일에 쓴 글")
                waitForNotice("1월 ${day}일 일기로 저장했어요.")
                waitForText(if (day == 15) "오늘 일기 쓰기" else "1월 ${day}일 일기 쓰기")
                assertEquals("", quick.text())
                day("2027년 1월 ${day}일").assertIsSelected()
                assertEquals("${day}일에 쓴 글" to date, app.entryRows().last().let { it.content to it.date })
                assertEquals(emptyList<String>(), app.draftTexts())
            }
            assertEquals(4, app.entryRows().size)
        }
    }

    @Test
    fun `올해가 아닌 날짜에 저장하면 안내에 연도까지 적는다`() = inApp {
        previousMonth("2026년 12월")
        clickDay("2026년 12월 25일")
        waitForText("2026년 12월 25일 (금)")
        type("지난해 글")
        click("저장")
        waitForNotice("2026년 12월 25일 일기로 저장했어요.")
        assertEquals("2026-12-25", app.entryRows().single().date)
    }

    @Test
    fun `엔터는 줄바꿈이고 여러 줄과 빈 줄이 그대로 저장된다`() = inApp {
        type("첫 줄")
        // 한 줄 입력칸이면 엔터가 줄을 바꾸지 않고 입력을 끝낸다.
        quick.performTextInput("\n")
        quick.performTextInput("\n  셋째 줄 \"😀\"\n\n")
        assertEquals("첫 줄\n\n  셋째 줄 \"😀\"\n\n", quick.text())
        click("저장")
        waitForEntry("첫 줄\n\n  셋째 줄 \"😀\"\n\n")
        assertEquals("첫 줄\n\n  셋째 줄 \"😀\"\n\n", app.entryRows().single().content)
    }

    @Test
    fun `저장을 두 번 누르거나 저장과 다른 날짜를 잇달아 눌러도 일기는 하나다`() {
        app.addEntry("2027-01-14", "지난 일기")
        for (second in listOf("저장", "날짜", "뒤로 가기")) inApp { scenario ->
            type("$second 전에 쓴 글")
            val gate = holdSaves()
            compose.onNodeWithText("저장").performClick()
            when (second) {
                "저장" -> compose.onNodeWithText("저장").performClick()
                "날짜" -> day("2027년 1월 14일").performClick()
                else -> scenario.pressBack()
            }
            // 저장하는 동안에는 글을 받지 않는다.
            quick.performTextInput("늦은 글자")
            assertEquals("$second 전에 쓴 글", quick.text())
            gate.letGo()
            waitUntil { !hasBar() }
            if (second == "날짜") waitForText("지난 일기")
            assertEquals(second, 1, app.entryRows().count { it.content == "$second 전에 쓴 글" && it.date == "2027-01-15" })
            assertEquals("", quick.text())
            assertEquals(emptyList<String>(), app.draftTexts())
        }
        assertEquals(4, app.entryRows().size)
    }

    // 다른 것을 누르면 먼저 저장하기

    @Test
    fun `글이 있을 때 다른 것을 누르면 쓰던 날짜의 일기 하나로 저장된 뒤 그 일이 된다`() {
        app.addEntry("2027-01-08", "지난 일기")
        for ((name, leave) in leaves) inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitForText("지난 일기")
            type("$name 전에 쓴 글")
            leave.act(scenario)
            leave.waitForResult()
            waitForNotice("1월 8일 일기로 저장했어요.")
            val rows = app.entryRows().filter { it.content == "$name 전에 쓴 글" }
            assertEquals(name, listOf("2027-01-08"), rows.map { it.date })
            assertEquals(name, emptyList<String>(), app.draftTexts())
            // 검색 화면은 열리면 바로 입력할 수 있게 키보드를 다시 올린다.
            assertEquals(name, name == "검색", scenario.keyboardRequested())
            if (leave.staysHome) {
                waitUntil { !hasBar() }
                assertEquals(name, "", quick.text())
                quick.assertIsNotFocused()
            } else {
                scenario.pressBack()
                waitUntil { !elsewhere() && !hasBar() }
                waitForEntry("$name 전에 쓴 글")
                assertEquals("", quick.text())
            }
        }
        assertEquals(1 + leaves.size, app.entryRows().size)
    }

    @Test
    fun `저장하는 사이에 날짜를 잇달아 누르면 마지막에 누른 날짜가 선택된다`() = inApp {
        waitForText(EMPTY)
        type("쓰던 글")
        val gate = holdSaves()
        for (date in listOf(12, 11, 13)) day("2027년 1월 ${date}일").performClick()
        gate.letGo()
        waitForText("1월 13일 일기 쓰기")
        compose.waitForIdle()
        assertTrue(selectedDay().startsWith("2027년 1월 13일"))
        compose.onNodeWithText("1월 13일 (수)").assertIsDisplayed()
        assertEquals(listOf("2027-01-15"), app.entryRows().map { it.date })
    }

    @Test
    fun `저장하지 못하면 누른 일을 하지 않고 글과 날짜와 키보드를 그대로 둔 채 알린다`() {
        app.addEntry("2027-01-08", "지난 일기")
        for ((name, leave) in leaves + ("저장" to Leave({ click("저장") }, { }))) {
            app.breakEntryWrites()
            inApp { scenario ->
                clickDay("2027년 1월 8일")
                waitForText("지난 일기")
                type("$name 저장되지 않은 글")
                scenario.keyboardHeight(300)
                leave.act(scenario)
                waitForNotice(SAVE_FAILED)
                compose.waitForIdle()
                assertFalse(name, elsewhere())
                assertEquals(name, "$name 저장되지 않은 글", quick.text())
                day("2027년 1월 8일").assertIsSelected()
                compose.onNodeWithText("1월 8일 (금)").assertIsDisplayed()
                quick.assertIsFocused()
                assertTrue(name, scenario.keyboardRequested())
                assertEquals(1, app.entryRows().count { it.date == "2027-01-08" && it.content == "지난 일기" })

                // 이어서 쓰고 저장할 수 있다.
                app.repairEntryWrites()
                quick.performTextInput(" 더")
                click("저장")
                scenario.keyboardHeight(0)
                waitForEntry("$name 저장되지 않은 글 더")
                assertEquals("2027-01-08", app.entryRows().last().date)
                assertEquals(emptyList<String>(), app.draftTexts())
                // 다음 차례에 같은 화면에서 시작하도록 치운다.
                app.database.openHelper.writableDatabase.execSQL("DELETE FROM entries WHERE content <> '지난 일기'")
            }
        }
    }

    @Test
    fun `글이 있어도 선택한 날짜가 그대로면 저장하지 않고 입력칸에 남는다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp { scenario ->
            waitForText("오늘 일기")
            type("쓰던 글")
            fun check(moment: String) {
                compose.waitForIdle()
                waitUntil { hasQuick() }
                assertEquals(moment, "쓰던 글", quick.text())
                compose.onNodeWithText("1월 15일 (금) · 오늘").assertExists()
                assertEquals(moment, BAR, bar())
                assertEquals(moment, 1, app.entryRows().size)
            }
            nextMonth("2027년 2월")
            check("달을 넘김")
            previousMonth("2027년 1월")
            day("2027년 1월 15일").performClick()
            check("이미 선택된 날짜를 누름")
            previousMonth("2026년 12월")
            click("오늘")
            waitForText("2027년 1월")
            check("같은 날짜에서 오늘을 누름")
            click("2027년 1월")
            waitForText("닫기")
            compose.onNode(hasContentDescription("2027년 3월") and keyIsDefined(SemanticsProperties.Selected)).performClick()
            waitForText("2027년 3월")
            assertSettled()
            assertTrue("고른 달이 펼쳐진다", hasDay("2027년 3월 1일") && hasDay("2027년 3월 31일"))
            check("연·월 창에서 달을 고름")
            scenario.recreate()
            check("화면이 다시 만들어짐")
            scenario.hideAndShow()
            check("같은 날 돌아옴")
            app.clock.set("2027-01-15T23:59")
            quick.performTextInput(" 끝")
            click("저장")
            waitForEntry("쓰던 글 끝")
            assertEquals(listOf("2027-01-15", "2027-01-15"), app.entryRows().map { it.date })
        }
    }

    @Test
    fun `보이지 않는 표시뿐인 글은 빈 글과 같아서 저장할 수 없고 나가면 사라진다`() {
        // 저장이나 묻는 창을 거치면 여기서 걸린다.
        app.breakEntryWrites()
        for (text in listOf("\uFEFF", "\uFFFE\uFEFF \n")) for (leave in listOf("뒤로 가기", "취소", "다른 날짜")) inApp { scenario ->
            // 빈칸이 섞였으면 `[취소]`는 빈칸만 쓴 글처럼 먼저 묻는다.
            val asks = leave == "취소" && text.length > 1
            type(text)
            compose.onNodeWithText("저장").assertIsNotEnabled()
            letDraftRun()
            when (leave) {
                "뒤로 가기" -> scenario.pressBack()
                "취소" -> { click("취소"); if (asks) click("버리기") }
                else -> { unfold(); day("2027년 1월 8일").performClick() }
            }
            waitUntil { !hasBar() }
            assertEquals(leave, "", quick.text())
            assertEquals(leave, emptyList<String>(), app.draftTexts())
            assertEquals(leave, emptyList<Any>(), app.entryRows())
        }
    }

    @Test
    fun `빈칸과 줄바꿈뿐인 글은 어느 길로도 저장되지 않고 하려던 일은 바로 된다`() {
        app.addEntry("2027-01-08", "지난 일기")
        // 저장할 것이 없으므로 저장 공간이 없어도 막히지 않는다.
        app.breakEntryWrites()
        for ((name, leave) in leaves - "뒤로 가기") inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitForText("지난 일기")
            type("  \n\n ")
            compose.onNodeWithText("저장").assertIsNotEnabled()
            letDraftRun()
            leave.act(scenario)
            leave.waitForResult()
            if (!leave.staysHome) scenario.pressBack()
            waitUntil { hasQuick() && !hasBar() && !elsewhere() }
            assertEquals(name, "", quick.text())
            assertEquals(name, emptyList<String>(), app.draftTexts())
            assertEquals(name, listOf("지난 일기"), app.entryRows().map { it.content })
        }
        inApp { scenario ->
            type(" \n")
            scenario.pressBack()
            waitUntil { !hasBar() }
            assertEquals("뒤로 가기", "", quick.text())
            type("\n ")
            scenario.returnAt("2027-01-16T07:00")
            waitForText("1월 16일 (토) · 오늘")
            waitUntil { !hasBar() }
            assertEquals("다음 날", "", quick.text())
            assertEquals(1, app.entryRows().size)
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    // 날짜가 바뀔 때와 앱이 끝날 때

    @Test
    fun `글을 남긴 채 다음 날 돌아오면 쓰던 날짜의 일기가 되고 오늘이 선택된다`() {
        for ((day, title) in listOf(15 to "1월 15일", 16 to "1월 16일", 8 to "1월 8일")) {
            app.clock.set("2027-01-15T22:00")
            inApp { scenario ->
                clickDay("2027년 1월 ${day}일")
                waitUntil { exists("$title 일기 쓰기") || day == 15 }
                type("${day}일에 쓰던 글")
                scenario.returnAt("2027-01-16T07:00")
                waitForNotice("$title 일기로 저장했어요.")
                waitForText("1월 16일 (토) · 오늘")
                waitUntil { !hasBar() }
                day("2027년 1월 16일").assertIsSelected()
                assertEquals("", quick.text())
                assertEquals("2027-01-%02d".format(day), app.entryRows().single { it.content == "${day}일에 쓰던 글" }.date)
                assertEquals(emptyList<String>(), app.draftTexts())
            }
        }
    }

    @Test
    fun `다음 날 돌아왔을 때 저장하지 못하면 날짜와 글을 그대로 둔다`() = inApp { scenario ->
        type("전날 쓰던 글")
        app.breakEntryWrites()
        scenario.returnAt("2027-01-16T07:00")
        waitForNotice(SAVE_FAILED)
        waitForText("1월 15일 (금)")
        day("2027년 1월 15일").assertIsSelected()
        assertEquals("전날 쓰던 글", quick.text())
        app.repairEntryWrites()
        click("오늘")
        waitForText("1월 16일 (토) · 오늘")
        assertEquals(listOf("2027-01-15"), app.entryRows().map { it.date })
    }

    @Test
    fun `보고 있는 중에 자정이 지나도 글의 날짜는 바뀌지 않는다`() {
        app.clock.set("2027-01-15T23:59:30")
        inApp {
            type("자정을 넘긴 글")
            app.clock.set("2027-01-16T00:00:01")
            compose.mainClock.advanceTimeBy(31_000)
            waitForText("1월 15일 (금)")
            quick.performTextInput(" 끝")
            click("저장")
            waitForEntry("자정을 넘긴 글 끝")
            assertEquals("2027-01-15", app.entryRows().single().date)
            day("2027년 1월 15일").assertIsSelected()
        }
    }

    @Test
    fun `글이 있는 채 앱이 완전히 닫히면 다음에 켤 때 쓰던 날짜의 일기 하나가 된다`() {
        inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitForText("1월 8일 (금)")
            type("쓰다 만 글")
            scenario.pressHome()
            assertEquals(listOf("쓰다 만 글"), app.draftTexts())
            assertEquals(emptyList<Any>(), app.entryRows())
        }
        app.clock.set("2027-01-20T09:00")
        repeat(2) { launch ->
            inApp {
                if (launch == 0) waitForNotice("쓰다 만 일기를 저장했어요.")
                waitForText("1월 20일 (수) · 오늘")
                assertEquals(listOf("쓰다 만 글" to "2027-01-08"), app.entryRows().map { it.content to it.date })
                assertEquals(emptyList<String>(), app.draftTexts())
                waitForText(EMPTY)
                assertEquals("", quick.text())
            }
        }
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 10만 자가 입력칸에 그대로이고 상태에는 본문이 없다`() {
        val long = "가나다라마\n".repeat(MAX_ENTRY_LENGTH / 6)
        throughSystemKill(
            before = {
                clickDay("2027년 1월 8일")
                waitForText("1월 8일 (금)")
                type(long)
            },
        ) { state ->
            assertTrue("상태 크기 ${state.size}", state.size < 20_000)
            waitUntil { hasQuick() && quick.text().isNotEmpty() }
            assertEquals(long, quick.text())
            assertEquals(BAR, bar())
            assertEquals("아직 일기로 저장하지 않는다", emptyList<Any>(), app.entryRows())
            quick.performTextInput("끝")
            click("저장")
            waitUntil { !hasBar() }
            assertEquals(listOf(long + "끝" to "2027-01-08"), app.entryRows().map { it.content to it.date })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `시스템이 앱을 끝낸 뒤 다음 날 돌아오면 쓰던 날짜의 일기가 되고 오늘이 선택된다`() = throughSystemKill(
        before = { type("전날 쓰던 글") },
        away = { app.clock.set("2027-01-16T07:00") },
    ) {
        waitForText("1월 16일 (토) · 오늘")
        waitForNotice("1월 15일 일기로 저장했어요.")
        assertEquals(listOf("전날 쓰던 글" to "2027-01-15"), app.entryRows().map { it.content to it.date })
        assertEquals("", quick.text())
    }

    @Test
    fun `저장하거나 버리는 사이에 시스템이 앱을 끝내면 끝난 글이 입력칸에 되살아나지 않는다`() {
        for (way in listOf("저장", "버리기")) {
            lateinit var gate: CompletableDeferred<Unit>
            throughSystemKill(
                before = {
                    type("$way 누른 글")
                    letDraftRun()
                    if (way == "버리기") click("취소")
                    waitForText(way)
                    gate = holdSaves()
                    compose.onNodeWithText(way).performClick()
                },
                away = { gate.letGo() },
            ) {
                waitUntil { hasQuick() }
                compose.waitForIdle()
                assertEquals("", quick.text())
                assertFalse(hasBar())
                assertEquals(if (way == "저장") 1 else 0, app.entryRows().count { it.content == "$way 누른 글" })
                assertEquals(emptyList<String>(), app.draftTexts())
            }
        }
    }

    @Test
    fun `되살린 글을 읽지 못하면 알리고 그 글은 다음에 켤 때 일기가 된다`() {
        throughSystemKill(before = { type("쓰던 글") }, away = { app.breakReads("entries") }) {
            waitForNotice("일기를 불러오지 못했어요.")
            assertEquals(listOf("쓰던 글"), app.draftTexts())
            app.repairReads("entries")
        }
        inApp { waitForText("쓰던 글") }
        assertEquals(listOf("쓰던 글"), app.entryRows().map { it.content })
    }

    // 넓게 쓰기

    @Test
    fun `넓게 쓰면 같은 글과 날짜로 이어지고 저장하면 하나, 버리면 남지 않는다`() {
        for (way in listOf("저장", "뒤로 가기", "버리기")) inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitForText("1월 8일 (금)")
            type("$way 전에 쓴 글")
            click("넓게 쓰기")
            waitUntil { hasEditor() }
            assertEquals("$way 전에 쓴 글", editor.text())
            editor.assertIsFocused()
            waitForText("2027년 1월 8일 (금)")
            waitUntil { !hasQuick() }
            assertFalse(hasSavedNotice())
            assertEquals(0, app.entryRows().count { it.content.startsWith(way) })
            editor.performTextInput(" 이어서")
            when (way) {
                "저장" -> click("저장")
                "뒤로 가기" -> scenario.pressBack()
                else -> { click("취소"); click("버리기") }
            }
            waitForHome()
            waitUntil { hasQuick() && !hasBar() }
            assertEquals("", quick.text())
            quick.assertIsNotFocused()
            day("2027년 1월 8일").assertIsSelected()
            val rows = app.entryRows().filter { it.content == "$way 전에 쓴 글 이어서" }
            assertEquals(way, if (way == "버리기") emptyList() else listOf("2027-01-08"), rows.map { it.date })
            assertEquals(emptyList<String>(), app.draftTexts())
            // 돌아온 뒤에도 바로 쓸 수 있다.
            type("$way 뒤에 쓴 글")
            click("저장")
            waitForEntry("$way 뒤에 쓴 글")
        }
        assertEquals(5, app.entryRows().size)
    }

    @Test
    fun `글 없이 넓게 쓰기를 누르면 그 날짜의 빈 쓰기 화면이 열린다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        waitForText("1월 8일 (금)")
        quick.performClick()
        click("넓게 쓰기")
        waitUntil { hasEditor() }
        assertEquals("", editor.text())
        waitForText("2027년 1월 8일 (금)")
        scenario.pressBack()
        waitForHome()
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `임시 글을 저장하지 못하면 넓게 쓰기로 넘어가지 않고 글을 그대로 둔다`() = inApp {
        app.breakDraftWrites()
        type("넘기지 못한 글")
        click("넓게 쓰기")
        waitForNotice(DRAFT_FAILED)
        compose.waitForIdle()
        assertFalse(hasEditor())
        assertEquals("넘기지 못한 글", quick.text())
        quick.performTextInput(" 더")
        app.repairDraftWrites()
        click("넓게 쓰기")
        waitUntil { hasEditor() }
        assertEquals("넘기지 못한 글 더", editor.text())
    }

    @Test
    fun `넘어가는 순간에 화면이 다시 만들어지거나 앱이 끝나도 글은 하나로 남는다`() {
        for (moment in listOf("넘기는 중", "넘긴 직후")) {
            inApp { scenario ->
                type("$moment 다시 만들어짐")
                compose.mainClock.autoAdvance = false
                val gate = holdSaves()
                compose.onNodeWithText("넓게 쓰기").performClick()
                if (moment == "넘긴 직후") gate.letGo()
                scenario.recreate()
                gate.letGo()
                compose.mainClock.autoAdvance = true
                waitUntil { hasEditor() }
                assertEquals("$moment 다시 만들어짐", editor.text())
                click("저장")
                waitForHome()
                waitForEntry("$moment 다시 만들어짐")
                assertEquals("", quick.text())
            }
            lateinit var gate: CompletableDeferred<Unit>
            throughSystemKill(
                before = {
                    type("$moment 앱이 끝남")
                    compose.mainClock.autoAdvance = false
                    gate = holdSaves()
                    compose.onNodeWithText("넓게 쓰기").performClick()
                    if (moment == "넘긴 직후") gate.letGo()
                },
                away = { gate.letGo(); compose.mainClock.autoAdvance = true },
            ) {
                // 넘어가기 전이면 입력칸에, 넘어간 뒤면 쓰기 화면에 되살아난다.
                waitUntil { hasEditor() || (hasQuick() && quick.text().isNotEmpty()) }
                assertEquals("$moment 앱이 끝남", if (hasEditor()) editor.text() else quick.text())
                assertFalse(app.entryRows().any { it.content == "$moment 앱이 끝남" })
                click("저장")
                waitUntil { app.entryRows().any { it.content == "$moment 앱이 끝남" } }
            }
        }
        assertEquals(4, app.entryRows().size)
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `넓게 쓰기에 이어 다른 것을 눌러도 넘긴 글의 쓰기 화면이 열린다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-14", "어제 일기")
        for (second in listOf("일기", "다른 날짜", "저장", "넓게 쓰기")) inApp {
            waitForText("오늘 일기")
            type("$second 전에 쓴 글")
            compose.waitForIdle()
            compose.mainClock.autoAdvance = false
            val gate = holdSaves()
            compose.onNodeWithText("넓게 쓰기").performClick()
            when (second) {
                "일기" -> compose.onNodeWithText("오늘 일기").performClick()
                "다른 날짜" -> day("2027년 1월 14일").performClick()
                else -> compose.onNodeWithText(second).performClick()
            }
            gate.letGo()
            compose.mainClock.autoAdvance = true
            waitUntil { hasEditor() && !hasQuick() }
            assertEquals("$second 전에 쓴 글", editor.text())
            waitForText("2027년 1월 15일 (금)")
            click("저장")
            waitForHome()
            assertEquals(listOf("2027-01-15"), app.entryRows().filter { it.content == "$second 전에 쓴 글" }.map { it.date })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `쓰기 화면이 열리는 동안 친 글자가 메인의 입력칸에 새 글로 남지 않는다`() = inApp { scenario ->
        type("넓게 쓸 글")
        frameByFrame {
            compose.onNodeWithText("넓게 쓰기").performClick()
            repeat(30) {
                nextFrame()
                // 쓰기 화면의 입력칸이 선택되기 전까지 키보드는 메인의 입력칸에 글자를 보낸다.
                if (hasQuick()) quick.performTextInput("새는 글자")
            }
        }
        waitUntil { hasEditor() && !hasQuick() }
        assertEquals("넓게 쓸 글", editor.text())
        scenario.pressBack()
        waitForHome()
        waitForEntry("넓게 쓸 글")
        assertEquals("", quick.text())
        assertEquals(listOf("넓게 쓸 글"), app.entryRows().map { it.content })
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    // 취소

    @Test
    fun `취소하면 묻고 버리면 아무것도 남지 않으며 계속 쓰기를 누르면 글이 그대로다`() = inApp { scenario ->
        type("버릴 글")
        letDraftRun()
        assertEquals(listOf("버릴 글"), app.draftTexts())
        click("취소")
        waitForText("쓰던 내용을 버릴까요?")
        click("계속 쓰기")
        waitUntil { !exists("쓰던 내용을 버릴까요?") }
        assertEquals("버릴 글", quick.text())

        click("취소")
        click("버리기")
        waitUntil { !hasBar() }
        assertEquals("", quick.text())
        assertFalse(scenario.keyboardRequested())
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
        assertFalse(hasSavedNotice())

        quick.performClick()
        click("취소")
        waitUntil { !hasBar() }
        assertFalse("쓴 것이 없으면 묻지 않는다", exists("버리기"))
    }

    @Test
    fun `버릴지 묻는 창이 열린 채 다음 날 돌아오면 저장하고 창을 닫는다`() = inApp { scenario ->
        type("전날 쓰던 글")
        click("취소")
        waitForText("버리기")
        scenario.returnAt("2027-01-16T07:00")
        waitForText("1월 16일 (토) · 오늘")
        waitUntil { !exists("버리기") }
        assertEquals(listOf("전날 쓰던 글" to "2027-01-15"), app.entryRows().map { it.content to it.date })
    }

    // 버튼과 키보드

    @Test
    fun `입력 중이거나 글이 있으면 버튼 줄만, 아니면 쓰기 버튼만 보인다`() = inApp { scenario ->
        waitForText(EMPTY)
        assertTrue(hasWriteButton() && !hasBar())
        quick.performClick()
        waitUntil { hasBar() }
        assertFalse(hasWriteButton())
        compose.onNodeWithText("저장").assertIsNotEnabled()
        scenario.keyboardHeight(300)
        compose.waitForIdle()

        // 글이 없는 채 키보드가 내려가면 다 내려간 뒤에 쓰기 버튼이 돌아온다.
        for (height in listOf(200, 1)) {
            scenario.keyboardHeight(height)
            compose.waitForIdle()
            assertTrue(hasBar() && !hasWriteButton())
        }
        scenario.keyboardHeight(0)
        waitUntil { hasWriteButton() }
        assertFalse(hasBar())
        quick.assertIsNotFocused()

        // 글이 있으면 키보드가 내려가도 버튼 줄이 그대로다.
        type("글")
        scenario.keyboardHeight(300)
        compose.waitForIdle()
        scenario.keyboardHeight(0)
        compose.waitForIdle()
        assertEquals(BAR, bar())
        assertFalse(hasWriteButton())
        compose.onNodeWithText("저장").assertIsEnabled()
        assertTrue(compose.onNodeWithText("저장").getBoundsInRoot().bottom.value > 740)
    }

    @Test
    fun `저장을 누르면 키보드가 내려가고 선택이 풀리며 다 내려간 뒤에 쓰기 버튼과 안내가 나온다`() = inApp { scenario ->
        waitForText(EMPTY)
        type("저장할 글")
        scenario.keyboardHeight(300)
        assertTrue(scenario.keyboardRequested())
        quick.assertIsFocused()
        frameByFrame {
            compose.onNodeWithText("저장").performClick()
            waitForHide(scenario)
            for (height in listOf(300, 150, 1)) {
                scenario.keyboardHeight(height)
                repeat(3) { nextFrame() }
                assertTrue("$height", hasBar() && !hasWriteButton())
                assertFalse(exists("1월 15일 일기로 저장했어요."))
                // 기다리는 동안 눌러도 키보드가 다시 올라오지 않는다.
                val field = compose.onNode(keyIsDefined(SemanticsProperties.EditableText) and inList)
                assertFalse(field.isFocused())
                field.performTouchInput { click() }
                assertFalse(field.isFocused())
                assertFalse(scenario.keyboardRequested())
            }
            scenario.keyboardHeight(0)
            repeat(4) { nextFrame() }
            assertTrue(!hasBar() && hasWriteButton())
        }
        waitForNotice("1월 15일 일기로 저장했어요.")
        quick.assertIsNotFocused()
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `키보드가 내려갔다는 신호가 오지 않거나 앱이 가려져도 입력이 끝난다`() {
        for (hidden in listOf(false, true)) inApp { scenario ->
            type("글 $hidden")
            scenario.keyboardHeight(300)
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("저장").performClick()
            waitForHide(scenario)
            if (hidden) scenario.hideAndShow() else compose.mainClock.advanceTimeBy(500)
            compose.mainClock.autoAdvance = true
            waitUntil { hasWriteButton() && !hasBar() }
            scenario.keyboardHeight(0)
            type("이어서 쓴 글 $hidden")
            assertEquals("이어서 쓴 글 $hidden", quick.text())
            click("저장")
            waitForEntry("이어서 쓴 글 $hidden")
        }
    }

    @Test
    fun `일기를 누르면 키보드가 다 내려간 뒤에 읽기 화면이 열린다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        for (text in listOf("쓰던 글", "")) inApp { scenario ->
            waitForText("오늘 일기")
            quick.performClick()
            if (text.isNotEmpty()) quick.performTextInput(text)
            scenario.keyboardHeight(300)
            frameByFrame {
                compose.onNodeWithText("오늘 일기").performClick()
                waitForHide(scenario)
                repeat(5) {
                    nextFrame()
                    assertFalse(exists("수정"))
                }
                scenario.keyboardHeight(0)
                var frames = 0
                while (!exists("수정")) {
                    assertTrue("읽기 화면이 열리지 않는다", frames++ < 50)
                    nextFrame()
                }
            }
            assertEquals(1, app.entryRows().count { it.content == "오늘 일기" })
        }
        assertEquals(listOf("오늘 일기", "쓰던 글"), app.entryRows().map { it.content })
    }

    @Test
    fun `키보드가 내려가기를 기다리는 동안 화면이 다시 만들어져도 누른 일이 된다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        inApp { scenario ->
            waitForText("오늘 일기")
            type("쓰던 글")
            scenario.keyboardHeight(300)
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("오늘 일기").performClick()
            waitForHide(scenario)
            scenario.recreate()
            compose.mainClock.autoAdvance = true
            waitForText("수정")
            assertEquals(listOf("오늘 일기", "쓰던 글"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `10만 자를 넘기는 입력은 전체를 받지 않고 알린다`() = inApp {
        type("기존 글")
        quick.performTextInput("가".repeat(MAX_ENTRY_LENGTH))
        waitForNotice("일기 하나는 10만 자까지 쓸 수 있어요. 방금 넣은 글은 들어가지 않았어요.")
        assertEquals("기존 글", quick.text())
    }

    @Test
    fun `임시 저장이 실패하면 한 번 알리고 입력이 없어도 다시 시도해 저장한다`() {
        for (place in listOf("입력칸", "쓰기 화면")) inApp {
            app.breakDraftWrites()
            if (place == "입력칸") type("$place 글") else { openNewEntry(); editor.performTextInput("$place 글") }
            letDraftRun()
            waitForNotice(DRAFT_FAILED)
            compose.mainClock.advanceTimeBy(20_000)
            waitUntil { !hasNotice(DRAFT_FAILED) }
            repeat(3) { passRetry() }
            compose.waitForIdle()
            assertFalse(place, hasNotice(DRAFT_FAILED))
            assertEquals(emptyList<String>(), app.draftTexts())

            app.repairDraftWrites()
            passRetry()
            assertEquals(listOf("$place 글"), app.draftTexts())
            click("저장")
            waitForEntry("$place 글")
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    // 자리

    @Test
    fun `누르면 달력이 선택한 날짜의 한 주로 줄고 보던 달도 돌아온다`() = inApp {
        clickDay("2027년 1월 20일")
        waitForText("1월 20일 (수)")
        nextMonth("2027년 2월")
        quick.performClick()
        waitForText("2027년 1월")
        assertFolded("2027년 1월 20일", others = "2027년 1월 8일")
        val field = quick.getBoundsInRoot()
        assertTrue(compose.onNodeWithText("1월 20일 (수)").getBoundsInRoot().bottom <= field.top)
        assertTrue(field.bottom <= compose.onNodeWithText(EMPTY).getBoundsInRoot().top)
    }

    @Test
    fun `8줄까지 늘어나고 더 길어도 키보드 위에 한 주, 날짜, 커서, 버튼 줄이 모두 보인다`() = inApp { scenario ->
        val line = { quick.layout().let { it.getLineBottom(0) - it.getLineTop(0) } }
        type("1")
        scenario.keyboardHeight(300)
        compose.waitForIdle()
        val one = quick.height()
        quick.performTextInput("\n2\n3")
        compose.waitForIdle()
        assertEquals(one + line() * 2, quick.height(), 1f)
        quick.performTextInput((4..30).joinToString("") { "\n$it" })
        compose.waitForIdle()
        assertEquals(one + line() * 7, quick.height(), 1f)

        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        val title = compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed().getBoundsInRoot()
        val bar = compose.onNodeWithText("저장").assertIsDisplayed().getBoundsInRoot()
        val field = quick.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$title $field $bar", title.bottom <= field.top && field.bottom <= bar.top)
        assertTrue("$bar", bar.bottom.value in 440f..500f)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp", fontScale = 2f)
    fun `글자가 가장 크고 화면이 낮아도 커서가 있는 줄과 버튼 줄이 키보드에 가려지지 않는다`() = inApp { scenario ->
        waitUntil { hasQuick() }
        quick.performClick()
        scenario.keyboardHeight(280)
        quick.performTextInput((1..20).joinToString("\n"))
        compose.waitForIdle()
        val field = quick.getUnclippedBoundsInRoot()
        val buttons = BAR.map { compose.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertTrue("$field $buttons", buttons.all { field.bottom <= it.top && it.bottom.value <= 360 })
        assertTrue("$buttons", buttons.all { it.left.value >= 0 && it.right.value <= 360 })
        val twoLines = quick.layout().let { it.getLineBottom(1) }
        assertTrue("두 줄은 보인다 $field", quick.height() >= twoLines)
        assertTrue(compose.onNodeWithText("1월 15일 (금) · 오늘").getUnclippedBoundsInRoot().bottom <= field.top)
    }

    @Test
    @Config(qualifiers = HALF_SCREEN)
    fun `나눠 쓰는 화면에서 키보드가 올라와 두 줄도 안 보일 때만 달력을 숨긴다`() = inApp { scenario ->
        waitUntil { hasQuick() }
        quick.performTouchInput { down(Offset(20f, centerY)); up() }
        waitUntil { hasBar() }
        compose.waitForIdle()
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        fun isShown(node: SemanticsNodeInteraction) = runCatching { node.assertIsDisplayed() }.isSuccess
        quick.performTextInput("1\n2")
        scenario.keyboardHeight(55)
        compose.waitForIdle()
        assertTrue("한 주가 들어간다", isShown(day("2027년 1월 15일")))
        assertTrue("두 줄이 들어간다", quick.height() >= quick.layout().getLineBottom(1))
        assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        // 한 주의 일부만 들어갈 때와 전혀 들어가지 않을 때. 잘린 달력을 남기지 않는다.
        for (height in listOf(95, 130)) {
            scenario.keyboardHeight(height)
            compose.waitForIdle()
            assertFalse("$height: 날짜", isShown(day("2027년 1월 15일")))
            assertFalse("$height: 요일", isShown(compose.onNodeWithText("월")))
        }
        quick.performTextInput("\n3\n4")
        compose.waitForIdle()
        compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
        val field = quick.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("$field", field.bottom <= compose.onNodeWithText("저장").getUnclippedBoundsInRoot().top)
        assertTrue(quick.height() >= quick.layout().getLineBottom(1))
        scenario.keyboardHeight(0)
        compose.waitForIdle()
        day("2027년 1월 15일").assertIsDisplayed()
    }

    @Test
    fun `글이 있어도 목록을 밀어 일기를 볼 수 있고 입력칸이 밀려나도 글이 그대로다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp { scenario ->
            waitForText("일기 1번")
            type("쓰던 글")
            scenario.keyboardHeight(300)
            compose.waitForIdle()
            scenario.keyboardHeight(0)
            repeat(12) { pushUp() }
            val last = compose.onNodeWithText("일기 20번").assertIsDisplayed().getBoundsInRoot()
            assertTrue(last.bottom <= compose.onNodeWithText("저장").getBoundsInRoot().top)
            assertEquals(BAR, bar())
            click("저장")
            val saved = runCatching { waitUntil { app.entryRows().size == 21 } }.isSuccess
            if (!saved) {
                val shown = compose.onAllNodesWithText("쓰던 글").fetchSemanticsNodes().size
                fail("일기 ${app.entryRows().size}개, '쓰던 글' ${shown}곳, 버튼 ${bar()}, 저장 실패 ${hasNotice(SAVE_FAILED)}")
            }
            assertEquals("쓰던 글", app.entryRows().last().content)
        }
    }

    // 옆으로 밀기

    @Test
    fun `글이 있을 때 밀면 저장을 기다리는 동안에도 이어서 움직이고 끝나면 그 자리에서 날짜가 바뀐다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-16", "내일 일기")
        // 저장이 움직이는 도중에 끝날 때와 다 움직인 뒤에 끝날 때.
        for (frames in listOf(3, 60)) inApp {
            waitForText("오늘 일기")
            type("쓰던 글 $frames")
            val gate = holdSaves()
            frameByFrame {
                compose.onNodeWithText("오늘 일기").performTouchInput { swipeBy(-200f) }
                var left = 384f
                fun step() {
                    compose.mainClock.advanceTimeByFrame()
                    val now = compose.onNodeWithText("내일 일기").getUnclippedBoundsInRoot().left.value
                    assertTrue("되돌아가거나 건너뛴다: $left -> $now", now <= left + 0.5f && left - now < 300f)
                    left = now
                }
                repeat(frames) {
                    step()
                    assertEquals("저장이 끝나기 전에는 날짜가 그대로다", "쓰던 글 $frames", quick.text())
                    assertTrue(selectedDay().startsWith("2027년 1월 15일"))
                }
                val before = left
                gate.letGo()
                step()
                assertTrue("저장이 끝날 때 건너뛴다: $before -> $left", before - left < 90f)
                repeat(60) { step() }
                assertEquals(0f, left, 0.5f)
            }
            waitUntil { !hasBar() }
            assertTrue(selectedDay().startsWith("2027년 1월 16일"))
            compose.onNodeWithText("1월 16일 (토)").assertIsDisplayed()
            compose.onNodeWithText("1월 16일 일기 쓰기").assertIsDisplayed()
            assertEquals("", quick.text())
            assertEquals("2027-01-15", app.entryRows().last().date)
        }
        assertEquals(4, app.entryRows().size)
    }

    @Test
    fun `밀었는데 저장하지 못하면 움직이던 자리에서 원래 날짜로 돌아온다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-16", "내일 일기")
        for (frames in listOf(3, 60)) inApp {
            waitForText("오늘 일기")
            type("저장되지 않은 글")
            app.breakEntryWrites()
            val gate = holdSaves()
            frameByFrame {
                compose.onNodeWithText("오늘 일기").performTouchInput { swipeBy(-200f) }
                repeat(frames) { compose.mainClock.advanceTimeByFrame() }
                var left = compose.onNodeWithText("오늘 일기").getUnclippedBoundsInRoot().left.value
                assertTrue("$left", left < -100f)
                gate.letGo()
                repeat(80) {
                    compose.mainClock.advanceTimeByFrame()
                    val now = compose.onNodeWithText("오늘 일기").getUnclippedBoundsInRoot().left.value
                    assertTrue("$left -> $now", now >= left - 0.5f && now - left < 120f)
                    left = now
                }
                assertEquals(0f, left, 0.5f)
            }
            waitForNotice(SAVE_FAILED)
            assertFalse(exists("내일 일기"))
            assertEquals("저장되지 않은 글", quick.text())
            assertTrue(selectedDay().startsWith("2027년 1월 15일"))
            app.repairEntryWrites()
            compose.onNodeWithText("오늘 일기").performTouchInput { swipeBy(-200f) }
            waitForText("내일 일기")
            waitUntil { selectedDay().startsWith("2027년 1월 16일") }
            assertEquals("2027-01-15", app.entryRows().single { it.content == "저장되지 않은 글" }.date)
            app.database.openHelper.writableDatabase.execSQL("DELETE FROM entries WHERE content = '저장되지 않은 글'")
        }
    }

    @Test
    fun `저장이 끝나기 전에 또 밀어도 민 횟수만큼 옮겨 가고 글은 처음 날짜에 하나만 저장된다`() {
        for (day in 15..18) app.addEntry("2027-01-$day", "${day}일의 일기")
        inApp {
            waitForText("15일의 일기")
            type("쓰던 글")
            val gate = holdSaves()
            frameByFrame {
                repeat(2) {
                    compose.onNode(isRoot()).performTouchInput { swipe(Offset(290f, 600f), Offset(90f, 600f), 64) }
                    compose.mainClock.advanceTimeBy(160)
                }
                gate.letGo()
            }
            waitForText("17일의 일기")
            compose.waitForIdle()
            assertTrue(selectedDay().startsWith("2027년 1월 17일"))
            assertFalse(exists("16일의 일기") || exists("15일의 일기"))
            assertEquals(listOf("2027-01-15"), app.entryRows().filter { it.content == "쓰던 글" }.map { it.date })
        }
    }

    @Test
    fun `밀고 나서 저장하는 사이에 화면이 다시 만들어져도 저장이 끝나면 날짜가 바뀌고 입력칸이 빈다`() = inApp { scenario ->
        waitForText(EMPTY)
        type("쓰던 글")
        val gate = holdSaves()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(EMPTY).performTouchInput { swipeBy(-200f) }
        compose.mainClock.advanceTimeBy(48)
        scenario.recreate()
        gate.letGo()
        compose.mainClock.autoAdvance = true
        waitForText("1월 16일 일기 쓰기")
        compose.waitForIdle()
        assertTrue(selectedDay().startsWith("2027년 1월 16일"))
        assertEquals("", quick.text())
        assertEquals(listOf("쓰던 글" to "2027-01-15"), app.entryRows().map { it.content to it.date })
        compose.onNodeWithText("1월 16일 (토)").assertIsDisplayed()
    }

    @Test
    fun `미는 동안 쓰던 글은 쓰던 날짜와 함께 움직이고 옆 날짜에는 빈 입력칸이 보인다`() = inApp {
        waitForText(EMPTY)
        type("쓰던 글")
        frameByFrame {
            compose.onNodeWithText(EMPTY).performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(-15f, 0f)) }
            }
            compose.mainClock.advanceTimeByFrame()
            val here = compose.onNodeWithText("1월 15일 (금) · 오늘").getUnclippedBoundsInRoot().left.value
            val next = compose.onNodeWithText("1월 16일 (토)").getUnclippedBoundsInRoot().left.value
            val field = quick.getUnclippedBoundsInRoot().left.value
            assertEquals("쓰던 글", quick.text())
            assertEquals("입력칸은 15일과 함께 움직인다", here, field - 20f, 21f)
            assertEquals(384f, next - here, 1f)
            assertEquals("쓰던 글은 한 곳에만 있다", 1, compose.onAllNodesWithText("쓰던 글").fetchSemanticsNodes().size)
            compose.onNode(isRoot()).performTouchInput { up() }
        }
    }

    // API 28부터 글자를 고를 때 나오는 돋보기를 Robolectric이 흉내 내지 못한다.
    @Test
    @Config(sdk = [26])
    fun `입력칸 안을 옆으로 밀거나 길게 눌러 글자를 골라도 날짜가 바뀌지 않는다`() = inApp {
        waitForText(EMPTY)
        val text = "가나다라 마바사아 자차카타 파하 가나다라 마바사아 자차카타"
        type(text)
        fun check(moment: String) {
            compose.waitForIdle()
            assertEquals(moment, text, quick.text())
            assertTrue(moment, selectedDay().startsWith("2027년 1월 15일"))
            assertEquals(emptyList<Any>(), app.entryRows())
        }
        for ((from, to) in listOf(300f to 40f, 40f to 300f)) {
            quick.performTouchInput { swipe(Offset(from, centerY), Offset(to, centerY), 150) }
            check("옆으로 밂")
        }
        quick.performTouchInput {
            down(Offset(30f, centerY))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(10) { moveBy(Offset(25f, 0f), 16) }
            up()
        }
        check("길게 눌러 고름")
        val selection = quick.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertTrue("$selection", selection != TextRange.Zero && selection.length > 4)

        // 선택되지 않은 빈 입력칸을 밀면 다른 곳처럼 날짜가 바뀐다.
        click("취소")
        click("버리기")
        waitUntil { !hasBar() }
        quick.performTouchInput { swipe(Offset(300f, centerY), Offset(40f, centerY), 150) }
        waitForText("1월 16일 (토)")
    }

    // 도구

    private class Leave(val act: (ActivityScenario<MainActivity>) -> Unit, val staysHome: Boolean = true, val waitForResult: () -> Unit)

    private fun Leave(act: (ActivityScenario<MainActivity>) -> Unit, waitForResult: () -> Unit) = Leave(act, true, waitForResult)

    /** 1월 8일에서 글을 쓰다가 할 수 있는 일. 그날에는 "지난 일기"가 있다. */
    private val leaves = mapOf(
        "다른 날짜" to Leave({ clickDay("2027년 1월 5일") }) { waitForText("1월 5일 (화)") },
        "하루 뒤로 밀기" to Leave({
            compose.onNodeWithText("지난 일기").performTouchInput { swipeBy(-200f) }
        }) { waitUntil { selectedDay().startsWith("2027년 1월 9일") } },
        "하루 앞으로 밀기" to Leave({
            compose.onNodeWithText("1월 8일 (금)").performTouchInput { swipeBy(200f) }
        }) { waitUntil { selectedDay().startsWith("2027년 1월 7일") } },
        "오늘" to Leave({ click("오늘") }) { waitForText("1월 15일 (금) · 오늘") },
        "일기" to Leave({ click("지난 일기") }, staysHome = false) { waitForText("수정") },
        "검색" to Leave({ compose.onNodeWithContentDescription("검색").performClick() }, staysHome = false) { waitForText(SEARCH_GUIDE) },
        "휴지통" to Leave({ openTrash() }, staysHome = false) { waitForText("휴지통이 비어 있어요.") },
        "백업·복구" to Leave({ pressBackupMenu() }, staysHome = false) { waitForText("백업 파일 만들기") },
        "뒤로 가기" to Leave({ it.pressBack() }) { waitUntil { selectedDay().startsWith("2027년 1월 8일") } },
    )

    /** 메인 위에 [leaves]가 여는 화면이 있는지. */
    private fun elsewhere() = exists("수정") || exists("휴지통이 비어 있어요.") || exists(SEARCH_GUIDE) ||
        exists("백업 파일 만들기")

    private fun type(text: String) {
        waitUntil { hasQuick() }
        quick.performTextInput(text)
        waitUntil { hasBar() }
    }

    private fun hasQuick() = compose.onAllNodes(hasSetTextAction() and inList).fetchSemanticsNodes().size == 1

    /** 입력하면 달력이 한 주로 줄어 있다. 다른 주의 날짜를 누르려면 펼친다. */
    private fun unfold() {
        compose.onNodeWithText("2027년 1월").let {
            if (SemanticsActions.Expand in it.fetchSemanticsNode().config) it.performSemanticsAction(SemanticsActions.Expand)
        }
        compose.waitForIdle()
    }

    /** 목록의 일기로 나올 때까지 기다린다. 입력칸에 남은 같은 글과 헷갈리지 않는다. */
    private fun waitForEntry(text: String) = waitUntil {
        compose.onAllNodes(hasText(text) and !keyIsDefined(SemanticsProperties.EditableText)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun bar(): Set<String> = BAR.filter { exists(it) }.toSet()

    private fun hasBar() = bar().isNotEmpty()

    private fun hasSavedNotice() = compose.onAllNodesWithText("일기로 저장했어요.", substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun hasWriteButton() = compose.onAllNodesWithText("일기 쓰기", substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun selectedDay(): String = compose.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
    ).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

    private fun SemanticsNodeInteraction.isFocused() = fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true

    private fun SemanticsNodeInteraction.height(): Float = fetchSemanticsNode().size.height.toFloat()

    /** 가운데에서 시작해 옆으로 [distance]만큼 짧게 민다. */
    private fun TouchInjectionScope.swipeBy(distance: Float) =
        swipe(Offset(192f - distance / 2, centerY), Offset(192f + distance / 2, centerY), 80)

    private fun passRetry() {
        compose.waitForIdle()
        passTime(Writing.DRAFT_RETRY_MILLIS)
        await { app.store.inOrder {}.await() }
        compose.waitForIdle()
    }

    /** 앞의 DB 작업이 늦어진 것처럼 저장을 붙잡아 둔다. */
    private fun holdSaves() = CompletableDeferred<Unit>().also { gate -> app.store.inOrder { gate.await() } }

    private fun CompletableDeferred<Unit>.letGo() {
        complete(Unit)
        await { app.store.inOrder {}.await() }
    }
}
