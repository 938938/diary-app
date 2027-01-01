package com.localdiary.app

import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.Writing
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 일기 날짜 바꾸기(R17). 글은 DB의 행으로, 화면은 사용자가 보는 것으로 확인한다. */
@RunWith(RobolectricTestRunner::class)
class DateChangeTest : HomeScreenTest() {
    // 저장

    @Test
    fun `새 일기와 넓게 쓰기로 이어 쓴 글의 날짜를 바꿔 저장하면 바꾼 날짜에만 한 개 생긴다`() {
        val ways = mapOf<String, () -> Unit>(
            "새 일기" to {
                openNewEntry()
                editor.performTextInput("새 일기")
            },
            "입력칸에서 이어 쓴 글" to {
                compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).performTextInput("입력칸에서 이어 쓴 글")
                click("넓게 쓰기")
                waitUntil { hasEditor() }
            },
        )
        for ((text, open) in ways) inApp {
            val before = app.entryRows().size
            open()
            openPicker(FRIDAY)
            pick("2027년 1월 12일")
            waitForText("2027년 1월 12일 (화)")
            assertEquals("저장하기 전에는 일기가 없다", before, app.entryRows().size)
            click("저장")
            waitForHome()
            waitForText(text)
            assertEquals(listOf("2027-01-12" to text), app.entryRows().drop(before).map { it.date to it.content })
            assertEquals(emptyList<String>(), app.draftTexts())
            clickDay("2027년 1월 15일")
            waitForText("이 날 쓴 일기가 없어요.")
        }
    }

    @Test
    fun `기존 일기의 날짜만 바꾸면 본문과 쓴 시각은 그대로이고 날짜와 updatedAt만 바뀌며 점이 옮겨 간다`() {
        app.addEntry("2027-01-15", "옮길 일기")
        val before = app.entryRows().single()
        app.clock.advance(Duration.ofHours(1))
        inApp { scenario ->
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 1개") }
            openEdit("옮길 일기")
            openPicker(FRIDAY)
            pick("2027년 1월 20일")
            click("저장")
            // 읽기 화면도 바꾼 날짜를 보여주고, 쓴 날짜는 따로 적는다.
            waitForText("2027년 1월 20일 (수)")
            waitForText("2027년 1월 15일 (금) 오전 9:00에 씀")
            scenario.pressBack()
            waitForHome()
            waitUntil { spoken("2027년 1월 20일").endsWith("일기 1개") }
            assertTrue(spoken("2027년 1월 15일").endsWith("일기 없음"))
        }
        val after = app.entryRows().single()
        assertTrue(after.updatedAt > before.updatedAt)
        assertEquals(before.copy(date = "2027-01-20", updatedAt = after.updatedAt), after)
    }

    @Test
    fun `날짜를 바꾼 뒤 취소하면 묻고 버리면 날짜와 updatedAt이 그대로다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        inApp { scenario ->
            openEdit("원래 일기")
            openPicker(FRIDAY)
            pick("2027년 1월 20일")
            click("취소")
            waitForText("쓰던 내용을 버릴까요?")
            click("계속 쓰기")
            waitForText("2027년 1월 20일 (수)")
            click("취소")
            click("버리기")
            waitForText("2027년 1월 15일 (금) 오전 9:00")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            day("2027년 1월 15일").assertIsSelected()
        }
        assertEquals(before, app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `같은 날짜를 고르거나 바꿨다가 되돌리고 나가면 updatedAt이 그대로다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        for (detour in listOf(false, true)) inApp { scenario ->
            openEdit("원래 일기")
            if (detour) {
                openPicker(FRIDAY)
                pick("2027년 1월 20일")
                openPicker("2027년 1월 20일 (수)")
            } else {
                openPicker(FRIDAY)
            }
            pick("2027년 1월 15일")
            waitForText(FRIDAY)
            scenario.pressBack()
            waitForText("수정")
            waitUntil { !hasEditor() }
            assertEquals(before, app.entryRows())
            assertFalse(exists("저장했어요."))
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `본문을 모두 지우고 날짜도 바꾸면 원래 일기가 날짜까지 그대로 남고 메인의 날짜도 그대로다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        inApp { scenario ->
            openEdit("원래 일기")
            editor.performTextClearance()
            openPicker(FRIDAY)
            pick("2027년 1월 20일")
            scenario.pressBack()
            waitForNotice("내용이 비어 있어 원래 일기를 그대로 두었어요.")
            waitForText("2027년 1월 15일 (금) 오전 9:00")
            scenario.pressBack()
            waitForHome()
            day("2027년 1월 15일").assertIsSelected()
            waitForText("원래 일기")
        }
        assertEquals(before, app.entryRows())
    }

    // 저장하지 못하거나 앱이 끝날 때

    @Test
    fun `날짜를 바꾸면 입력이 멈추기를 기다리지 않고 글과 날짜가 함께 임시 저장된다`() = inApp {
        openNewEntry()
        editor.performTextInput("방금 친 글")
        openPicker(FRIDAY)
        pick("2027년 1월 20일")
        await { app.store.inOrder {}.await() }
        assertEquals(listOf("2027-01-20" to "방금 친 글"), app.draftRows())
    }

    @Test
    fun `날짜를 바꾼 채 앱이 완전히 종료되면 다음에 켤 때 바꾼 날짜의 일기가 된다`() {
        app.addEntry("2027-01-14", "고치던 일기")
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("새로 쓰던 글")
            openPicker(FRIDAY)
            pick("2027년 1월 20일")
            scenario.pressHome()
        }
        inApp { scenario ->
            waitForText("쓰다 만 일기를 저장했어요.")
            clickDay("2027년 1월 14일")
            openEdit("고치던 일기")
            openPicker("2027년 1월 14일 (목)")
            pick("2027년 1월 21일")
            scenario.pressHome()
        }
        inApp {
            waitForText("쓰다 만 일기를 저장했어요.")
            assertEquals(
                mapOf("새로 쓰던 글" to "2027-01-20", "고치던 일기" to "2027-01-21"),
                app.entryRows().associate { it.content to it.date },
            )
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `저장하지 못하면 바꾼 날짜와 글이 함께 남고 다시 저장하면 바꾼 날짜로 간다`() = inApp {
        openNewEntry()
        editor.performTextInput("저장되지 않은 글")
        app.breakEntryWrites()
        openPicker(FRIDAY)
        pick("2027년 2월 20일", swipes = 1)
        click("저장")
        waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        waitForText("2027년 2월 20일 (토)")
        assertEquals("저장되지 않은 글", editor.text())
        assertEquals(listOf("2027-02-20" to "저장되지 않은 글"), app.draftRows())

        app.repairEntryWrites()
        click("저장")
        waitForHome()
        day("2027년 2월 20일").assertIsSelected()
        assertEquals(listOf("2027-02-20"), app.entryRows().map { it.date })
    }

    @Test
    fun `임시 저장이 실패해도 바꾼 날짜가 글과 함께 남고 다시 시도할 때 함께 저장된다`() = inApp {
        openNewEntry()
        editor.performTextInput("쓰던 글")
        app.breakDraftWrites()
        openPicker(FRIDAY)
        pick("2027년 1월 20일")
        waitForNotice("쓰던 글을 임시로 저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        waitForText("2027년 1월 20일 (수)")
        assertEquals("쓰던 글", editor.text())
        assertEquals(emptyList<Any>(), app.draftRows())

        app.repairDraftWrites()
        passTime(Writing.DRAFT_RETRY_MILLIS)
        await { app.store.inOrder {}.await() }
        assertEquals(listOf("2027-01-20" to "쓰던 글"), app.draftRows())
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 바꾼 날짜와 글이 그대로이고 날짜만 바꾼 것도 바뀐 것으로 친다`() {
        app.addEntry("2027-01-15", "원래 일기")
        throughSystemKill(
            before = {
                openEdit("원래 일기")
                openPicker(FRIDAY)
                pick("2027년 1월 20일")
            },
        ) {
            waitUntil { hasEditor() }
            waitForText("2027년 1월 20일 (수)")
            assertEquals("원래 일기", editor.text())
            assertEquals("2027-01-15", app.entryRows().single().date)
            click("취소")
            waitForText("쓰던 내용을 버릴까요?")
            click("계속 쓰기")
            click("저장")
            waitForText("수정")
            waitUntil { !hasEditor() }
            assertEquals("2027-01-20", app.entryRows().single().date)
        }
    }

    @Test
    fun `날짜만 바꿔 저장하는 사이에 시스템이 앱을 끝냈고 저장하지 못했으면 쓰기 화면과 바꾼 날짜가 되살아난다`() {
        app.addEntry("2027-01-15", "원래 일기")
        killedWhileSaving(
            away = { app.repairEntryWrites() },
            beforeSave = { app.breakEntryWrites() },
        ) {
            waitUntil { hasEditor() }
            waitForText("2027년 1월 20일 (수)")
            assertEquals("원래 일기", editor.text())
            assertEquals("2027-01-15", app.entryRows().single().date)
            click("저장")
            waitForText("수정")
            waitUntil { !hasEditor() }
            assertEquals("2027-01-20", app.entryRows().single().date)
        }
    }

    @Test
    fun `날짜만 바꿔 저장하는 사이에 시스템이 앱을 끝냈고 저장은 됐으면 쓰기 화면이 닫히고 메인이 그 날짜를 보여준다`() {
        app.addEntry("2027-01-15", "원래 일기")
        killedWhileSaving {
            waitForText("수정")
            waitUntil { !hasEditor() }
            waitForText("2027년 1월 20일 (수)")
            assertEquals("2027-01-20", app.entryRows().single().date)
            compose.onNodeWithContentDescription("뒤로 가기").performClick()
            waitForHome()
            day("2027년 1월 20일").assertIsSelected()
            waitForText("원래 일기")
        }
    }

    /** 15일의 "원래 일기"를 20일로 옮겨 [저장]을 누르고, 저장이 끝나기 전에 시스템이 앱을 끝낸다. */
    private fun killedWhileSaving(
        away: () -> Unit = {},
        beforeSave: () -> Unit = {},
        after: () -> Unit,
    ) {
        val gate = CompletableDeferred<Unit>()
        throughSystemKill(
            before = {
                openEdit("원래 일기")
                openPicker(FRIDAY)
                pick("2027년 1월 20일")
                await { app.store.inOrder {}.await() }
                beforeSave()
                app.store.inOrder { gate.await() }
                click("저장")
            },
            away = {
                gate.complete(Unit)
                await { app.store.inOrder {}.await() }
                away()
            },
        ) {
            after()
        }
    }

    // 저장한 뒤의 메인

    @Test
    fun `날짜를 바꿔 저장하면 메인이 그 날짜와 그 달을 보여주고 원래 날짜는 잠깐도 보이지 않는다`() {
        app.addEntry("2027-01-15", "원래 날짜의 일기")
        inApp {
            openNewEntry()
            editor.performTextInput("옮긴 글")
            openPicker(FRIDAY)
            pick("2027년 3월 20일", swipes = 2)
            frameByFrame {
                compose.onNodeWithText("저장").performClick()
                repeat(60) {
                    nextFrame()
                    assertFalse(exists("1월 15일 (금) · 오늘") || exists("원래 날짜의 일기") || exists("오늘 일기 쓰기"))
                }
            }
            waitForHome()
            waitForText("옮긴 글")
            day("2027년 3월 20일").assertIsSelected()
            compose.onNodeWithText("2027년 3월").assertIsDisplayed()
            compose.onNodeWithText("3월 20일 (토)").assertIsDisplayed()
            compose.onNodeWithText("3월 20일 일기 쓰기").assertIsDisplayed()
            assertOneMonth()
        }
    }

    @Test
    fun `목록을 내린 채 일기를 열고 다음 날 돌아와 앞 날짜를 고르면 첫 일기부터 보인다`() = fromScrolledList { scenario, _ ->
        scenario.returnAt("2027-01-16T07:00")
        scenario.pressBack()
        waitForHome()
        day("2027년 1월 16일").assertIsSelected()
        clickDay("2027년 1월 15일")
        assertAtTop("1월 15일 (금)", "일기")
    }

    @Test
    fun `목록을 내린 채 일기의 날짜를 바꾸면 옮겨 간 날짜도 원래 날짜도 첫 일기부터 보인다`() {
        repeat(20) { app.addEntry("2027-01-13", "수요일 ${it + 1}번") }
        fromScrolledList { scenario, _ ->
            click("수정")
            waitUntil { hasEditor() }
            openPicker(FRIDAY)
            pick("2027년 1월 13일")
            click("저장")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            day("2027년 1월 13일").assertIsSelected()
            assertAtTop("1월 13일 (수)", "수요일")
            // 달력은 한 주로 줄어 있다. 두 날짜는 같은 주다.
            clickDay("2027년 1월 15일")
            assertAtTop("1월 15일 (금) · 오늘", "일기")
        }
    }

    @Test
    fun `날짜를 바꾸지 않고 고쳐 저장하거나 시스템이 앱을 끝내면 보던 자리로 돌아온다`() {
        fromScrolledList { scenario, before ->
            click("수정")
            waitUntil { hasEditor() }
            openPicker(FRIDAY)
            pick("2027년 1월 15일")
            editor.performTextInput(" 고침")
            click("저장")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            compose.waitForIdle()
            assertEquals(before, listOffset(), 0f)
        }
        var before = 0f
        throughSystemKill(
            before = {
                clickDay("2027년 1월 14일")
                clickDay("2027년 1월 15일")
                before = scrollDown()
            },
        ) {
            waitForHome()
            waitUntil { (1..20).any { exists("일기 ${it}번") } }
            compose.waitForIdle()
            assertEquals(before, listOffset(), 0f)
        }
    }

    private fun fromScrolledList(test: (ActivityScenario<MainActivity>, before: Float) -> Unit) {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        app.clock.set("2027-01-15T12:00")
        inApp { scenario ->
            val before = scrollDown()
            click((1..20).map { "일기 ${it}번" }.last { name ->
                runCatching { compose.onNodeWithText(name).assertIsDisplayed() }.isSuccess
            })
            waitForText("수정")
            test(scenario, before)
        }
    }

    private fun scrollDown(): Float {
        waitForText("일기 1번")
        repeat(2) { pushUp() }
        compose.waitForIdle()
        return listOffset().also { assertTrue(it > 0f) }
    }

    private fun assertAtTop(title: String, entries: String) {
        waitUntil { exists(title) && (1..20).any { exists("$entries ${it}번") } }
        compose.waitForIdle()
        assertEquals(0f, listOffset(), 0f)
        compose.onNodeWithText("$entries 1번").assertExists()
    }

    // 창

    @Test
    fun `창은 글의 지금 날짜가 있는 달에서 열리고 그 날짜가 선택되어 있다`() = inApp {
        clickDay("2027년 1월 31일")
        click("1월 31일 일기 쓰기")
        waitUntil { hasEditor() }
        openPicker("2027년 1월 31일 (일)")
        day("2027년 1월 31일").assertIsSelected().assertIsDisplayed()
        pick("2026년 12월 3일", swipes = -1)

        openPicker("2026년 12월 3일 (목)")
        compose.onNodeWithText("2026년 12월").assertIsDisplayed()
        day("2026년 12월 3일").assertIsSelected().assertIsDisplayed()
        assertOneMonth()
    }

    @Test
    fun `창에서 누를 수 있는 것은 연·월과 날짜와 닫기뿐이고 옆으로 밀어 달을 넘긴다`() = inApp {
        openNewEntry()
        openPicker(FRIDAY)
        val buttons = compose.onAllNodes(keyIsDefined(SemanticsActions.OnClick) and hasAnyAncestor(isDialog()))
            .fetchSemanticsNodes().filter { SemanticsProperties.Selected !in it.config }
        assertEquals(
            setOf("2027년 1월", "닫기"),
            buttons.map { it.config[SemanticsProperties.Text].single().text }.toSet(),
        )
        val close = compose.onNodeWithText("닫기").getUnclippedBoundsInRoot()
        for (month in listOf("2027년 2월", "2027년 3월")) {
            nextMonth(month)
            assertOneMonth()
        }
        previousMonth("2027년 2월")
        for (day in listOf(1, 28)) day("2027년 2월 ${day}일").assertIsDisplayed()
        assertEquals("달을 넘겨도 창의 크기가 같다", close, compose.onNodeWithText("닫기").getUnclippedBoundsInRoot())

        pager.performSemanticsAction(SemanticsActions.PageRight)
        waitForText("2027년 3월")
        compose.waitForIdle()
        for (day in listOf(1, 31)) day("2027년 3월 ${day}일").assertIsDisplayed()
    }

    @Test
    fun `창에서 연·월을 누르면 같은 창에서 먼 연도의 달을 고르고 그 달의 날짜로 바꿀 수 있다`() = inApp {
        openNewEntry()
        editor.performTextInput("오래된 일")
        openPicker(FRIDAY)
        val close = compose.onNodeWithText("닫기").getUnclippedBoundsInRoot()
        click("2027년 1월")
        month("2027년 1월, 이번 달").assertIsSelected()
        assertEquals("창의 크기가 같다", close, compose.onNodeWithText("닫기").getUnclippedBoundsInRoot())
        assertEquals("창은 하나다", 1, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("이전 연도").performClick()
        click("2026년")
        chooseYear("1988년")
        month("1988년 2월").performClick()
        waitForText("1988년 2월")
        assertOneMonth()
        for (day in listOf(1, 29)) day("1988년 2월 ${day}일").assertIsDisplayed()
        waitForText(FRIDAY)

        pick("1988년 2월 29일")
        waitForText("1988년 2월 29일 (월)")
        click("저장")
        waitForHome()
        assertEquals(listOf("1988-02-29"), app.entryRows().map { it.date })
        day("1988년 2월 29일").assertIsSelected()
    }

    @Test
    fun `달력의 처음과 마지막 날짜를 고를 수 있고 그 너머로는 넘어가지 않는다`() = inApp {
        openNewEntry()
        editor.performTextInput("끝")
        fun check(from: String, date: String, title: String, outward: TouchInjectionScope.() -> Unit) {
            val month = date.substringBeforeLast(" ")
            openPicker(from)
            click(from.substringBefore("월") + "월")
            click(from.substringBefore(" "))
            chooseYear(date.substringBefore(" "))
            month(month).performClick()
            waitForText(month)
            pager.performTouchInput(outward)
            assertOneMonth()
            waitForText(month)
            pick(date)
            waitForText(title)
        }
        check(FRIDAY, "1900년 1월 1일", "1900년 1월 1일 (월)") { swipeRight() }
        check("1900년 1월 1일 (월)", "2100년 12월 31일", "2100년 12월 31일 (금)") { swipeLeft() }
        click("저장")
        waitForHome()
        assertEquals(listOf("2100-12-31"), app.entryRows().map { it.date })
    }

    @Test
    fun `고르지 않고 닫으면 날짜와 글이 그대로다`() {
        for ((name, close) in closings) inApp {
            openNewEntry()
            editor.performTextInput("쓰던 글")
            openPicker(FRIDAY)
            nextMonth("2027년 2월")
            close()
            waitUntil { !exists("닫기") }
            assertTrue(name, exists(FRIDAY))
            assertEquals("쓰던 글", editor.text())
            editor.assertIsFocused()
            // 다시 열면 구경하던 달이 아니라 글의 날짜가 있는 달이다.
            openPicker(FRIDAY)
            day("2027년 1월 15일").assertIsSelected()
            click("닫기")
            click("저장")
            waitForHome()
            assertEquals("2027-01-15", app.entryRows().last().date)
        }
    }

    @Test
    fun `달을 고르던 중의 뒤로 가기는 달력으로 돌아가고 닫기와 창 바깥은 창을 닫는다`() {
        for ((name, close) in closings) inApp {
            openNewEntry()
            openPicker(FRIDAY)
            nextMonth("2027년 2월")
            click("2027년 2월")
            month("2027년 2월").assertIsSelected()
            close()
            if (name == "뒤로 가기") {
                waitUntil { hasDay("2027년 2월 1일") }
                waitForText("2027년 2월")
                close()
            }
            waitUntil { !exists("닫기") }
            assertTrue(name, exists(FRIDAY) && hasEditor())
        }
    }

    private val closings = mapOf<String, () -> Unit>(
        "닫기" to { click("닫기") },
        "뒤로 가기" to { (dialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() },
        "창 바깥" to { tapOutside(dialog()) },
    )

    @Test
    @Config(qualifiers = "+notnight-xhdpi")
    fun `밝은 모드에서 창의 날짜 칸은 메인과 똑같이 그려진다`() = checkSameCells()

    @Test
    @Config(qualifiers = "+night-xhdpi")
    fun `어두운 모드에서 창의 날짜 칸은 메인과 똑같이 그려진다`() = checkSameCells()

    private fun checkSameCells() {
        val night = app.resources.configuration.isNightModeActive
        val palette = if (night) {
            Palette(fill = Color(0xFFEDEDED), accent = Color(0xFF7FBFC2), red = Color(0xFFE8918B))
        } else {
            Palette(fill = Color(0xFF1A1A1A), accent = Color(0xFF2A6F73), red = Color(0xFFB23A3A))
        }
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-17", "앞으로의 일기")
        // 오늘, 일기가 있는 일요일, 일기가 없는 일요일, 미래의 평일.
        val days = listOf(15, 17, 24, 20).map { "2027년 1월 ${it}일" }
        inApp {
            fun cells() = days.associate { spoken(it) to day(it).marks(palette) }
            waitUntil { spoken(days[0]).endsWith("1개") && spoken(days[1]).endsWith("1개") }
            val onHome = cells()
            assertEquals(Marks(filled = true, ring = "바깥", dot = true, red = false), onHome.values.first())
            openNewEntry()
            openPicker(FRIDAY)
            waitUntil { spoken(days[0]).endsWith("1개") && spoken(days[1]).endsWith("1개") }
            assertEquals(onHome, cells())
        }
    }

    @Test
    fun `날짜는 메인의 연·월처럼 누르는 것으로 보이고 읽힌다`() = inApp {
        fun SemanticsNodeInteraction.look() = Triple(
            fetchSemanticsNode().config[SemanticsProperties.Role],
            color(),
            getUnclippedBoundsInRoot().run { bottom - top },
        )
        val month = compose.onNodeWithText("2027년 1월").look()
        openNewEntry()
        editor.performTextInput("글")
        val date = compose.onNodeWithText(FRIDAY)
        assertEquals(month, date.look())
        assertEquals(Role.Button, month.first)
        assertEquals("날짜 바꾸기", date.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        // 글자는 아래의 글과 왼쪽을 맞춘다.
        assertEquals(20f, date.getUnclippedBoundsInRoot().left.value + 8f, 0.5f)
        assertEquals(20f, editor.getUnclippedBoundsInRoot().left.value, 0.5f)
    }

    // 쓰던 글 지키기

    @Test
    fun `창을 열고 닫거나 날짜를 골라도 글과 커서와 입력 상태가 그대로다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("앞글뒷글")
        editor.performTextInputSelection(TextRange(2))
        openPicker(FRIDAY)
        click("닫기")
        waitUntil { !exists("닫기") }
        assertEquals(TextRange(2), selection())
        openPicker(FRIDAY)
        pick("2027년 1월 20일")
        assertEquals(TextRange(2), selection())
        editor.assertIsFocused()
        assertTrue(scenario.keyboardRequested())
        editor.performTextInput("가운데")
        assertEquals("앞글가운데뒷글", editor.text())
    }

    @Test
    fun `창이 열린 채 화면이 다시 만들어져도 창과 보던 달과 글과 커서가 그대로다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("앞글뒷글")
        editor.performTextInputSelection(TextRange(2))
        openPicker(FRIDAY)
        nextMonth("2027년 2월")
        scenario.recreate()
        waitForText("닫기")
        compose.onNodeWithText("2027년 2월").assertIsDisplayed()
        assertOneMonth()
        click("2027년 2월")
        compose.onNodeWithContentDescription("다음 연도").performClick()
        scenario.recreate()
        waitForText("2028년")
        month("2028년 2월").performClick()
        pick("2028년 2월 29일")
        waitForText("2028년 2월 29일 (화)")
        assertEquals("앞글뒷글", editor.text())
        assertEquals(TextRange(2), selection())
        editor.performTextInput("가운데")
        click("저장")
        waitForHome()
        assertEquals(listOf("2028-02-29" to "앞글가운데뒷글"), app.entryRows().map { it.date to it.content })
    }

    @Test
    fun `창이 열린 채 시스템이 앱을 끝내도 창과 보던 달과 글이 그대로다`() = throughSystemKill(
        before = {
            openNewEntry()
            editor.performTextInput("쓰던 글")
            openPicker(FRIDAY)
            nextMonth("2027년 2월")
        },
    ) {
        waitForText("닫기")
        compose.onNodeWithText("2027년 2월").assertIsDisplayed()
        pick("2027년 2월 10일")
        waitForText("2027년 2월 10일 (수)")
        assertEquals("쓰던 글", editor.text())
    }

    @Test
    fun `창이 열린 채 다음 날 돌아오면 쓰던 글은 창에 오늘이 옮겨 표시되고 빈 새 일기는 닫힌다`() {
        for (text in listOf("쓰던 글", "")) {
            app.clock.set("2027-01-15T22:00")
            inApp { scenario ->
                openNewEntry()
                if (text.isNotEmpty()) editor.performTextInput(text)
                openPicker(FRIDAY)
                scenario.returnAt("2027-01-16T07:00")
                if (text.isEmpty()) {
                    waitForHome()
                    assertFalse(exists("닫기"))
                    day("2027년 1월 16일").assertIsSelected()
                } else {
                    waitUntil { "오늘" in spoken("2027년 1월 16일") }
                    assertFalse("오늘" in spoken("2027년 1월 15일"))
                    day("2027년 1월 15일").assertIsSelected()
                    pick("2027년 1월 14일")
                    click("저장")
                    waitForHome()
                    day("2027년 1월 14일").assertIsSelected()
                }
            }
        }
        assertEquals(listOf("2027-01-14"), app.entryRows().map { it.date })
    }

    @Test
    fun `창은 키보드와 상관없는 창으로 뜬다`() = inApp {
        openNewEntry()
        openPicker(FRIDAY)
        compose.waitForIdle()
        val flag = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        assertEquals(flag, dialog().window!!.attributes.flags and flag)
    }

    // 크기

    @Test
    @Config(qualifiers = "w360dp-h640dp", fontScale = 2f)
    fun `글자가 가장 크고 화면이 낮아도 모든 주의 날짜와 닫기에 닿을 수 있다`() = checkEveryWeek()

    @Test
    @Config(qualifiers = HALF_SCREEN, fontScale = 2f)
    fun `나눠 쓰는 화면에서 글자가 가장 커도 모든 주의 날짜와 닫기에 닿을 수 있다`() = checkEveryWeek()

    /** 2027년 1월은 여섯 주다. */
    private fun checkEveryWeek() = inApp {
        openNewEntry()
        var now = FRIDAY
        for ((date, title) in listOf(
            "2027년 1월 1일" to "2027년 1월 1일 (금)",
            "2027년 1월 9일" to "2027년 1월 9일 (토)",
            "2027년 1월 13일" to "2027년 1월 13일 (수)",
            "2027년 1월 20일" to "2027년 1월 20일 (수)",
            "2027년 1월 24일" to "2027년 1월 24일 (일)",
            "2027년 1월 31일" to "2027년 1월 31일 (일)",
        )) {
            openPicker(now)
            // 달력이 다 들어가지 않으면 창 안을 위로 민다.
            if (!isShown(date)) inPicker.performTouchInput { swipeUp() }
            day(date).assertIsDisplayed()
            val cell = day(date).getUnclippedBoundsInRoot()
            assertTrue("$cell", (cell.right - cell.left).value >= 44f && (cell.bottom - cell.top).value >= 44f)
            compose.onNodeWithText("닫기").assertIsDisplayed()
            pick(date)
            waitForText(title)
            now = title
        }
        openPicker(now)
        compose.onNodeWithText("2027년 1월").performScrollTo().performClick()
        month("2027년 12월").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("닫기").assertIsDisplayed().performClick()
        waitUntil { !exists("닫기") }
    }

    // 도구

    private fun openPicker(date: String) {
        click(date)
        waitForText("닫기")
    }

    /** 창에서 [date]를 눌러 닫힐 때까지 기다린다. [swipes]만큼 먼저 달을 넘긴다. */
    private fun pick(date: String, swipes: Int = 0) {
        repeat(abs(swipes)) {
            pager.performTouchInput { if (swipes > 0) swipeLeft() else swipeRight() }
            compose.waitForIdle()
        }
        clickDay(date)
        waitUntil { !exists("닫기") }
    }

    /** 창 안에서 위아래로 밀 수 있는 곳. */
    private val inPicker get() = compose.onNode(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyAncestor(isDialog()))

    private fun isShown(date: String) = runCatching { day(date).assertIsDisplayed() }.isSuccess

    private fun selection() = editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    private companion object {
        const val FRIDAY = "2027년 1월 15일 (금)"
    }
}
