package com.localdiary.app

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.DamageGuard
import com.localdiary.app.data.DamageNotice
import com.localdiary.app.data.DiaryDatabase
import com.localdiary.app.data.Salvage
import com.localdiary.app.data.SalvageStep
import com.localdiary.app.data.readBackup
import com.localdiary.app.widget.WriteWidget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.util.UUID

private const val WAITING = "망가진 일기 파일에서 일기를 꺼내고 있어요."
private const val WORKING = "일기 저장 파일이 망가져서, 읽을 수 있는 일기를 꺼내고 있어요. 그동안 새 일기를 쓸 수 있어요."
private const val NOT_NOW = "일기 저장 파일이 망가졌는데, 아직 일기를 꺼내지 못했어요. 폰의 저장 공간을 확인하고 앱을 완전히 닫았다가 다시 열어 주세요. " +
    "망가진 파일은 지우지 않고 보관했어요."
private const val LOOK = "빠진 일기가 없는지 살펴봐 주세요."
private const val MISSING = "꺼내지 못한 일기가 더 있을 수 있어요."
private const val LAST = "백업 파일이 있으면 복구하고, 그다음 새 백업 파일을 만들어 주세요. 망가진 파일은 지우지 않고 보관했어요."

/** 망가진 파일에서 일기를 꺼낼 때의 화면(F14). 하나도 꺼내지 못한 경우는 [DamageScreenTest]에 있다. */
@RunWith(RobolectricTestRunner::class)
class SalvageScreenTest : HomeScreenTest() {
    private val gate = CompletableDeferred<Unit>()
    private val backup = Uri.parse("content://files/1")

    @After
    fun letGo() {
        gate.complete(Unit)
    }

    private fun done(what: String, vararg more: String) =
        (listOf("일기 저장 파일이 망가져서, 읽을 수 있는 ${what}를 꺼내 왔어요.") + more + LAST).joinToString(" ")

    @Test
    fun `꺼낸 수와 읽지 못한 부분과 이미 있던 수와 온전하지 않은 수를 필요한 것만 알린다`() {
        keep {
            for (n in 1..3) write("일기 $n")
            write("지운 일기", trashDaysLeft = 3)
        }
        val text = done("일기 3개와 휴지통 1개", LOOK)
        repeat(2) { inApp { waitForText(text); waitForText("일기 1") } }
        assertEquals(listOf(3, 1), app.entryRows().partition { it.trashDaysLeft == null }.toList().map { it.size })

        // 확인하기 전에 또 망가졌다. 온전하지 않은 일기와 이미 있는 일기가 섞였다.
        inApp { click("확인"); waitUntil { !exists(text) } }
        val row = app.entryRows().first()
        keep {
            with(row) { put(uid, content, createdAt, updatedAt) }
            put("x", "번호를 잃은 일기", 1, 1)
            put("y", ByteArray(1), 1, 1)
        }
        inApp {
            waitForText(
                done("일기 2개", MISSING, "이 가운데 1개는 이미 있던 일기예요.", "이 가운데 1개는 날짜나 글이 온전하지 않을 수 있어요."),
            )
            click("확인")
            waitForText("번호를 잃은 일기")
        }
    }

    @Test
    fun `휴지통의 일기만 꺼냈으면 그렇게 적고 안내에서 바로 백업 화면으로 갈 수 있다`() {
        keep { write("지운 일기", trashDaysLeft = 3) }
        inApp { scenario ->
            waitForText(done("휴지통의 일기 1개", LOOK))
            assertFalse(exists("지운 일기"))
            click("백업·복구")
            waitForText("이 폰에서 아직 백업하지 않았어요.\n지금 일기 0개, 휴지통 1개")
            scenario.pressBack()
            waitForHome()
            assertFalse(exists(done("휴지통의 일기 1개", LOOK)))
        }
    }

    @Test
    fun `어떤 안내도 모두 꺼냈다고 하지 않는다`() {
        val texts = R.string::class.java.fields.filter { it.name.startsWith("salvage") || it.name.startsWith("damage") }
            .map { app.getString(it.getInt(null)) }
        assertTrue(texts.size >= 10)
        for (text in texts) assertFalse(text, "모두" in text || "전부" in text || "모든" in text)
    }

