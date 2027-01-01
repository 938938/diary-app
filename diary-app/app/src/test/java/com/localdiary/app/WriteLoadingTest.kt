package com.localdiary.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import java.time.LocalDate

private const val LEFTOVER_FAILED = "쓰다 만 일기를 저장하지 못했어요. 글은 지우지 않았고, 앱을 다시 열 때 또 저장해 볼게요."

/** 쓰기 화면이 나타났지만 글을 아직 읽지 못했을 때 나가기. 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class WriteLoadingTest : HomeScreenTest() {
    private val waysOut = mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
        "뒤로 가기" to { it.pressBack() },
        "화살표" to { compose.onNodeWithContentDescription("뒤로 가기").performClick() },
    )

    @Test
    fun `넓게 쓴 글을 읽는 사이에 나가면 읽은 뒤 저장하고 나간다`() {
        for ((name, leave) in waysOut) inApp { scenario ->
            val gate = widenWhileBusy("$name 전에 쓴 글")
            // 여러 번 눌러도 한 번 나가는 것과 같다.
            repeat(2) { leave(scenario) }
            compose.waitForIdle()
            assertTrue("$name: 저장하기 전에 닫혔다", writeScreenShown())
            frameByFrame {
                gate.complete(Unit)
                framesUntil {
                    assertFalse("$name: 나가는 중에 입력칸이 나와 키보드가 올라온다", hasEditor())
                    exists("오늘 일기 쓰기")
                }
            }
            waitForHome()
            waitForNotice("저장했어요.")
            waitForText("$name 전에 쓴 글")
            assertFalse(scenario.keyboardRequested())
            assertEquals(1, app.entryRows().count { it.content == "$name 전에 쓴 글" })
            assertEquals(emptyList<String>(), app.draftTexts())
            assertEquals(emptySet<String>(), app.store.openUids)
        }
        assertEquals(2, app.entryRows().size)
    }

    @Test
    fun `읽은 뒤 저장하지 못하면 나가지 않고 글을 보여준다`() = inApp { scenario ->
        val gate = widenWhileBusy("저장되지 않은 글")
        scenario.pressBack()
        app.breakEntryWrites()
        gate.complete(Unit)
        waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        waitUntil { hasEditor() }
        assertEquals("저장되지 않은 글", editor.text())
        app.repairEntryWrites()
        editor.performTextInput(" 더")
        click("저장")
        waitForHome()
        assertEquals(listOf("저장되지 않은 글 더"), app.entryRows().map { it.content })
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `읽지 못하면 알리고 닫으며 글은 다음에 켤 때 일기가 된다`() {
        inApp { scenario ->
            val gate = widenWhileBusy("읽지 못한 글")
            scenario.pressBack()
            app.breakReads("drafts")
            gate.complete(Unit)
            waitForNotice("일기를 불러오지 못했어요.")
            waitForHome()
            app.repairReads("drafts")
            assertEquals(emptyList<Row>(), app.entryRows())
            assertEquals(listOf("읽지 못한 글"), app.draftTexts())
        }
        inApp { waitForText("읽지 못한 글") }
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `읽는 데 1초가 넘게 걸리면 먼저 나가고 저장은 이어서 한 뒤 날짜와 함께 알린다`() {
        for ((name, leave) in waysOut) inApp { scenario ->
            val gate = widenWhileBusy("$name 오래 걸린 글")
            leave(scenario)
            compose.waitForIdle()
            passTime(900)
            compose.waitForIdle()
            assertTrue("$name: 너무 일찍 닫혔다", writeScreenShown())
            passTime(200)
            waitForHome()
            waitUntil { !writeScreenShown() }
            assertEquals("아직 저장하지 못했다", 0, app.entryRows().count { it.content == "$name 오래 걸린 글" })
            gate.complete(Unit)
            waitForNotice("1월 15일 일기로 저장했어요.")
            waitForText("$name 오래 걸린 글")
            assertEquals(1, app.entryRows().count { it.content == "$name 오래 걸린 글" })
            assertEquals(emptyList<String>(), app.draftTexts())
            assertEquals(emptySet<String>(), app.store.openUids)
        }
    }

    @Test
    fun `먼저 나간 뒤 저장하지 못하면 알리고 글은 다음에 켤 때 일기가 된다`() {
        inApp { scenario ->
            val gate = widenWhileBusy("나중에 저장될 글")
            scenario.pressBack()
            passTime(1_100)
            waitForHome()
            app.breakEntryWrites()
            gate.complete(Unit)
            waitForNotice(LEFTOVER_FAILED)
            app.repairEntryWrites()
            assertEquals(listOf("나중에 저장될 글"), app.draftTexts())
        }
        inApp { waitForText("나중에 저장될 글") }
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `고칠 일기를 읽는 사이에 나가면 읽기 화면만 남고 일기는 그대로다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val before = app.entryRows()
        for (slow in listOf(false, true)) inApp { scenario ->
            val gate = editWhileBusy("원래 일기")
            scenario.pressBack()
            if (slow) {
                passTime(1_100)
                waitUntil { exists("수정") && !writeScreenShown() }
            }
            gate.complete(Unit)
            waitUntil { exists("수정") && !writeScreenShown() }
            compose.waitForIdle()
            waitUntil { app.store.openUids.isEmpty() }
            assertTrue("읽기 화면까지 닫혔다", exists("수정") && exists("원래 일기"))
            assertFalse(hasNotice("저장했어요."))
            assertEquals(before, app.entryRows())
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `고치다 만 글이 남은 일기를 읽는 사이에 나가면 그 글까지 저장한다`() {
        app.addEntry("2027-01-15", "원래 일기")
        inApp { scenario ->
            val uid = app.entryRows().single().uid
            val gate = editWhileBusy("원래 일기") {
                check(app.store.putDraft(uid, LocalDate.of(2027, 1, 15), "고치다 만 글"))
            }
            scenario.pressBack()
            gate.complete(Unit)
            waitForText("고치다 만 글")
            waitUntil { exists("수정") && !writeScreenShown() }
            assertEquals(listOf("고치다 만 글"), app.entryRows().map { it.content })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `먼저 나간 뒤 바로 삭제하면 늦은 저장이 일기를 되살리지 않는다`() {
        for (leftover in listOf(null, "고치다 만 글")) {
            val text = "원래 일기 $leftover"
            app.addEntry("2027-01-15", text)
            inApp { scenario ->
                val uid = app.entryRows().last().uid
                val gate = editWhileBusy(text) {
                    if (leftover != null) check(app.store.putDraft(uid, LocalDate.of(2027, 1, 15), leftover))
                }
                leaveEarly(scenario)
                click("삭제")
                waitForText("그대로 두기")
                compose.onAllNodesWithText("삭제")[1].performClick()
                compose.waitForIdle()
                gate.complete(Unit)
                waitForNotice("휴지통으로 옮겼어요.")
                waitForHome()
                waitUntil { app.store.openUids.isEmpty() }
                await { app.store.inOrder {}.await() }
                compose.waitForIdle()
                val row = app.entryRows().last()
                assertEquals("$leftover", 30, row.trashDaysLeft)
                assertEquals("저장하지 못했던 글도 함께 옮긴다", leftover ?: text, row.content)
                assertEquals(emptyList<String>(), app.draftTexts())
            }
        }
        inApp { waitForText("이 날 쓴 일기가 없어요.") }
        assertEquals(listOf(30, 30), app.entryRows().map { it.trashDaysLeft })
    }

    @Test
    fun `먼저 나간 뒤 같은 일기를 다시 열면 늦은 저장까지 반영된 글을 고치고 버리면 그 글로 돌아간다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val uid = app.entryRows().single().uid
        inApp { scenario ->
            val gate = editWhileBusy("원래 일기") {
                check(app.store.putDraft(uid, LocalDate.of(2027, 1, 15), "고치다 만 글"))
            }
            leaveEarly(scenario)
            click("수정")
            waitUntil { writeScreenShown() }
            gate.complete(Unit)
            waitUntil { hasEditor() }
            assertEquals("고치다 만 글", editor.text())
            await { app.store.inOrder {}.await() }
            assertEquals(listOf("고치다 만 글"), app.entryRows().map { it.content })
            assertEquals("다시 연 화면만 이 글을 맡는다", setOf(uid), app.store.openUids)

            editor.performTextInput(" 더")
            letDraftRun()
            assertEquals(1, app.draftTexts().size)
            click("취소")
            click("버리기")
            waitForText("수정")
            waitForText("고치다 만 글")
            assertEquals(listOf("고치다 만 글"), app.entryRows().map { it.content })
            assertEquals(emptyList<String>(), app.draftTexts())
            assertEquals(emptySet<String>(), app.store.openUids)
        }
    }

    /** 글을 읽지 못한 채 1초를 넘겨 읽기 화면으로 먼저 돌아온다. */
    private fun leaveEarly(scenario: ActivityScenario<MainActivity>) {
        scenario.pressBack()
        passTime(1_100)
        waitUntil { exists("수정") && !writeScreenShown() }
        waitUntil { compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().size == 1 }
    }

    @Test
    fun `빈 새 일기를 여는 사이에 나가면 아무것도 남지 않고 메인으로 온다`() {
        for (slow in listOf(false, true)) inApp { scenario ->
            waitForText("오늘 일기 쓰기")
            val gate = hold()
            click("오늘 일기 쓰기")
            waitUntil { writeScreenShown() }
            scenario.pressBack()
            if (slow) {
                passTime(1_100)
                waitUntil { !writeScreenShown() }
            }
            gate.complete(Unit)
            waitForHome()
            waitUntil { !writeScreenShown() }
            waitUntil { app.store.openUids.isEmpty() }
            assertEquals(emptyList<Row>(), app.entryRows())
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `나가지 않았으면 오래 걸려도 읽은 뒤에 이어 쓴다`() = inApp {
        val gate = widenWhileBusy("이어 쓸 글")
        passTime(5_000)
        compose.waitForIdle()
        assertTrue(writeScreenShown())
        gate.complete(Unit)
        waitUntil { hasEditor() }
        assertEquals("이어 쓸 글", editor.text())
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `읽는 사이에 앱이 닫혀도 같은 프로세스에서 다시 켜면 일기가 된다`() {
        lateinit var gate: CompletableDeferred<Unit>
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForHome()
            gate = widenWhileBusy("닫힌 화면의 글")
        }
        gate.complete(Unit)
        await { app.store.inOrder {}.await() }
        assertEquals(emptySet<String>(), app.store.openUids)
        assertEquals(listOf("닫힌 화면의 글"), app.draftTexts())
        inApp { waitForText("닫힌 화면의 글") }
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `나가려고 기다리는 사이에 시스템이 앱을 끝내도 글은 저장되고 쓰기 화면이 되살아나지 않는다`() {
        lateinit var gate: CompletableDeferred<Unit>
        throughSystemKill(
            before = {
                gate = widenWhileBusy("기다리던 글")
                compose.runOnUiThread { it.onBackPressedDispatcher.onBackPressed() }
            },
            away = {
                gate.complete(Unit)
                waitUntil { app.entryRows().isNotEmpty() && app.store.openUids.isEmpty() }
            },
        ) {
            waitForHome()
            waitForText("기다리던 글")
            compose.waitForIdle()
            assertFalse(writeScreenShown())
            assertEquals(listOf("기다리던 글"), app.entryRows().map { it.content })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `나가려고 기다리는 사이에 시스템이 앱을 끝냈고 저장도 못 했으면 글이 쓰기 화면에 그대로 있다`() {
        lateinit var gate: CompletableDeferred<Unit>
        throughSystemKill(
            before = {
                gate = widenWhileBusy("저장되지 않은 글")
                compose.runOnUiThread { it.onBackPressedDispatcher.onBackPressed() }
                app.breakEntryWrites()
            },
            away = {
                gate.complete(Unit)
                waitUntil { ShadowLog.getLogsForTag("Diary").any { it.msg == "일기 DB 작업 실패" } }
                app.repairEntryWrites()
            },
        ) {
            waitUntil { hasEditor() }
            assertEquals("저장되지 않은 글", editor.text())
            click("저장")
            waitForHome()
            assertEquals(listOf("저장되지 않은 글"), app.entryRows().map { it.content })
        }
    }

    /** 바로 입력칸에 쓴 글을 쓰기 화면으로 넘기고, 그 화면이 글을 읽지 못하게 DB를 잡아 둔다. */
    private fun widenWhileBusy(text: String): CompletableDeferred<Unit> {
        waitUntil { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasSetTextAction()).performTextInput(text)
        waitForText("넓게 쓰기")
        val widen = pressing("넓게 쓰기")
        // 글을 임시로 저장하는 일이 먼저 줄을 서고, 쓰기 화면이 읽는 일은 그 뒤에 선다.
        widen()
        val gate = hold()
        waitUntil { writeScreenShown() && compose.onAllNodesWithText("일기 쓰기", substring = true).fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        assertFalse("글을 벌써 읽었다", hasEditor())
        return gate
    }

    private fun editWhileBusy(text: String, before: suspend () -> Unit = {}): CompletableDeferred<Unit> {
        click(text)
        waitForText("수정")
        waitUntil { compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().size == 1 }
        await { before() }
        val gate = hold()
        click("수정")
        waitUntil { writeScreenShown() }
        compose.waitForIdle()
        assertFalse("글을 벌써 읽었다", hasEditor())
        return gate
    }

    private fun hold() = CompletableDeferred<Unit>().also { gate -> app.store.inOrder { gate.await() } }

    /** 글을 읽기 전의 쓰기 화면에는 `←`만 있다. 읽기 화면에는 `[수정]`도 있다. */
    private fun writeScreenShown() =
        compose.onAllNodesWithContentDescription("뒤로 가기").fetchSemanticsNodes().isNotEmpty() && !exists("수정")
}
