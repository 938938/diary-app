package com.localdiary.app

import android.content.Intent
import androidx.activity.ComponentDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.localdiary.app.ui.EntryRow
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.Routes
import com.localdiary.app.ui.home.HomeViewModel
import com.localdiary.app.widget.WriteWidget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate

private const val EMPTY = "이 날 쓴 일기가 없어요."
private const val ASK = "이 일기를 삭제할까요? 휴지통에서 30일 동안 되살릴 수 있어요."
private const val MOVED = "휴지통으로 옮겼어요."
private const val DELETE_FAILED = "삭제하지 못했어요. 폰의 저장 공간을 확인해 주세요."
private const val KEEP = "그대로 두기"

/** 이만큼 누르고 있으면 길게 누른 것이다. 기준은 0.4~0.5초다. */
private const val LONG_MILLIS = 800L

/** 목록의 일기를 길게 눌러 삭제(R33). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class LongPressDeleteTest : HomeScreenTest() {
    private val inList = hasAnyAncestor(hasScrollToIndexAction())
    private val inDialog = hasAnyAncestor(isDialog())
    private val quick get() = compose.onNode(hasSetTextAction() and inList)

    // 1, 3: 창

    @Test
    fun `길게 누르면 메뉴 없이 그 일기의 글 한 줄과 삭제 질문이 뜨고 손을 떼도 읽기 화면이 열리지 않는다`() {
        val long = "아주 긴 첫 줄 ".repeat(500) + "끝"
        for ((content, line) in mapOf(
            "첫 줄\n둘째 줄" to "첫 줄",
            "\n  \n\t글이 있는 줄\n그다음 줄" to "글이 있는 줄",
            " ".repeat(300) + "빈칸 뒤의 글" to "빈칸 뒤의 글",
            long to long,
        )) {
            app.addEntry("2027-01-15", content)
            inApp {
                ready(content)
                entry(content).performTouchInput { down(center) }
                assertFalse(exists(ASK))
                compose.mainClock.advanceTimeBy(LONG_MILLIS)
                waitForText(ASK)
                val preview = compose.onNode(hasText(line) and inDialog).assertIsDisplayed()
                val layout = preview.layout()
                assertEquals(1, layout.lineCount)
                assertEquals(line == long, layout.isLineEllipsized(0))
                assertEquals(Color(0xFF595959), preview.color())
                val question = compose.onNodeWithText(ASK).assertIsDisplayed()
                assertTrue(preview.getUnclippedBoundsInRoot().bottom <= question.getUnclippedBoundsInRoot().top)
                assertEquals(Color(0xFFB23A3A), button("삭제").assertIsDisplayed().color())
                button(KEEP).assertIsDisplayed()
                assertEquals("창의 글자는 넷뿐이다", 4, compose.onAllNodes(keyIsDefined(SemanticsProperties.Text) and inDialog).fetchSemanticsNodes().size)

                entry(content).performTouchInput { up() }
                compose.waitForIdle()
                assertTrue(exists(ASK))
                click(KEEP)
                assertClosed()
                assertFalse("읽기 화면이 열렸다", exists("수정"))
            }
            await { app.store.moveToTrash(app.entryRows().last().uid) }
        }
    }

    @Test
    fun `그대로 두기, 뒤로 가기, 창 바깥을 누르면 아무것도 바뀌지 않는다`() {
        addThree()
        val before = app.entryRows()
        for ((name, close) in mapOf<String, () -> Unit>(
            KEEP to { click(KEEP) },
            "뒤로 가기" to { (dialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() },
            "창 바깥" to { tapOutside(dialog()) },
        )) inApp {
            ready("둘째")
            longPress("둘째")
            close()
            assertClosed()
            assertEquals(name, before, app.entryRows())
            for (text in listOf("첫째", "둘째", "셋째")) entry(text).assertIsDisplayed()
            assertFalse(hasNotice(MOVED))
            day("2027년 1월 15일").assertIsSelected()
        }
    }

    // 2, 7: 누른 일기만

    @Test
    fun `셋 가운데 가운데 일기를 지우면 그 행만 휴지통으로 가고 되살리면 처음과 같다`() {
        addThree()
        app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET backedUp = 1 WHERE content = '둘째'")
        val before = app.entryRows()
        assertEquals(1, before[1].backedUp)
        app.clock.set("2027-01-15T20:00")
        inApp { scenario ->
            ready("둘째")
            longPress("둘째")
            button("삭제").performClick()
            assertClosed()
            waitForNotice(MOVED)
            waitUntil { !exists("둘째") }
            entry("첫째").assertIsDisplayed()
            entry("셋째").assertIsDisplayed()
            assertEquals(before.map { if (it.content == "둘째") it.copy(trashDaysLeft = 30) else it }, app.entryRows())

            openTrash()
            click("둘째")
            click("되살리기")
            waitForText("휴지통이 비어 있어요.")
            scenario.pressBack()
            waitForHome()
            waitForText("둘째")
            assertEquals(before, app.entryRows())
        }
    }

    @Test
    fun `창이 떠 있는 동안 그 일기가 없어지면 창이 닫히고 다른 일기는 지워지지 않는다`() {
        addThree()
        inApp {
            ready("둘째")
            longPress("둘째")
            check(await { app.store.moveToTrash(uid("둘째")) })
            assertClosed()
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
            assertFalse(hasNotice(MOVED))
            // 되살려도 창은 다시 뜨지 않는다.
            await { app.store.restore(uid("둘째")) }
            waitForText("둘째")
            assertClosed()
        }
    }

    @Test
    fun `창이 떠 있는 동안 목록의 차례가 바뀌어도 처음 누른 일기를 지운다`() {
        addThree()
        check(await { app.store.moveToTrash(uid("첫째")) })
        inApp {
            ready("둘째")
            longPress("둘째")
            await { app.store.restore(uid("첫째")) }
            waitForText("첫째")
            compose.waitForIdle()
            button("삭제").performClick()
            waitForNotice(MOVED)
            waitUntil { !exists("둘째") }
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `창이 떠 있는 동안 일기를 읽지 못하게 되면 지우지 않고 닫는다`() {
        addThree()
        inApp { scenario ->
            ready("둘째")
            longPress("둘째")
            app.breakReads("entries")
            scenario.hideAndShow()
            waitForText("일기를 불러오지 못했어요.")
            assertClosed()
            app.repairReads("entries")
            scenario.hideAndShow()
            waitForText("둘째")
            assertClosed()
            assertEquals(listOf(null, null, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    // 4: 짧게 누르기와 밀기

    @Test
    fun `짧게 누르면 읽기 화면이 열린다`() {
        addThree()
        inApp { scenario ->
            ready("둘째")
            entry("둘째").performClick()
            waitForText("수정")
            assertFalse(exists(ASK))
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `일기 위에서 밀면 오래 밀어도 창이 뜨지 않고 날짜와 목록이 움직인다`() {
        repeat(20) { app.addEntry("2027-01-15", "금요일 ${it + 1}번") }
        app.addEntry("2027-01-16", "토요일 일기")
        for (millis in listOf(200L, 1_500L)) inApp {
            ready("금요일 2번")
            // 달력이 먼저 줄고 목록이 움직인다.
            entry("금요일 2번").performTouchInput { swipe(center, center - Offset(0f, 250f), millis) }
            compose.waitForIdle()
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            val place = listOffset()
            repeat(2) { entry("금요일 5번").performTouchInput { swipe(center, center - Offset(0f, 100f), millis) } }
            compose.waitForIdle()
            assertTrue(listOffset() > place)
            assertClosed()

            val shown = (1..20).last { runCatching { entry("금요일 ${it}번").assertIsDisplayed() }.isSuccess } - 2
            entry("금요일 ${shown}번").performTouchInput { swipe(Offset(330f, centerY), Offset(40f, centerY), millis) }
            waitForText("토요일 일기")
            compose.waitForIdle()
            day("2027년 1월 16일").assertIsSelected()
            assertClosed()
            assertFalse(exists("수정"))
        }
    }

    @Test
    fun `길게 누른 채 손가락을 움직여도 날짜와 목록이 그대로이고 읽기 화면이 열리지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "금요일 ${it + 1}번") }
        for (move in listOf(Offset(-25f, 0f), Offset(25f, 0f), Offset(0f, -25f), Offset(0f, 25f))) inApp {
            ready("금요일 1번")
            repeat(3) { pushUp() }
            compose.waitForIdle()
            val before = listOffset()
            assertTrue(before > 0f)
            val shown = (1..20).first { runCatching { entry("금요일 ${it}번").assertIsDisplayed() }.isSuccess } + 3
            val pressed = entry("금요일 ${shown}번")
            val place = pressed.getUnclippedBoundsInRoot()
            pressed.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(LONG_MILLIS)
            waitForText(ASK)
            repeat(10) {
                pressed.performTouchInput { moveBy(move, 30) }
                assertEquals("$move", place, pressed.getUnclippedBoundsInRoot())
            }
            pressed.performTouchInput { up() }
            compose.waitForIdle()
            click(KEEP)
            assertClosed()
            assertEquals("$move", before, listOffset(), 0f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            assertFalse(exists("수정"))
        }
    }

    // 5: 바로 입력칸의 글

    @Test
    fun `입력칸에 글이 있을 때 지우거나 그대로 두어도 글이 남고 이어 쓴 뒤 저장하면 일기 하나다`() {
        for (answer in listOf("삭제", KEEP)) {
            app.addEntry("2027-01-15", "지울 일기 $answer")
            val before = app.entryRows()
            inApp {
                ready("지울 일기 $answer")
                quick.performTextInput("쓰던 글")
                waitForText("넓게 쓰기")
                compose.waitForIdle()
                longPress("지울 일기 $answer")
                assertEquals("쓰던 글", quick.text())
                button(answer).performClick()
                assertClosed()
                if (answer == "삭제") waitForNotice(MOVED)
                letDraftRun()
                assertEquals("쓰던 글", quick.text())
                assertEquals(listOf("쓰던 글"), app.draftTexts())
                assertEquals(before.map { it.uid }, app.entryRows().map { it.uid })
                quick.performTextInput(" 이어서 $answer")
                click("저장")
                waitUntil { app.entryRows().size == before.size + 1 }
                waitUntil { quick.text().isEmpty() }
                assertEquals("쓰던 글 이어서 $answer", app.entryRows().last().content)
                assertEquals("2027-01-15", app.entryRows().last().date)
                assertEquals(emptyList<String>(), app.draftTexts())
                assertEquals(if (answer == "삭제") 30 else null, app.entryRows()[before.size - 1].trashDaysLeft)
            }
        }
    }

    // 6: 창이 떠 있는 동안 생기는 일

    /** 두 손가락으로 두 일기를 함께 누른 경우. */
    @Test
    fun `창이 떠 있는 동안 다른 일기가 길게 눌려도 처음 물은 일기만 지운다`() {
        addThree()
        inApp {
            ready("둘째")
            val other = entry("셋째").fetchSemanticsNode().config[SemanticsActions.OnLongClick].action!!
            longPress("둘째")
            compose.runOnUiThread { other() }
            compose.waitForIdle()
            compose.onNode(hasText("둘째") and inDialog).assertIsDisplayed()
            button("삭제").performClick()
            waitForNotice(MOVED)
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `같은 날 돌아오거나 화면이 다시 만들어지거나 자정이 지나면 창이 그대로이고 그 일기를 지운다`() {
        addThree()
        app.clock.set("2027-01-15T23:50")
        inApp { scenario ->
            ready("둘째")
            longPress("둘째")
            scenario.returnAt("2027-01-15T23:59:30")
            compose.waitForIdle()
            assertTrue("같은 날 돌아옴", exists(ASK))
            scenario.recreate()
            waitForText(ASK)
            app.clock.set("2027-01-16T00:00:01")
            compose.mainClock.advanceTimeBy(31_000)
            waitForText("1월 15일 (금)")
            assertTrue("자정이 지남", exists(ASK))
            button("삭제").performClick()
            waitForNotice(MOVED)
            day("2027년 1월 15일").assertIsSelected()
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `다음 날 돌아와 오늘이 선택되면 창이 닫히고 그 날짜로 가도 다시 뜨지 않는다`() {
        app.addEntry("2027-01-15", "금요일 일기")
        app.addEntry("2027-01-16", "토요일 일기")
        // 돌아온 날의 날짜를 미리 보고 있었으면 선택한 날짜는 그대로다.
        for ((date, text) in listOf("2027년 1월 15일" to "금요일 일기", "2027년 1월 16일" to "토요일 일기")) {
            app.clock.set("2027-01-15T22:00")
            inApp { scenario ->
                ready("금요일 일기")
                clickDay(date)
                ready(text)
                longPress(text)
                scenario.returnAt("2027-01-16T08:00")
                waitForText("1월 16일 (토) · 오늘")
                waitForText("토요일 일기")
                assertClosed()
                clickDay(date)
                waitForText(text)
                assertClosed()
            }
        }
        assertEquals(listOf(null, null), app.entryRows().map { it.trashDaysLeft })
    }

    @Test
    fun `위젯을 누르면 지우지 않고 오늘의 새 일기가 열리며 메인으로 돌아와도 창이 다시 뜨지 않는다`() {
        addThree()
        for (hidden in listOf(false, true)) inApp { scenario ->
            ready("둘째")
            longPress("둘째")
            if (hidden) scenario.pressHome()
            scenario.onActivity { it.pressWidget() }
            if (hidden) scenario.moveToState(Lifecycle.State.RESUMED)
            waitUntil { hasEditor() }
            assertClosed()
            scenario.pressBack()
            waitForHome()
            waitForText("둘째")
            assertClosed()
        }
        assertEquals(listOf(null, null, null), app.entryRows().map { it.trashDaysLeft })
    }

    // 8: 시스템이 앱을 정리했다가 되살림

    @Test
    fun `시스템이 앱을 끝냈다가 되살리면 같은 일기의 창이 뜨고 상태에는 본문이 없다`() {
        val body = "본문가나다라마바사".repeat(3_000)
        app.addEntry("2027-01-15", "첫째")
        app.addEntry("2027-01-15", "둘째\n$body")
        app.addEntry("2027-01-15", "셋째")
        throughSystemKill(
            before = {
                ready("둘째\n$body")
                longPress("둘째\n$body")
            },
        ) { state ->
            assertTrue("상태 크기 ${state.size}", state.size < 20_000)
            for (encoding in listOf(Charsets.UTF_16LE, Charsets.UTF_8)) {
                for (text in listOf("둘째", "본문가나다")) assertFalse(text, state.toString(Charsets.ISO_8859_1).contains(text.toByteArray(encoding).toString(Charsets.ISO_8859_1)))
            }
            waitForText(ASK)
            compose.onNode(hasText("둘째") and inDialog).assertIsDisplayed()
            button("삭제").performClick()
            waitForNotice(MOVED)
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `되살아났을 때 그 일기가 없거나 위젯으로 돌아오면 창이 뜨지 않는다`() {
        for (widget in listOf(false, true)) {
            app.addEntry("2027-01-15", "남는 일기 $widget")
            app.addEntry("2027-01-15", "누른 일기 $widget")
            throughSystemKill(
                before = {
                    ready("누른 일기 $widget")
                    longPress("누른 일기 $widget")
                },
                away = { if (!widget) check(await { app.store.moveToTrash(uid("누른 일기 $widget")) }) },
                restoring = { if (widget) it.pressWidget() },
            ) {
                if (widget) {
                    waitUntil { hasEditor() }
                    assertClosed()
                    compose.onNode(hasText("취소")).performClick()
                    waitForHome()
                }
                waitForText("남는 일기 $widget")
                assertClosed()
                assertNull(app.entryRows().single { it.content == "남는 일기 $widget" }.trashDaysLeft)
            }
            assertEquals(if (widget) null else 30, app.entryRows().last().trashDaysLeft)
        }
    }

    // 9: 실패와 잇달아 누르기

    @Test
    fun `지우지 못하면 일기가 목록에 남고 알리며 다시 지울 수 있다`() {
        addThree()
        val before = app.entryRows()
        inApp {
            ready("둘째")
            app.breakEntryWrites()
            longPress("둘째")
            button("삭제").performClick()
            waitForNotice(DELETE_FAILED)
            assertClosed()
            entry("둘째").assertIsDisplayed()
            assertEquals(before, app.entryRows())
            app.repairEntryWrites()
            longPress("둘째")
            button("삭제").performClick()
            waitForNotice(MOVED)
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `삭제를 잇달아 눌러도 한 번만 지우고 지우는 사이에 다시 길게 눌러도 묻지 않으며 안내도 한 번이다`() {
        addThree()
        val notices = mutableListOf<String>()
        withViewModel(onNotice = { notices += it }) { home ->
            val today = LocalDate.of(2027, 1, 15)
            val gate = hold()
            home.askToDelete(today, uid("둘째"))
            repeat(3) { home.delete(uid("둘째")) }
            home.askToDelete(today, uid("둘째"))
            assertNull("지우는 중인 일기", home.askDelete)
            home.askToDelete(today, uid("셋째"))
            assertEquals("다른 일기는 물을 수 있다", uid("셋째"), home.askDelete)
            home.delete(uid("둘째"))
            assertEquals("묻고 있는 일기가 아니면 지우지 않는다", uid("셋째"), home.askDelete)
            home.keepEntry()
            home.delete(uid("셋째"))
            gate.letGo()
            await { app.store.inOrder {}.await() }
            assertEquals("닫은 창의 늦은 누름도 지우지 않는다", listOf(MOVED), notices)
            assertEquals(listOf(null, 30, null), app.entryRows().map { it.trashDaysLeft })
        }
        // 화면에서 잇달아 누른 것도 같다.
        inApp {
            ready("셋째")
            longPress("셋째")
            val press = pressing("삭제")
            val gate = hold()
            repeat(3) { press() }
            gate.letGo()
            waitForNotice(MOVED)
            assertClosed()
            assertEquals(listOf(null, 30, 30), app.entryRows().map { it.trashDaysLeft })
        }
    }

    @Test
    fun `다른 화면을 여는 중이거나 날짜가 옮겨 가는 중이면 길게 누른 것을 무시한다`() {
        addThree()
        val today = LocalDate.of(2027, 1, 15)
        withViewModel { home ->
            home.askToDelete(today.plusDays(1), uid("둘째"))
            assertNull("선택하지 않은 날짜의 목록", home.askDelete)

            home.swipe.startDrag()
            home.swipe.drag(0.3f)
            home.askToDelete(today, uid("둘째"))
            assertNull("밀고 있는 중", home.askDelete)
            home.swipe.stop()

            home.askToDelete(today, uid("둘째"))
            assertEquals(uid("둘째"), home.askDelete)
            home.select(today)
            assertEquals("날짜가 그대로다", uid("둘째"), home.askDelete)
            home.select(today.plusDays(1))
            assertNull("날짜가 바뀌었다", home.askDelete)

            home.select(today)
            home.open(Routes.SEARCH)
            home.askToDelete(today, uid("둘째"))
            assertNull("다른 화면을 여는 중", home.askDelete)
        }
    }

    @Test
    fun `먼저 누른 일로 다른 화면이 열리게 되면 창이 닫히고 돌아와도 뜨지 않는다`() {
        addThree()
        inApp { scenario ->
            ready("둘째")
            quick.performTextInput("쓰던 글")
            waitForText("넓게 쓰기")
            compose.waitForIdle()
            // 쓰던 글의 저장이 늦어져 읽기 화면이 아직 열리지 않았다.
            val gate = hold()
            entry("첫째").performClick()
            longPress("둘째")
            gate.letGo()
            waitForText("수정")
            assertClosed()
            scenario.pressBack()
            waitForHome()
            waitForText("둘째")
            assertClosed()
            assertEquals(listOf("첫째", "둘째", "셋째", "쓰던 글"), app.entryRows().map { it.content })
            assertTrue(app.entryRows().all { it.trashDaysLeft == null })
        }
    }

    // 10: 지운 뒤의 메인

    @Test
    fun `많은 일기의 가운데에서 지우면 보던 자리와 줄어든 달력이 그대로이고 아래 일기가 올라온다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            ready("일기 1번")
            // 달력이 먼저 줄고 목록이 움직인다. 끝까지 밀면 하나가 빠진 만큼 목록이 짧아져 자리가 달라지므로 천천히 민다.
            repeat(2) { list.performTouchInput { swipe(Offset(centerX, 300f), Offset(centerX, 20f), 2_000) } }
            compose.waitForIdle()
            val before = listOffset()
            assertTrue(before > 0f)
            val top = (1..20).first { runCatching { entry("일기 ${it}번").assertIsDisplayed() }.isSuccess }
            val place = entry("일기 ${top + 2}번").getUnclippedBoundsInRoot()
            val topPlace = entry("일기 ${top}번").getUnclippedBoundsInRoot()
            longPress("일기 ${top + 2}번")
            button("삭제").performClick()
            waitUntil { !exists("일기 ${top + 2}번") }
            compose.waitForIdle()
            assertEquals(before, listOffset(), 0f)
            assertEquals(topPlace, entry("일기 ${top}번").getUnclippedBoundsInRoot())
            assertEquals(place, entry("일기 ${top + 3}번").getUnclippedBoundsInRoot())
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    fun `하나뿐인 일기를 지우면 일기가 없다고 나오고 달력의 점이 사라진다`() {
        app.addEntry("2027-01-15", "하나뿐인 일기")
        inApp {
            ready("하나뿐인 일기")
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 1개") }
            assertTrue(day("2027년 1월 15일").marks().dot)
            longPress("하나뿐인 일기")
            button("삭제").performClick()
            waitForText(EMPTY)
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 없음") }
            assertFalse(day("2027년 1월 15일").marks().dot)
            assertExpanded()
        }
    }

    // 11, 12: 화면 읽기 기능, 다른 목록

    @Test
    fun `화면 읽기 기능은 일기마다 길게 누르기를 삭제라고 읽고 그 동작으로 그 일기의 창을 연다`() {
        addThree()
        inApp {
            ready("셋째")
            for (text in listOf("첫째", "둘째", "셋째")) {
                assertEquals("삭제", entry(text).fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
                entry(text).performSemanticsAction(SemanticsActions.OnLongClick)
                waitForText(ASK)
                compose.onNode(hasText(text) and inDialog).assertIsDisplayed()
                click(KEEP)
                assertClosed()
            }
        }
    }

    @Test
    fun `검색 결과와 휴지통은 길게 눌러도 창이 뜨지 않고 읽기 화면의 삭제는 전과 같다`() {
        app.addEntry("2027-01-15", "검색할 일기")
        app.addEntry("2027-01-15", "지운 일기")
        check(await { app.store.moveToTrash(uid("지운 일기")) })
        inApp { scenario ->
            openTrash()
            waitForText("지운 일기")
            compose.waitForIdle()
            assertNoLongPress("지운 일기")
            waitForText("되살리기")
            scenario.pressBack()
            waitForText("30일 남음")
            scenario.pressBack()
            waitForHome()

            openSearch()
            editor.performTextInput("검색할")
            waitForText("1개 찾음")
            compose.waitForIdle()
            assertNoLongPress("검색할 일기")
            waitForText("수정")
            click("삭제")
            waitForText(ASK)
            assertEquals("읽기 화면의 창에는 첫 줄이 없다", 3, compose.onAllNodes(keyIsDefined(SemanticsProperties.Text) and inDialog).fetchSemanticsNodes().size)
            button("삭제").performClick()
            waitForNotice(MOVED)
            assertEquals(listOf(30, 30), app.entryRows().map { it.trashDaysLeft })
        }
    }

    // 13: 큰 글자

    @Test
    fun `글자가 가장 크고 화면이 낮아도 질문을 끝까지 보고 두 버튼을 누를 수 있다`() {
        RuntimeEnvironment.setFontScale(2f)
        for (size in listOf("w384dp-h800dp", "w320dp-h480dp", HALF_SCREEN)) {
            RuntimeEnvironment.setQualifiers(size)
            app.addEntry("2027-01-15", "일기 $size")
            inApp {
                compose.waitForIdle()
                // 펼친 달력이 일기를 가리는 낮은 화면에서는 달력을 줄여야 일기가 나온다.
                pager.performTouchInput { swipe(Offset(centerX, bottom - 5), Offset(centerX, bottom - 305), 300) }
                ready("일기 $size")
                fun open() {
                    entry("일기 $size").performSemanticsAction(SemanticsActions.OnLongClick)
                    waitForText(ASK)
                    compose.waitForIdle()
                }
                open()
                assertEquals("$size: 질문이 한눈에 다 보인다", 0f, scrollQuestion(), 0f)
                for (name in listOf("삭제", KEEP)) assertFalse(button(name).assertIsDisplayed().layout().isCut())
                click(KEEP)
                assertClosed()
                open()
                button("삭제").performClick()
                waitForNotice(MOVED)
            }
            assertEquals(30, app.entryRows().last().trashDaysLeft)
        }
    }

    @Test
    fun `질문이 창보다 긴 아주 낮은 화면에서도 밀어서 끝까지 보고 두 버튼을 누를 수 있다`() {
        for (answer in listOf(KEEP, "삭제")) {
            RuntimeEnvironment.setQualifiers("w384dp-h800dp")
            RuntimeEnvironment.setFontScale(1f)
            app.addEntry("2027-01-15", "일기 $answer")
            throughSystemKill(
                before = {
                    ready("일기 $answer")
                    longPress("일기 $answer")
                },
                // 이렇게 낮으면 목록이 가려지므로 창을 띄워 둔 채 화면을 줄인다.
                away = {
                    RuntimeEnvironment.setQualifiers("w320dp-h260dp")
                    RuntimeEnvironment.setFontScale(2f)
                },
            ) {
                waitForText(ASK)
                assertTrue("질문이 창보다 길어야 이 시험이 뜻이 있다", scrollQuestion() > 0f)
                button(answer).assertIsDisplayed().performClick()
                assertClosed()
                if (answer == "삭제") waitForNotice(MOVED)
            }
            assertEquals(if (answer == "삭제") 30 else null, app.entryRows().last().trashDaysLeft)
        }
    }

    // 도구

    /** 창의 글을 끝까지 밀고, 밀 수 있었던 거리를 돌려준다. */
    private fun scrollQuestion(): Float {
        compose.waitForIdle()
        assertFalse(compose.onNodeWithText(ASK).layout().isCut())
        val text = compose.onNode(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and inDialog)
        val range = text.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        repeat(5) { text.performTouchInput { swipe(Offset(centerX, bottom - 2), Offset(centerX, top + 2), 300) } }
        compose.waitForIdle()
        assertEquals("끝까지 밀린다", range.maxValue(), range.value(), 1f)
        return range.maxValue()
    }

    private fun addThree() {
        for (text in listOf("첫째", "둘째", "셋째")) app.addEntry("2027-01-15", text)
    }

    private fun uid(text: String) = app.entryRows().single { it.content == text }.uid

    /** 목록의 일기. 창에 나온 같은 글과 헷갈리지 않는다. */
    private fun entry(text: String) = compose.onNode(hasText(text) and keyIsDefined(SemanticsActions.OnClick) and inList)

    private fun button(name: String) = compose.onNode(hasText(name) and inDialog)

    /** 일기를 읽어 목록이 다 그려질 때까지 기다린다. 그전에는 누를 자리를 알 수 없다. */
    private fun ready(text: String) {
        waitUntil { compose.onAllNodes(hasText(text) and keyIsDefined(SemanticsActions.OnClick) and inList).fetchSemanticsNodes().size == 1 }
        compose.waitForIdle()
    }

    private fun longPress(text: String) {
        entry(text).performTouchInput { longClick(durationMillis = LONG_MILLIS) }
        waitForText(ASK)
        compose.waitForIdle()
    }

    /** 창이 닫혀 있고 기다려도 뜨지 않는다. */
    private fun assertClosed() {
        waitUntil { !exists(ASK) }
        compose.waitForIdle()
        assertFalse(exists(ASK))
        assertEquals(0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    /** 길게 누르면 전처럼 손을 뗄 때 읽기 화면이 열린다. */
    private fun assertNoLongPress(text: String) {
        val row: SemanticsNodeInteraction = compose.onNode(hasText(text, substring = true) and keyIsDefined(SemanticsActions.OnClick) and inList)
        assertFalse(SemanticsActions.OnLongClick in row.fetchSemanticsNode().config)
        row.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(LONG_MILLIS)
        compose.waitForIdle()
        assertFalse(exists(ASK))
        row.performTouchInput { up() }
        compose.waitForIdle()
        assertFalse(exists(ASK))
    }

    private fun MainActivity.pressWidget() = InstrumentationRegistry.getInstrumentation()
        .callActivityOnNewIntent(this, Intent(this, MainActivity::class.java).setAction(WriteWidget.WRITE_TODAY))

    private fun hold() = CompletableDeferred<Unit>().also { gate -> app.store.inOrder { gate.await() } }

    private fun CompletableDeferred<Unit>.letGo() {
        complete(Unit)
        await { app.store.inOrder {}.await() }
    }

    /** 화면 없이 메인의 상태만 시험한다. 안내는 [onNotice]가 모두 받는다. */
    private fun withViewModel(onNotice: (String) -> Unit = { }, test: (HomeViewModel) -> Unit) {
        val notices = Notices { false }
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        scope.launch { notices.flow.collect { onNotice(it.text(app.resources)) } }
        test(HomeViewModel(SavedStateHandle(), app.store, app.time, app.salvage, app.theme, notices))
        scope.cancel()
    }
}

/** 길게 누르기의 진동. 실제로 울리는지는 폰에서 확인한다. */
@RunWith(RobolectricTestRunner::class)
class EntryRowTest {
    @get:Rule(order = 0)
    val mainThread = MainThreadRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    @Test
    fun `길게 누르면 길게 누르기 진동을 한 번만 내고 짧게 누르면 내지 않는다`() {
        val played = mutableListOf<HapticFeedbackType>()
        val haptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                played += hapticFeedbackType
            }
        }
        var clicks = 0
        var longClicks = 0
        compose.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptic) {
                EntryRow(line = false, onClick = { clicks++ }, onLongClick = { longClicks++ }) { Text("일기") }
            }
        }
        compose.onNodeWithText("일기").performClick()
        compose.waitForIdle()
        assertEquals(1 to 0, clicks to longClicks)
        assertEquals(emptyList<HapticFeedbackType>(), played)
        compose.onNodeWithText("일기").performTouchInput { longClick(durationMillis = 2 * LONG_MILLIS) }
        compose.waitForIdle()
        assertEquals(1 to 1, clicks to longClicks)
        assertEquals(listOf(HapticFeedbackType.LongPress), played)
    }
}