    @Test
    fun `일찍 끝나면 메인이 처음 보일 때 꺼낸 일기가 있고 오래 걸리면 기다리는 까닭을 알린다`() {
        keep { write("꺼낸 일기") }
        app.onSalvage = { if (it == SalvageStep.COPYING) gate.await() }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUntil { app.salvage.isWorking }
            assertFalse("금방 끝날 수 있어 바로 알리지 않는다", exists(WAITING))
            passTime(Salvage.QUIET_MILLIS)
            waitForText(WAITING)
            compose.onNodeWithText(WAITING).assertIsDisplayed()
            // 화면을 기다리는 동안에도 예약된 일의 시간이 조금씩 흐르므로 여유를 둔다.
            passTime(Salvage.WAIT_MILLIS / 2)
            compose.waitForIdle()
            assertTrue("메인을 먼저 보여주지 않는다", exists(WAITING) && !exists("오늘 일기 쓰기"))
            gate.complete(Unit)
            compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); hasDay("2027년 1월 15일") }
            assertEquals(listOf("꺼낸 일기"), app.entryRows().map { row -> row.content })
            waitForText("꺼낸 일기")
            assertTrue(spoken("2027년 1월 15일"), "일기 1개" in spoken("2027년 1월 15일"))
            waitForText(done("일기 1개", LOOK))
        }
    }

    @Test
    fun `10초를 넘기면 메인이 먼저 열려 일기를 쓸 수 있고 안내를 닫아도 끝나면 결과가 나온다`() {
        keep { write("꺼낸 일기") }
        app.onSalvage = { if (it == SalvageStep.COPYING) gate.await() }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUntil { app.salvage.isWorking }
            passTime(Salvage.WAIT_MILLIS)
            waitForHome()
            waitForText(WORKING)
            click("확인")
            waitUntil { !exists(WORKING) }
            writeEntry("그 사이에 쓴 일기")
            // 그동안 시작한 백업은 꺼낸 일기까지 담는다.
            app.backup.backUp(backup)
            compose.waitForIdle()
            assertEquals(BackupState.Working(restoring = false), app.backup.state.value)
            gate.complete(Unit)
            waitForText(done("일기 1개", LOOK))
            click("확인")
            waitForText("꺼낸 일기")
            waitForText("그 사이에 쓴 일기")
            await { app.backup.state.first { state -> state !is BackupState.Working } }
        }
        val inFile = mutableListOf<String>()
        readBackup(app.backupFiles.contents.getValue(backup).inputStream()) { inFile += it.content }
        assertEquals(setOf("꺼낸 일기", "그 사이에 쓴 일기"), inFile.toSet())
    }

    @Test
    fun `지울지 묻는 창이 떠 있으면 답한 뒤에 결과를 알린다`() {
        keep { write("꺼낸 일기") }
        app.onSalvage = { if (it == SalvageStep.COPYING) gate.await() }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitUntil { app.salvage.isWorking }
            passTime(Salvage.WAIT_MILLIS)
            waitForHome()
            click("확인")
            waitUntil { !exists(WORKING) }
            writeEntry("그 사이에 쓴 일기")
            compose.waitForIdle()
            compose.onNodeWithText("그 사이에 쓴 일기").performTouchInput { longClick() }
            waitForText("그대로 두기")
            gate.complete(Unit)
            await { app.salvage.await() }
            waitUntil { app.salvage.notice.value is DamageNotice.Done }
            compose.waitForIdle()
            assertTrue(exists("그대로 두기") && !exists(done("일기 1개", LOOK)))
            click("그대로 두기")
            waitForText(done("일기 1개", LOOK))
            assertFalse(exists("그대로 두기"))
        }
    }

    @Test
    fun `위젯으로 켰을 때도 10초를 넘기면 오늘의 새 일기가 먼저 열리고 둘 다 남는다`() {
        keep { write("꺼낸 일기") }
        app.onSalvage = { if (it == SalvageStep.COPYING) gate.await() }
        val widgets = shadowOf(AppWidgetManager.getInstance(app))
        widgets.getViewFor(widgets.createWidget(WriteWidget::class.java, R.layout.write_widget)).performClick()
        val press: Intent = shadowOf(app).nextStartedActivity
        ActivityScenario.launch<MainActivity>(press).use { scenario ->
            waitUntil { app.salvage.isWorking }
            passTime(Salvage.WAIT_MILLIS)
            waitUntil { hasEditor() }
            waitUntil { compose.onAllNodes(hasSetTextAction() and !hasAnyAncestor(hasScrollToIndexAction())).fetchSemanticsNodes().size == 1 }
            editor.performTextInput("위젯으로 쓴 일기")
            gate.complete(Unit)
            await { app.salvage.await() }
            scenario.pressBack()
            waitForHome()
            waitForText(done("일기 1개", LOOK))
            click("확인")
            waitForText("위젯으로 쓴 일기")
            waitForText("꺼낸 일기")
        }
        await { app.store.inOrder {}.await() }
        assertEquals(2, app.entryRows().size)
    }

    @Test
    fun `이번에 하지 못하면 그렇게 알리고 일기를 쓸 수 있으며 다음에 켜면 꺼낸다`() {
        keep { write("꺼낸 일기") }
        app.onSalvage = { throw IOException() }
        inApp {
            waitForText(NOT_NOW)
            click("확인")
            waitUntil { !exists(NOT_NOW) }
            writeEntry("새 일기")
        }
        app.onSalvage = { }
        inApp {
            waitForText(done("일기 1개", LOOK))
            click("확인")
            waitForText("꺼낸 일기")
            waitForText("새 일기")
        }
    }

    @Test
    fun `닫으려는 사이에 안내가 바뀌었으면 바뀐 것은 남는다`() {
        keep { write("꺼낸 일기") }
        await { app.store.saveLeftovers(emptySet()); app.salvage.start().join() }
        val result = app.salvage.notice.value
        assertTrue("$result", result is DamageNotice.Done)
        app.salvage.dismiss(DamageNotice.Working)
        await { app.store.inOrder {}.await() }
        assertEquals(result, app.salvage.notice.value)
    }

    /** 일기가 든 파일을 망가져 옮겨 둔 것으로 만든다. 안내는 아직 확인하지 않았다. */
    private fun keep(fill: SQLiteDatabase.() -> Unit) {
        val file = File(app.diaryFile.parentFile, "damaged-20270101-00000${app.damagedNames().size}")
        await { withContext(Dispatchers.IO) { DiaryDatabase.createBlank(app, file) } }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(fill)
        check(app.getSharedPreferences(DamageGuard.RECORD_NAME, 0).edit().putBoolean("unread", true).commit())
    }

    private fun SQLiteDatabase.write(text: String, trashDaysLeft: Int? = null) =
        put(UUID.randomUUID().toString(), text, app.time.now(), app.time.now(), trashDaysLeft)

    private fun SQLiteDatabase.put(uid: String, text: Any, createdAt: Long, updatedAt: Long, trashDaysLeft: Int? = null) =
        execSQL("INSERT INTO entries VALUES (NULL, ?, '2027-01-15', ?, ?, ?, ?, 0)", arrayOf(uid, text, createdAt, updatedAt, trashDaysLeft))
}
