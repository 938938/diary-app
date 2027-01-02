package com.localdiary.app

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.expectValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.localdiary.app.data.BackupEntry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.BackupWriter
import com.localdiary.app.widget.WriteWidget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val TODAY = "2027년 1월 15일 (금)"
private const val SAVE_FAILED = "저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."
private const val MOVED = "일기 저장 파일이 망가져 읽지 못했어요. 망가진 파일은 지우지 않고 보관했어요. 백업 파일이 있으면 복구해 주세요."

/** 위젯으로 들어오기(F5). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class WidgetTest : HomeScreenTest() {
    private val quick get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction()))
    private val file = Uri.parse("content://files/1")
    private val resume = CountDownLatch(1)

    @After
    fun letGo() = resume.countDown()

    /** 홈 화면에 놓은 진짜 위젯을 눌렀을 때 시스템이 받는 인텐트. */
    private val press: Intent by lazy {
        val widgets = shadowOf(AppWidgetManager.getInstance(app))
        widgets.getViewFor(widgets.createWidget(WriteWidget::class.java, R.layout.write_widget)).performClick()
        shadowOf(app).nextStartedActivity
    }

    /** 앱이 켜져 있을 때 위젯을 누른다. 화면이 반응하기를 기다리지 않는다. */
    private fun ActivityScenario<MainActivity>.send(intent: Intent = press) =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(intent)) }

    /** 홈 화면으로 나갔다가 위젯을 누른다. */
    private fun ActivityScenario<MainActivity>.pressWidget() {
        pressHome()
        send()
        moveToState(Lifecycle.State.RESUMED)
    }

    /** 꺼진 앱을 [intent]로 켠다. */
    private fun cold(intent: Intent = press, test: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch<MainActivity>(intent).use(test)
        await { app.store.inOrder {}.await() }
    }

    /** 다른 화면이 다 사라지고 [text]가 적힌 오늘의 새 일기만 있다. */
    private fun waitForToday(text: String = "", date: String = TODAY) {
        waitUntil { onlyEditor() && exists(date) && written() == text }
        compose.waitForIdle()
        assertTrue(onlyEditor())
        assertEquals(text, written())
        assertEquals("글을 맡은 화면은 하나다", 1, app.store.openUids.size)
        assertEquals("작은 창이 남아 있다", 0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    /** 쓰기 화면의 글. 화면이 바뀌는 중이면 묻는 사이에 입력칸이 사라질 수 있어 한 번에 읽는다. */
    private fun written(): String? = compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(hasScrollToIndexAction()))
        .fetchSemanticsNodes().singleOrNull()?.config?.get(SemanticsProperties.EditableText)?.text

    private fun onlyEditor() = hasEditor() && !anyHome() && !exists("수정") &&
        compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().size == 1

    private fun anyHome() = compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()

    /** 한 번 뒤로 가면 오늘이 선택된 메인이다. 화면이 겹쳐 있었다면 메인이 아니다. */
    private fun ActivityScenario<MainActivity>.backToToday(day: String = "2027년 1월 15일") {
        pressBack()
        waitForHome()
        waitUntil { compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().isEmpty() }
        assertEquals(day, selectedDay())
        compose.waitForIdle()
        assertFalse("메인으로 온 뒤 쓰기 화면이 또 열렸다", hasEditor())
        assertEquals("작은 창이 되살아났다", 0, compose.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        assertEquals(emptyList<String>(), app.draftTexts())
        assertEquals(emptySet<String>(), app.store.openUids)
    }

    private fun selectedDay() = compose.onNode(expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNode()
        .config[SemanticsProperties.ContentDescription].single().substringBefore("일") + "일"

    private fun contents() = app.entryRows().map { it.date to it.content }

    private fun hold() = CompletableDeferred<Unit>().also { gate -> app.store.inOrder { gate.await() } }

    private fun type(text: String) {
        waitUntil { compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
        quick.performTextInput(text)
        waitForText("넓게 쓰기")
    }

    // 1, 2: 어디에서 눌러도 오늘의 새 일기

    @Test
    fun `꺼진 앱에서 누르면 오늘의 새 일기가 열리고 뒤로 가면 오늘이 선택된 메인이며 또 뒤로 가면 닫힌다`() {
        app.addEntry("2027-01-15", "이미 있는 오늘 일기")
        cold { scenario ->
            waitForToday()
            assertTrue("키보드", scenario.keyboardRequested())
            scenario.backToToday()
            scenario.pressBack()
            compose.waitForIdle()
            scenario.onActivity { assertTrue(it.isFinishing) }
        }
        assertEquals(listOf("2027-01-15" to "이미 있는 오늘 일기"), contents())
    }

    @Test
    fun `앱이 켜져 있으면 어느 화면이든 닫고 오늘의 새 일기를 연다`() {
        app.addEntry("2027-01-08", "지난 일기")
        app.addEntry("2027-01-08", "지울 일기")
        check(await { app.store.moveToTrash(app.entryRows().last().uid) })
        val before = app.entryRows()
        val read = { click("지난 일기"); waitForText("수정") }
        val places = mapOf<String, () -> Unit>(
            "메인" to { },
            "읽기" to read,
            "읽기의 삭제 창" to { read(); click("삭제"); waitForText("그대로 두기") },
            "검색" to { openSearch() },
            "검색에서 읽기" to {
                openSearch()
                editor.performTextInput("지난")
                waitForText("1개 찾음")
                click("지난 일기")
                waitForText("수정")
            },
            "휴지통" to { openTrash(); waitForText("지울 일기") },
            "휴지통에서 읽기" to { openTrash(); click("지울 일기"); waitForText("되살리기") },
            "백업·복구" to { openBackup() },
            "연·월 창" to { click("2027년 1월"); waitForText("닫기") },
            "메뉴" to {
                compose.onNodeWithContentDescription("메뉴").performClick()
                waitUntil { compose.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
            },
        )
        for ((place, go) in places) for (times in listOf(1, 5)) inApp { scenario ->
            clickDay("2027년 1월 8일")
            waitForText("지난 일기")
            go()
            if (times == 1) scenario.pressWidget() else repeat(times) { scenario.send() }
            waitForToday()
            assertEquals(place, 0, compose.onAllNodes(isPopup()).fetchSemanticsNodes().size)
            editor.performTextInput("$place ${times}번")
            scenario.backToToday()
            assertEquals(0, compose.onAllNodes(isPopup()).fetchSemanticsNodes().size)
        }
        assertEquals(before, app.entryRows().take(2))
        assertEquals(places.keys.flatMap { listOf("2027-01-15" to "$it 1번", "2027-01-15" to "$it 5번") }, contents().drop(2))
    }

    @Test
    fun `장면마다 다시 눌러도 쓰기 화면은 하나만 열린다`() = inApp { scenario ->
        frameByFrame {
            repeat(60) {
                scenario.send()
                nextFrame()
            }
        }
        waitForToday()
        scenario.backToToday()
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `다른 화면이 사라지는 동안 그 화면의 작은 창이 새 화면을 가리지 않는다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        putFile(entry(1, "가"))
        for ((window, go) in mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
            "그대로 두기" to { click("오늘 일기"); click("삭제") },
            "합치기" to { openBackup(); it.import() },
            "닫기" to { click("2027년 1월") },
        )) inApp { scenario ->
            go(scenario)
            waitForText(window)
            frameByFrame {
                scenario.send()
                var frames = 0
                while (exists(window)) {
                    assertTrue("$window: 창이 닫히지 않는다", frames++ < 10)
                    nextFrame()
                }
                framesUntil { assertFalse(window, exists(window)); hasEditor() }
            }
            waitForToday()
            app.backup.dismiss()
        }
    }

    // 3: 쓰던 글

    @Test
    fun `다른 일기를 쓰던 중이면 먼저 저장하고 오늘의 새 일기를 연다`() {
        app.addEntry("2027-01-15", "오늘의 옛 일기")
        inApp { scenario ->
            openEdit("오늘의 옛 일기")
            editor.performTextInput(" 고침")
            scenario.pressWidget()
            waitForToday()
            assertEquals(listOf("2027-01-15" to "오늘의 옛 일기 고침"), contents())
            scenario.backToToday()

            clickDay("2027년 1월 8일")
            click("1월 8일 일기 쓰기")
            waitUntil { hasEditor() }
            editor.performTextInput("8일의 새 일기")
            repeat(3) { scenario.send() }
            waitForToday()
            assertEquals("2027-01-08" to "8일의 새 일기", contents().last())
            scenario.backToToday()
        }
        assertEquals(2, app.entryRows().size)
    }

    @Test
    fun `쓰던 글을 저장하지 못하면 그 화면과 글이 그대로 있고 다시 누르면 된다`() {
        app.addEntry("2027-01-15", "원래 일기")
        inApp { scenario ->
            openEdit("원래 일기")
            editor.performTextInput(" 고침")
            app.breakEntryWrites()
            repeat(2) {
                scenario.pressWidget()
                waitForNotice(SAVE_FAILED)
                compose.waitForIdle()
                assertEquals("원래 일기 고침", editor.text())
                assertEquals(1, app.store.openUids.size)
            }
            app.repairEntryWrites()
            assertEquals(listOf("원래 일기"), app.entryRows().map { it.content })
            scenario.send()
            waitForToday()
            assertEquals(listOf("원래 일기 고침"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `쓰기 화면의 버리기 창과 날짜 창이 열려 있으면 닫고 다른 일기는 저장한다`() {
        app.addEntry("2027-01-15", "원래 일기")
        for ((window, open) in mapOf("계속 쓰기" to { click("취소") }, "닫기" to { click(TODAY) })) inApp { scenario ->
            val before = app.entryRows().first().content
            openEdit(before)
            editor.performTextInput("+")
            // 저장하지 못하면 창이 안내를 가리지 않는다.
            open()
            waitForText(window)
            app.breakEntryWrites()
            scenario.send()
            waitForNotice(SAVE_FAILED)
            waitUntil { !exists(window) }
            assertEquals("$before+", editor.text())
            app.repairEntryWrites()

            open()
            waitForText(window)
            scenario.pressWidget()
            waitForToday()
            assertEquals("$before+", app.entryRows().single().content)
            scenario.backToToday()
        }
    }

    // 4: 오늘의 새 일기를 쓰던 중, 바로 입력칸

    @Test
    fun `오늘의 새 일기를 쓰던 중이면 글이 그대로 있고 화면이 쌓이지 않는다`() = inApp { scenario ->
        openNewEntry()
        scenario.pressWidget()
        waitForToday()
        editor.performTextInput("쓰던 글")
        val uid = app.store.openUids
        repeat(5) { scenario.send() }
        scenario.pressWidget()
        waitForToday("쓰던 글")
        for ((window, open) in mapOf("계속 쓰기" to { click("취소") }, "닫기" to { click(TODAY) })) {
            open()
            waitForText(window)
            scenario.send()
            waitUntil { !exists(window) }
            waitForToday("쓰던 글")
        }
        assertEquals(uid, app.store.openUids)
        assertEquals(emptyList<Row>(), app.entryRows())
        scenario.backToToday()
        assertEquals(listOf("2027-01-15" to "쓰던 글"), contents())
    }

    @Test
    fun `새 일기의 날짜를 옮겼으면 옮긴 날짜로 저장하고 오늘로 옮긴 것은 그대로 둔다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("어제로 옮긴 글")
        click(TODAY)
        waitForText("닫기")
        compose.onNode(hasContentDescription("2027년 1월 14일", substring = true) and hasAnyAncestor(isDialog())).performClick()
        waitForText("2027년 1월 14일 (목)")
        scenario.send()
        waitForToday()
        assertEquals(listOf("2027-01-14" to "어제로 옮긴 글"), contents())
        scenario.backToToday()
        clickDay("2027년 1월 8일")
        click("1월 8일 일기 쓰기")
        waitUntil { hasEditor() }
        editor.performTextInput("오늘로 옮긴 글")
        click("2027년 1월 8일 (금)")
        waitForText("닫기")
        compose.onNode(hasContentDescription("2027년 1월 15일", substring = true) and hasAnyAncestor(isDialog())).performClick()
        waitForText(TODAY)
        scenario.send()
        waitForToday("오늘로 옮긴 글")
    }

    @Test
    fun `바로 입력칸의 글은 쓰던 날짜의 일기 하나로 저장되고 빈 오늘 쓰기가 열린다`() {
        for (times in listOf(1, 5)) for (asking in listOf(false, true)) inApp { scenario ->
            clickDay("2027년 1월 8일")
            type("바로 쓴 글 $times $asking")
            if (asking) {
                click("취소")
                waitForText("계속 쓰기")
            }
            if (times == 1) scenario.pressWidget() else repeat(times) { scenario.send() }
            waitForToday()
            assertEquals("2027-01-08" to "바로 쓴 글 $times $asking", contents().last())
            scenario.backToToday()
            assertEquals("", quick.text())
        }
        assertEquals(4, app.entryRows().size)
    }

    @Test
    fun `바로 입력칸의 글을 저장하지 못하면 메인에 글과 날짜가 그대로 있다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        type("저장되지 않은 글")
        click("2027년 1월")
        waitForText("닫기")
        app.breakEntryWrites()
        scenario.pressWidget()
        waitForNotice(SAVE_FAILED)
        compose.waitForIdle()
        assertFalse(hasEditor())
        assertFalse("창이 안내를 가린다", exists("닫기"))
        assertEquals("저장되지 않은 글", quick.text())
        assertEquals("2027년 1월 8일", selectedDay())
        app.repairEntryWrites()
        scenario.send()
        waitForToday()
        assertEquals(listOf("2027-01-08" to "저장되지 않은 글"), contents())
    }

    @Test
    fun `넓게 쓰기로 넘어가는 중이면 오늘 글은 그대로 이어지고 다른 날짜의 글은 저장된 뒤 오늘 쓰기가 열린다`() {
        for (held in listOf(true, false)) for (today in listOf(true, false)) inApp { scenario ->
            val text = "넘기던 글 $held $today"
            if (!today) clickDay("2027년 1월 8일")
            type(text)
            frameByFrame {
                val gate = if (held) hold() else null
                pressing("넓게 쓰기")()
                repeat(3) { scenario.send() }
                gate?.complete(Unit)
                repeat(5) { nextFrame(); scenario.send() }
            }
            waitForToday(if (today) text else "")
            scenario.backToToday()
            assertEquals((if (today) "2027-01-15" else "2027-01-08") to text, contents().last())
        }
        assertEquals(4, app.entryRows().size)
    }

    @Test
    fun `넓게 쓰기에서 막 돌아온 메인에서 눌러도 열린다`() = inApp { scenario ->
        type("넓게 쓴 글")
        frameByFrame {
            pressing("넓게 쓰기")()
            framesUntil { hasEditor() && anyHome() }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            framesUntil { !hasEditor() || app.entryRows().isNotEmpty() }
            repeat(3) { nextFrame() }
            scenario.send()
        }
        waitForToday()
        scenario.backToToday()
        assertEquals(listOf("넓게 쓴 글"), app.entryRows().map { it.content })
    }

    // 읽는 중, 저장하는 중

    @Test
    fun `쓰기 화면이 글을 읽는 중이면 읽은 뒤 저장하고 오래 걸리면 먼저 오늘 쓰기로 간다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val uid = app.entryRows().single().uid
        for (slow in listOf(false, true)) inApp { scenario ->
            click(app.entryRows().single().content)
            waitForText("수정")
            check(await { app.store.putDraft(uid, LocalDate.of(2027, 1, 15), "고치다 만 글 $slow") })
            val gate = hold()
            click("수정")
            waitUntil { compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().size == 1 && !exists("수정") }
            scenario.send()
            compose.waitForIdle()
            if (slow) {
                passTime(1_100)
                compose.waitForIdle()
                scenario.send()
            }
            gate.complete(Unit)
            waitForToday()
            assertEquals(listOf("고치다 만 글 $slow"), app.entryRows().map { it.content })
            scenario.backToToday()
        }
    }

    @Test
    fun `저장하거나 버리는 중에 누르면 끝난 뒤에 오늘의 새 일기가 열린다`() {
        for (place in listOf("쓰기 화면", "입력칸")) for (button in listOf("저장", "버리기")) inApp { scenario ->
            val text = "$place $button"
            if (place == "쓰기 화면") {
                openNewEntry()
                editor.performTextInput(text)
            } else {
                type(text)
            }
            compose.waitForIdle()
            if (button == "버리기") {
                click("취소")
                waitForText(button)
            }
            val gate = hold()
            pressing(button)()
            repeat(3) { scenario.send() }
            compose.waitForIdle()
            gate.complete(Unit)
            waitForToday()
            scenario.backToToday()
        }
        assertEquals(listOf("쓰기 화면 저장", "입력칸 저장"), app.entryRows().map { it.content })
    }

    @Test
    fun `저장하는 중에 눌렀는데 저장하지 못하면 글이 그대로 있다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("저장되지 않은 글")
        compose.waitForIdle()
        app.breakEntryWrites()
        val gate = hold()
        pressing("저장")()
        scenario.send()
        gate.complete(Unit)
        waitForNotice(SAVE_FAILED)
        waitForToday("저장되지 않은 글")
        app.repairEntryWrites()
        scenario.backToToday()
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `저장하거나 버린 뒤 키보드가 내려가기를 기다리는 사이에 누르면 오늘의 새 일기가 열린다`() {
        for (way in listOf("위젯을 또 누름", "저장", "버리기")) for (times in listOf(1, 3)) inApp { scenario ->
            openNewEntry()
            editor.performTextInput("$way $times")
            if (way == "위젯을 또 누름") {
                click(TODAY)
                waitForText("닫기")
                compose.onNode(hasContentDescription("2027년 1월 14일", substring = true) and hasAnyAncestor(isDialog())).performClick()
                waitForText("2027년 1월 14일 (목)")
            }
            if (way == "버리기") {
                click("취소")
                waitForText(way)
            }
            scenario.keyboardHeight(300)
            frameByFrame {
                if (way == "위젯을 또 누름") scenario.send() else pressing(way)()
                // 키보드를 내리라고 한 것은 저장하거나 버리는 일이 끝났다는 뜻이다.
                waitForHide(scenario)
                repeat(times) {
                    nextFrame()
                    assertTrue("$way: 아직 닫히지 않은 때에 눌러야 한다", hasEditor() && !anyHome())
                    scenario.send()
                }
                repeat(2) { nextFrame() }
                scenario.keyboardHeight(0)
            }
            waitForToday()
            scenario.backToToday()
        }
        assertEquals(
            listOf("2027-01-14" to "위젯을 또 누름 1", "2027-01-14" to "위젯을 또 누름 3", "2027-01-15" to "저장 1", "2027-01-15" to "저장 3"),
            contents(),
        )
    }

    @Test
    fun `저장하거나 버리는 사이에 시스템이 앱을 끝냈고 위젯을 눌러 되살려도 오늘의 새 일기가 열린다`() {
        for (way in listOf("저장", "버리기")) {
            val gate = CompletableDeferred<Unit>()
            throughSystemKill(
                before = {
                    openNewEntry()
                    editor.performTextInput("$way 누른 글")
                    letDraftRun()
                    if (way == "버리기") click("취소")
                    waitForText(way)
                    app.store.inOrder { gate.await() }
                    click(way)
                },
                away = {
                    gate.complete(Unit)
                    await { app.store.inOrder {}.await() }
                },
                restoring = { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(press)) },
            ) { waitForToday() }
        }
        assertEquals(listOf("저장 누른 글"), app.entryRows().map { it.content })
    }

    @Test
    fun `글을 읽는 사이에 나가기를 먼저 눌렀으면 그 뒤에 누른 위젯을 따른다`() = inApp { scenario ->
        val gate = hold()
        click("오늘 일기 쓰기")
        waitUntil { !anyHome() }
        scenario.pressBack()
        scenario.send()
        gate.complete(Unit)
        waitForToday()
        scenario.backToToday()
    }

    @Test
    fun `글을 읽는 사이에 위젯을 누르고 나서 나가기를 누르면 메인에 머문다`() = inApp { scenario ->
        val gate = hold()
        click("오늘 일기 쓰기")
        waitUntil { !anyHome() }
        scenario.send()
        compose.waitForIdle()
        scenario.pressBack()
        gate.complete(Unit)
        waitForHome()
        compose.waitForIdle()
        assertFalse(hasEditor())
    }

    // 5, 6, 7: 날짜와 다시 열기

    @Test
    fun `다음 날 누르면 누른 날의 새 일기가 열리고 전날 쓰던 글은 전날 일기가 된다`() {
        press // 위젯은 15일에 만들었다.
        fun ActivityScenario<MainActivity>.pressNextDay() {
            pressHome()
            app.clock.set("2027-01-16T08:00")
            send()
            moveToState(Lifecycle.State.RESUMED)
            waitForToday(date = "2027년 1월 16일 (토)")
            backToToday("2027년 1월 16일")
            app.clock.set("2027-01-15T09:00")
        }
        inApp { it.pressNextDay() }
        inApp { scenario ->
            openNewEntry()
            scenario.pressNextDay()
        }
        assertEquals(emptyList<Row>(), app.entryRows())
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("쓰기 화면의 글")
            scenario.pressNextDay()
        }
        inApp { scenario ->
            type("입력칸의 글")
            scenario.pressNextDay()
        }
        assertEquals(listOf("2027-01-15" to "쓰기 화면의 글", "2027-01-15" to "입력칸의 글"), contents())
        // 보고 있는 중에 날짜가 바뀌었고 화면은 아직 그것을 모른다.
        inApp { scenario ->
            app.clock.set("2027-01-16T08:00")
            scenario.send()
            waitForToday(date = "2027년 1월 16일 (토)")
            scenario.backToToday("2027년 1월 16일")
            waitForText("1월 16일 (토) · 오늘")
        }
        cold { waitForToday(date = "2027년 1월 16일 (토)") }
    }

    @Test
    fun `위젯으로 연 뒤 화면이 다시 만들어지거나 최근 앱 목록에서 열어도 쓰기 화면이 또 열리지 않는다`() {
        cold { scenario ->
            waitForToday()
            editor.performTextInput("쓰던 글")
            scenario.recreate()
            waitForToday("쓰던 글")
            scenario.backToToday()
            scenario.recreate()
            waitForHome()
            compose.waitForIdle()
            assertFalse(hasEditor())
        }
        cold(Intent(press).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)) {
            waitForHome()
            compose.waitForIdle()
            assertFalse(hasEditor())
        }
    }

    @Test
    fun `위젯으로 연 앱을 시스템이 끝냈다가 되살려도 쓰기 화면이 또 열리지 않는다`() {
        val first = Robolectric.buildActivity(MainActivity::class.java, Intent(press)).setup()
        waitForToday()
        compose.runOnUiThread { first.get().onBackPressedDispatcher.onBackPressed() }
        waitForHome()
        val state = Bundle()
        first.pause().stop().saveInstanceState(state).destroy()
        // 시스템은 처음 켠 인텐트를 그대로 다시 준다.
        val next = Robolectric.buildActivity(MainActivity::class.java, Intent(press)).setup(state)
        waitForHome()
        compose.waitForIdle()
        assertFalse(hasEditor())
        next.pause().stop().destroy()
        await { app.store.inOrder {}.await() }
    }

    @Test
    fun `시스템이 앱을 끝낸 뒤 눌러도 쓰던 글을 지키고 오늘의 새 일기가 열린다`() {
        fun again(before: () -> Unit, after: () -> Unit) = throughSystemKill(
            before = { before() },
            // 시스템은 되살린 화면이 글을 읽기 전에 누른 것을 알린다.
            restoring = { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(press)) },
        ) { after() }
        again({ openBackup() }) { waitForToday() }
        again({ openNewEntry(); editor.performTextInput("오늘 쓰던 글") }) { waitForToday("오늘 쓰던 글") }
        assertEquals(emptyList<Row>(), app.entryRows())
        again({ clickDay("2027년 1월 8일"); click("1월 8일 일기 쓰기"); waitUntil { hasEditor() }; editor.performTextInput("8일 글") }) { waitForToday() }
        again({ clickDay("2027년 1월 9일"); type("입력칸의 글") }) { waitForToday() }
        // 오늘 쓰던 글은 그 앱이 닫힌 뒤 다음에 켤 때 일기가 됐다.
        assertEquals(
            listOf("2027-01-15" to "오늘 쓰던 글", "2027-01-08" to "8일 글", "2027-01-09" to "입력칸의 글"),
            contents(),
        )
    }

    @Test
    fun `꺼진 앱에 쓰다 만 글이 있으면 일기로 저장된 뒤 오늘 쓰기가 열린다`() {
        check(await { app.store.putDraft("left", LocalDate.of(2027, 1, 14), "쓰다 만 글") })
        cold { scenario ->
            waitForToday()
            assertEquals(listOf("2027-01-14" to "쓰다 만 글"), contents())
            scenario.backToToday()
        }
    }

    @Test
    fun `손상 안내 창은 오늘 쓰기가 열리는 동안 닫혀 있고 다시 깜빡이지 않는다`() {
        app.diaryFile.parentFile!!.mkdirs()
        app.diaryFile.writeText("쓰레기")
        inApp { scenario ->
            waitForText(MOVED)
            frameByFrame {
                scenario.send()
                val seen = mutableListOf<Boolean>()
                framesUntil { seen += exists(MOVED); hasEditor() }
                assertEquals("$seen", seen.dropWhile { it }.size, seen.count { !it })
            }
            waitForToday()
        }
    }

    @Test
    fun `손상 안내 창이 떠 있어도 바로 쓸 수 있고 안내는 돌아왔을 때 다시 나온다`() {
        app.diaryFile.parentFile!!.mkdirs()
        app.diaryFile.writeText("쓰레기")
        cold { scenario ->
            waitForToday()
            scenario.pressBack()
            waitForText(MOVED)
            scenario.send()
            waitForToday()
            editor.performTextInput("새 파일에 쓴 글")
            scenario.pressBack()
            waitForText(MOVED)
            click("확인")
            waitUntil { !exists(MOVED) }
            waitForText("새 파일에 쓴 글")
        }
        assertEquals(1, app.entryRows().size)
    }

    // 백업과 복구

    @Test
    fun `백업하는 중에 눌러도 끝까지 가고 돌아오면 결과가 보인다`() {
        app.addEntry("2027-01-15", "일기")
        app.backupFiles.write = { uri ->
            check(resume.await(20, TimeUnit.SECONDS))
            app.backupFiles.defaultWrite(uri)
        }
        inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText("백업 파일 만들기").isEnabled() }
            click("백업 파일 만들기")
            scenario.choose()
            waitForText("백업하는 중이에요.")
            scenario.pressWidget()
            waitForToday()
            editor.performTextInput("백업하는 사이에 쓴 글")
            scenario.backToToday()
            openBackup()
            waitForText("백업하는 중이에요.")
            resume.countDown()
            waitForText("일기 1개를 백업했어요.")
            assertTrue(file in app.backupFiles.contents)
        }
        assertEquals(mapOf("일기" to 1, "백업하는 사이에 쓴 글" to 0), app.entryRows().associate { it.content to it.backedUp })
    }

    @Test
    fun `복구하는 중에 나와서 옛 일기를 고쳐도 복구한 최신 글 위에서 고치고 돌아오면 결과가 보인다`() {
        addOld()
        putFile(entry(1, "파일의 최신 글", updatedAt = 9))
        inApp { scenario ->
            openBackup()
            scenario.import()
            waitForText("합치기")
            val gate = hold()
            click("합치기")
            waitForText("복구하는 중이에요.")
            scenario.send()
            // 글을 읽을 차례가 복구 뒤라 아직 쓸 수 없다. 오늘의 새 일기이므로 누르고 또 눌러도 그대로다.
            waitUntil { !exists("복구하는 중이에요.") && !anyHome() }
            scenario.send()
            scenario.pressBack()
            passTime(1_100)
            waitForHome()
            click("폰의 옛 글")
            waitForText("수정")
            waitUntil { !anyHome() }
            click("수정")
            compose.waitForIdle()
            gate.complete(Unit)
            waitUntil { hasEditor() }
            assertEquals("파일의 최신 글", editor.text())
            scenario.pressBack()
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitForHome()
            openBackup()
            waitForText("새로 추가 0개, 최신 내용으로 바뀜 1개, 휴지통에서 되살림 0개, 그대로 0개")
        }
        assertEquals("파일의 최신 글" to 9L, app.entryRows().single().let { it.content to it.updatedAt })
    }

    @Test
    fun `합치기를 누른 바로 그 순간에 연 옛 일기도 복구한 뒤의 글이다`() {
        addOld()
        putFile(entry(1, "파일의 최신 글", updatedAt = 9))
        app.backup.check(file)
        waitUntil { app.backup.state.value is BackupState.Confirm }
        // 다른 스레드가 모두 바빠 합치는 일이 늦게 시작되는 폰을 흉내 낸다.
        val busy = CountDownLatch(64)
        repeat(64) {
            CoroutineScope(Dispatchers.IO).launch {
                busy.countDown()
                resume.await(20, TimeUnit.SECONDS)
            }
        }
        check(busy.await(20, TimeUnit.SECONDS))
        app.backup.restore()
        val opening = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
            app.store.startWriting(id(1), null) {}
        }
        resume.countDown()
        val writing = await { opening.await() }!!
        assertEquals("파일의 최신 글", writing.text)
        await { writing.save() }
        waitUntil { app.backup.state.value is BackupState.Restored }
        assertEquals("파일의 최신 글" to 9L, app.entryRows().single().let { it.content to it.updatedAt })
    }

    @Test
    fun `합칠지 묻는 중에 누르면 아무것도 바뀌지 않고 돌아오면 다시 묻는다`() {
        putFile(entry(1, "가"))
        inApp { scenario ->
            openBackup()
            scenario.import()
            waitForText("합치기")
            scenario.pressWidget()
            waitForToday()
            assertEquals(emptyList<Row>(), app.entryRows())
            scenario.backToToday()
            openBackup()
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
        }
    }

    @Test
    fun `파일 창이 떠 있을 때 누르면 취소한 것과 같고 그 뒤에 백업할 수 있다`() {
        app.addEntry("2027-01-15", "일기")
        // 시스템은 파일 창을 닫으며 취소를 알린다. 폰에 따라 알림이 위젯보다 늦게 오거나 오지 않을 수 있다.
        for (cancel in listOf("먼저", "나중에", "없음")) inApp { scenario ->
            openBackup()
            waitUntil { compose.onNodeWithText("백업 파일 만들기").isEnabled() }
            click("백업 파일 만들기")
            compose.waitForIdle()
            lateinit var request: Intent
            scenario.onActivity { request = shadowOf(it).nextStartedActivityForResult.intent }
            fun answer() = scenario.onActivity { shadowOf(it).receiveResult(request, Activity.RESULT_CANCELED, null) }
            if (cancel == "먼저") answer()
            scenario.pressWidget()
            if (cancel == "나중에") answer()
            waitForToday()
            scenario.backToToday()
            assertEquals(BackupState.Idle, app.backup.state.value)
            assertEquals(emptySet<Uri>(), app.backupFiles.contents.keys)
            openBackup()
            waitUntil { compose.onNodeWithText("백업 파일 만들기").isEnabled() }
            click("백업 파일 만들기")
            scenario.choose()
            waitForText("일기 1개를 백업했어요.")
            app.backupFiles.contents.clear()
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `보내기 창이 떠 있을 때 누르면 오늘의 새 일기가 열리고 뒤로 가면 메인, 또 가면 닫힌다`() {
        app.addEntry("2027-01-15", "일기")
        // 창이 막 뜨는 중이거나 이미 앱을 가렸다.
        for (covered in listOf(false, true)) inApp { scenario ->
            clickDay("2027년 1월 8일")
            openBackup()
            waitUntil { compose.onNodeWithText("백업 파일 만들기").isEnabled() }
            click("백업 파일 만들기")
            scenario.choose()
            click("다른 앱으로 보내기")
            compose.waitForIdle()
            scenario.onActivity { assertEquals(Intent.ACTION_CHOOSER, shadowOf(it).nextStartedActivity.action) }
            val last = app.settings.lastBackupAt()

            // 앱 아이콘을 눌러 메인이 하나 더 쌓이면 바로 닫힌다.
            val stacked = Robolectric.buildActivity(MainActivity::class.java, icon())
            shadowOf(stacked.get()).setIsTaskRoot(false)
            stacked.create()
            assertTrue(stacked.get().isFinishing)
            stacked.destroy()

            if (covered) scenario.pressWidget() else scenario.send()
            waitForToday()
            scenario.backToToday()
            assertEquals(last, app.settings.lastBackupAt())
            // 그 사이에 쓴 일기가 빠진 사본을 새 백업인 줄 알고 보내지 않게 한다.
            openBackup()
            waitUntil { compose.onNodeWithText("백업 파일 만들기").isEnabled() }
            assertFalse(exists("다른 앱으로 보내기") || exists("일기 1개를 백업했어요."))
            scenario.pressBack()
            waitForHome()
            scenario.pressBack()
            scenario.onActivity { assertTrue("앱이 닫히지 않는다", it.isFinishing) }
        }
        assertEquals(listOf("2027-01-15" to "일기"), contents())
    }

    // 앱 아이콘으로 다시 열기

    /** 홈 화면의 앱 아이콘이 보내는 인텐트. */
    private fun icon() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClass(app, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    @Test
    fun `파일 창 위에 하나 더 쌓인 메인은 아무 일도 시작하지 않고 닫힌다`() {
        check(await { app.store.putDraft("left", LocalDate.of(2027, 1, 14), "쓰다 만 글") })
        val checked = app.trashCheckedOnDisk()
        val stacked = Robolectric.buildActivity(MainActivity::class.java, icon())
        shadowOf(stacked.get()).setIsTaskRoot(false)
        stacked.create()
        assertTrue(stacked.get().isFinishing)
        compose.waitForIdle()
        await { app.store.inOrder {}.await() }
        assertEquals("남은 글을 건드렸다", listOf("쓰다 만 글"), app.draftTexts())
        assertEquals(emptyList<Row>(), app.entryRows())
        assertEquals(checked, app.trashCheckedOnDisk())
        assertEquals("화면을 만들었다", 0, stacked.get().findViewById<ViewGroup>(android.R.id.content).childCount)
        // 시스템은 onCreate에서 닫은 화면을 보여주지 않고 바로 없앤다.
        stacked.destroy()
    }

    @Test
    fun `앱 아이콘, 위젯, 다른 앱에서 평소처럼 켜면 닫히지 않는다`() {
        val ways = listOf(
            icon() to true,
            Intent(press) to true,
            // 아래에 다른 화면이 있다. 위젯은 쓰기를 열어야 하고, 다른 앱이 자기 작업 안에서 켠 것은 닫으면 앱을 열 수 없다.
            Intent(press) to false,
            icon().setFlags(0) to false,
            Intent().setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to false,
        )
        for ((intent, root) in ways) {
            val activity = Robolectric.buildActivity(MainActivity::class.java, intent)
            shadowOf(activity.get()).setIsTaskRoot(root)
            activity.setup()
            assertFalse("$intent", activity.get().isFinishing)
            if (intent.action == WriteWidget.WRITE_TODAY) waitForToday() else waitForHome()
            activity.pause().stop().destroy()
            await { app.store.inOrder {}.await() }
        }
    }

    // 다른 앱이 보낸 인텐트

    @Test
    fun `다른 앱이 보낸 이상한 인텐트로 켜도 멈추지 않고 메인이 열린다`() {
        val link = "android-app://androidx.navigation"
        val strange = listOf(
            Intent(Intent.ACTION_VIEW, Uri.parse("$link/write/x?newDate=날짜가아님")),
            Intent(Intent.ACTION_VIEW, Uri.parse("$link/read/없는일기")),
            Intent().putExtra("android-support-nav:controller:deepLinkIds", intArrayOf("$link/write/{uid}?newDate={newDate}".hashCode())),
            Intent().putExtra("android-support-nav:controller:deepLinkIds", "글자"),
            Intent("모르는 동작").setType("text/plain").putExtra(Intent.EXTRA_TEXT, "x".repeat(100_000)),
        )
        for (intent in strange) for (flags in listOf(0, Intent.FLAG_ACTIVITY_NEW_TASK)) {
            val sent = Intent(intent).setClass(app, MainActivity::class.java).addFlags(flags)
            val activity = Robolectric.buildActivity(MainActivity::class.java, sent).setup()
            waitForHome()
            compose.waitForIdle()
            assertTrue("$intent", anyHome() && !hasEditor() && !exists("수정"))
            assertFalse("$intent", activity.get().isFinishing)
            activity.pause().stop().destroy()
            await { app.store.inOrder {}.await() }
        }
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `쓰는 중에 이상한 인텐트가 와도 화면과 글이 그대로다`() = inApp { scenario ->
        clickDay("2027년 1월 8일")
        click("1월 8일 일기 쓰기")
        waitUntil { hasEditor() }
        editor.performTextInput("쓰던 글")
        for (intent in listOf(
            Intent(),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            Intent(Intent.ACTION_VIEW, Uri.parse("android-app://androidx.navigation/write/x?newDate=y")),
        )) {
            scenario.send(intent)
            compose.waitForIdle()
            assertEquals("쓰던 글", editor.text())
        }
        // 덧붙인 것이 있어도 위젯을 누른 것과 똑같다.
        scenario.send(Intent(WriteWidget.WRITE_TODAY, Uri.parse("content://x/y")).putExtra("newDate", "1900-01-01"))
        waitForToday()
        scenario.backToToday()
        assertEquals(listOf("2027-01-08" to "쓰던 글"), contents())
    }

    // 도구

    private fun id(number: Int) = "00000000-0000-4000-8000-%012d".format(number)

    private fun entry(number: Int, content: String, updatedAt: Long = 1) =
        BackupEntry(id(number), LocalDate.of(2027, 1, 15), content, 1, updatedAt, false)

    /** 백업 파일의 첫 일기와 같은 일기의 더 오래된 글. */
    private fun addOld() = app.database.openHelper.writableDatabase.execSQL(
        "INSERT INTO entries VALUES (NULL, ?, '2027-01-15', '폰의 옛 글', 1, 2, NULL, 0)", arrayOf<Any?>(id(1)),
    )

    private fun putFile(vararg entries: BackupEntry) {
        val out = ByteArrayOutputStream()
        BackupWriter(out, 1_800_016_200_000).apply { entries.forEach(::add) }.finish()
        app.backupFiles.contents[file] = out.toByteArray()
    }

    private fun ActivityScenario<MainActivity>.choose() {
        compose.waitForIdle()
        onActivity {
            val request = shadowOf(it).nextStartedActivityForResult.intent
            shadowOf(it).receiveResult(request, Activity.RESULT_OK, Intent().setData(file))
        }
    }

    private fun ActivityScenario<MainActivity>.import() {
        click("백업 파일에서 복구하기")
        choose()
    }
}
