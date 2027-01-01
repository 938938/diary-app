package com.localdiary.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.localdiary.app.data.BackupEntry
import com.localdiary.app.data.BackupFailure
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.BackupWriter
import com.localdiary.app.data.SaveResult
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.time.LocalDate

private const val MOVED = "일기 저장 파일이 망가져 읽지 못했어요. 망가진 파일은 지우지 않고 보관했어요. 백업 파일이 있으면 복구해 주세요."
private const val FOUND = "일기 저장 파일에 문제가 생겨 저장할 수 없어요. 쓰던 글은 따로 보관했어요. 앱을 완전히 닫았다가 다시 열어 주세요."

/** 일기 파일이 손상되었을 때의 화면(F11). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class DamageScreenTest : HomeScreenTest() {
    private val file = Uri.parse("content://files/1")
    private val quick get() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction()))

    @Test
    fun `손상된 파일로 켜도 멈추지 않고 안내하며 확인하면 새 일기를 쓸 수 있다`() {
        breakFile()
        inApp { scenario ->
            waitForText(MOVED)
            scenario.recreate()
            waitForText(MOVED)
            click("확인")
            waitUntil { !exists(MOVED) }
            writeEntry("쓰기 화면의 새 일기")
            quick.performTextInput("바로 쓴 새 일기")
            click("저장")
            waitUntil { app.entryRows().size == 2 }
            waitForText("바로 쓴 새 일기")
        }
        assertEquals("쓰레기", File(app.diaryFile.parentFile, "damaged-20270115-090000").readText())
        inApp {
            waitForText("쓰기 화면의 새 일기")
            compose.waitForIdle()
            assertFalse(exists(MOVED))
        }
    }

    @Test
    fun `확인하지 않고 앱을 끄면 다음에 켤 때 다시 나오고 뒤로 가기로는 닫히지 않는다`() {
        breakFile()
        repeat(2) {
            inApp {
                waitForText(MOVED)
                compose.runOnUiThread { dialog().onBackPressed() }
                compose.waitForIdle()
                assertTrue(exists(MOVED))
            }
        }
    }

    @Test
    fun `안내에서 바로 백업 화면으로 가서 복구할 수 있다`() {
        breakFile()
        val out = ByteArrayOutputStream()
        BackupWriter(out, 1).apply {
            add(BackupEntry("00000000-0000-4000-8000-000000000001", LocalDate.of(2027, 1, 15), "복구한 일기", 1, 1, false))
        }.finish()
        app.backupFiles.contents[file] = out.toByteArray()
        inApp { scenario ->
            click("백업·복구")
            click("백업 파일에서 복구하기")
            compose.waitForIdle()
            scenario.onActivity {
                val intent = shadowOf(it).nextStartedActivityForResult.intent
                shadowOf(it).receiveResult(intent, Activity.RESULT_OK, Intent().setData(file))
            }
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
            scenario.pressBack()
            waitForHome()
            waitForText("복구한 일기")
            assertFalse(exists(MOVED))
        }
    }

    @Test
    fun `백업 안내와 함께 나와도 둘 다 볼 수 있다`() {
        breakFile()
        val run = AppRun(app, app.time)
        await {
            val writing = run.store.startNew(LocalDate.of(2027, 1, 15)) {}
            writing.edit("그 뒤에 쓴 일기")
            check(writing.save() == SaveResult.SAVED)
        }
        run.stop()
        app.clock.advance(Duration.ofDays(31))
        inApp {
            waitForText(MOVED)
            waitForText("30일 넘게 백업하지 않은 일기가 있어요")
            click("확인")
            waitUntil { !exists(MOVED) }
            compose.onNodeWithText("30일 넘게 백업하지 않은 일기가 있어요").assertIsDisplayed()
        }
    }

    @Test
    fun `화면이 낮고 글자가 가장 커도 끝까지 읽고 버튼을 누를 수 있다`() {
        RuntimeEnvironment.setQualifiers("w320dp-h260dp")
        RuntimeEnvironment.setFontScale(2f)
        breakFile()
        inApp {
            waitForText(MOVED)
            val text = compose.onNodeWithText(MOVED)
            fun range() = text.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            repeat(5) { text.performTouchInput { swipeUp() } }
            assertTrue("글이 창보다 길어야 이 시험이 뜻이 있다", range().maxValue() > 0)
            assertEquals(range().maxValue(), range().value(), 1f)
            compose.onNode(hasText("백업·복구") and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithText("확인").assertIsDisplayed().performClick()
            waitUntil { !exists(MOVED) }
        }
    }

    @Test
    fun `쓰는 중에 손상이 드러나면 저장 공간 대신 다시 열라고 알리고 글은 입력칸에 남는다`() {
        AppRun(app, app.time).run {
            await {
                val writing = store.startNew(LocalDate.of(2027, 1, 15)) {}
                writing.edit("옛 일기")
                check(writing.save() == SaveResult.SAVED)
            }
            stop()
        }
        app.damagePageOf("entries")
        inApp {
            waitForNotice(FOUND)
            waitForText("일기를 불러오지 못했어요.")
            quick.performTextInput("입력칸의 글")
            click("저장")
            waitUntil { app.damage.rescued().isNotEmpty() }
            waitForNotice(FOUND)
            assertEquals("입력칸의 글", quick.text())
            assertFalse(exists(MOVED))
            click("취소")
            click("버리기")
            waitForText("오늘 일기 쓰기")
            assertEquals(emptyList<Any>(), app.damage.rescued())
            quick.performTextInput("다시 쓴 글")
            letDraftRun()
        }
        assertEquals(listOf("다시 쓴 글"), app.damage.rescued().map { it.content })
        // 프로세스까지 꺼졌다가 켜진 뒤.
        app.database.close()
        val next = AppRun(app, app.time)
        assertTrue(await { next.store.saveLeftovers(emptySet()) }.savedAny)
        assertEquals(listOf("다시 쓴 글"), await { next.store.watchDate(LocalDate.of(2027, 1, 15)).first() }.map { it.content })
        assertTrue(next.guard.moved.value)
        next.stop()
    }

    @Test
    fun `일기 파일이 손상되어 백업하지 못하면 다시 열라고 알리고 고른 파일은 건드리지 않는다`() {
        AppRun(app, app.time).run {
            await {
                val writing = store.startNew(LocalDate.of(2027, 1, 3)) {}
                writing.edit("옛 일기")
                check(writing.save() == SaveResult.SAVED)
            }
            stop()
        }
        app.damagePageOf("entries")
        app.backup.backUp(file)
        val result = await { app.backup.state.first { it !is BackupState.Working } }
        assertEquals(BackupState.BackupFailed(BackupFailure.DiaryDamaged), result)
        assertEquals(emptySet<Uri>(), app.backupFiles.contents.keys)
        inApp {
            openBackup()
            // 아래에 잠깐 나오는 안내가 아니라 백업 화면에 남는 결과다.
            val onScreen = hasText(FOUND) and hasAnyAncestor(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            waitUntil { compose.onAllNodes(onScreen).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun breakFile() {
        app.diaryFile.parentFile!!.mkdirs()
        app.diaryFile.writeText("쓰레기")
    }
}
