package com.localdiary.app

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.localdiary.app.data.DiaryDatabase
import com.localdiary.app.data.MAX_ENTRY_LENGTH
import java.time.Duration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 앱을 실제로 켜서 사용자가 누르는 대로 따라간다. 결과는 DB의 행으로 확인한다. */
@RunWith(RobolectricTestRunner::class)
class DiaryFlowTest : AppTest() {
    // 쓰기

    @Test
    fun `쓰기 화면도 보이지 않는 표시뿐인 글은 빈 글로 보고 고칠 때는 원래 일기를 남긴다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val before = app.entryRows()
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("\uFEFF\n")
            assertFalse(compose.onNodeWithText("저장").isEnabled())
            scenario.pressBack()
            waitForHome()

            openEdit("원래 일기")
            editor.performTextReplacement("\uFEFF")
            assertFalse(compose.onNodeWithText("저장").isEnabled())
            scenario.pressBack()
            waitForNotice("내용이 비어 있어 원래 일기를 그대로 두었어요.")
        }
        assertEquals(before, app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `저장을 누르면 오늘의 일기가 되어 목록에 나온다`() = inApp {
        openNewEntry()
        editor.assertIsFocused()
        waitForText("2027년 1월 15일 (금)")
        editor.performTextInput("첫 줄\n\n  셋째 줄 😀")
        click("저장")

        waitForText("저장했어요.")
        waitForText("첫 줄\n\n  셋째 줄 😀")
        assertEquals(listOf("첫 줄\n\n  셋째 줄 😀"), app.entryRows().map { it.content })
        assertEquals("2027-01-15", app.entryRows().single().date)
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `저장을 누르지 않고 뒤로 가도 저장된다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("폰의 뒤로 가기")
        scenario.pressBack()
        waitForText("저장했어요.")

        openNewEntry()
        editor.performTextInput("화면의 뒤로 가기")
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        waitForHome()

        assertEquals(listOf("폰의 뒤로 가기", "화면의 뒤로 가기"), app.entryRows().map { it.content })
    }

    @Test
    fun `빈 새 일기는 저장을 누를 수 없고 나가도 저장되지 않는다`() = inApp { scenario ->
        for (blank in listOf("", "  \n\n ")) {
            openNewEntry()
            editor.performTextReplacement(blank)
            compose.onNodeWithText("저장").assertIsNotEnabled()
            scenario.pressBack()
            waitForHome()
        }
        openNewEntry()
        editor.performTextInput("글")
        compose.onNodeWithText("저장").assertIsEnabled()
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `자정이 지나 저장해도 쓰기 화면을 연 날의 일기다`() {
        app.clock.set("2027-12-31T23:59")
        inApp {
            openNewEntry()
            waitForText("2027년 12월 31일 (금)")
            app.clock.set("2028-01-01T00:05")
            editor.performTextInput("해를 넘긴 일기")
            compose.onNodeWithText("2027년 12월 31일 (금)").assertExists()
            click("저장")
            waitForHome()
            assertEquals("2027-12-31", app.entryRows().single().date)
            // 메인은 쓰던 날짜에 머물러 방금 쓴 일기를 보여준다. 오늘로 옮기면 새 날의 일기를 쓴다.
            waitForText("해를 넘긴 일기")
            waitForText("2027년 12월 31일 일기 쓰기")
            click("오늘")
            waitForText("1월 1일 (토) · 오늘")
            openNewEntry()
            editor.performTextInput("새해 일기")
            click("저장")
            waitForHome()
            waitForText("새해 일기")
            assertEquals(listOf("2027-12-31", "2028-01-01"), app.entryRows().map { it.date })
        }
    }

    @Test
    fun `10만 자를 넘기는 입력은 전체를 받지 않고 알린다`() = inApp {
        openNewEntry()
        editor.performTextInput("기존 글")
        editor.performTextInput("가".repeat(MAX_ENTRY_LENGTH))
        waitForText("일기 하나는 10만 자까지 쓸 수 있어요. 방금 넣은 글은 들어가지 않았어요.")
        assertEquals("기존 글", editor.text())

        val rest = "가".repeat(MAX_ENTRY_LENGTH - "기존 글".length)
        editor.performTextInput(rest)
        assertEquals("정확히 10만 자는 받는다", "기존 글$rest", editor.text())
    }

    @Test
    fun `저장이 실패하면 화면이 닫히지 않고 글이 남아 있다`() = inApp { scenario ->
        app.breakEntryWrites()
        openNewEntry()
        editor.performTextInput("저장되지 않은 글")
        click("저장")
        waitForText("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        assertEquals("저장되지 않은 글", editor.text())

        scenario.pressBack()
        waitUntil { compose.onNodeWithText("저장").isEnabled() }
        assertEquals("저장되지 않은 글", editor.text())
        editor.performTextInput(" 더 쓴 글")

        app.repairEntryWrites()
        click("저장")
        waitForHome()
        assertEquals(listOf("저장되지 않은 글 더 쓴 글"), app.entryRows().map { it.content })
    }

    @Test
    fun `임시 저장이 실패하면 한 번 알리고 글은 그대로 두며 다시 성공하면 저장한다`() = inApp {
        val notice = "쓰던 글을 임시로 저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."
        app.breakDraftWrites()
        openNewEntry()
        editor.performTextInput("처음")
        letDraftRun()
        waitForNotice(notice)
        assertEquals("처음", editor.text())

        // 안내가 사라진 뒤 또 실패해도 다시 나오지 않는다.
        compose.mainClock.advanceTimeBy(20_000)
        waitUntil { !hasNotice(notice) }
        editor.performTextInput(" 이어서")
        letDraftRun()
        assertFalse(hasNotice(notice))
        assertEquals("처음 이어서", editor.text())
        assertEquals(emptyList<String>(), app.draftTexts())

        app.repairDraftWrites()
        editor.performTextInput(" 끝까지")
        letDraftRun()
        assertEquals(listOf("처음 이어서 끝까지"), app.draftTexts())
    }

    @Test
    fun `저장하지 못했다는 안내를 임시 저장 실패 안내가 덮지 않는다`() = inApp {
        app.breakEntryWrites()
        app.breakDraftWrites()
        openNewEntry()
        editor.performTextInput("저장되지 않은 글")
        click("저장")
        waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        letDraftRun()
        assertTrue(hasNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요."))
        assertEquals("저장되지 않은 글", editor.text())
    }

    // 읽지 못할 때

    @Test
    fun `읽지 못하는 파일로 켠 채 쓰기를 누르면 입력칸을 열지 않고 알린 뒤 메인에 있는다`() {
        val before = makeDiaryFileUnreadable()
        inApp {
            waitForText("일기를 불러오지 못했어요.")
            // 같은 문구가 목록에도 있다. 쓰기 화면이 열렸다 닫힌 것은 아래에 잠깐 나오는 안내로 안다.
            assertFalse(hasNotice("일기를 불러오지 못했어요."))
            click("오늘 일기 쓰기")
            waitForNotice("일기를 불러오지 못했어요.")
            waitForHome()
        }
        assertArrayEquals(before, app.getDatabasePath(DiaryDatabase.FILE_NAME).readBytes())
    }

    @Test
    fun `고칠 일기를 읽지 못하면 빈 입력칸을 열지 않고 알린 뒤 읽기 화면에 있는다`() = inApp {
        writeEntry("원래 일기")
        val before = app.entryRows()
        click("원래 일기")
        waitForText("수정")
        app.breakReads("drafts")
        click("수정")
        waitForNotice("일기를 불러오지 못했어요.")
        waitUntil { exists("수정") && !hasEditor() }
        compose.onNodeWithText("원래 일기").assertExists()
        assertEquals(before, app.entryRows())
    }

    // 취소

    @Test
    fun `새 일기를 취소하면 묻고 버리면 아무것도 남지 않는다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("버릴 글")
        scenario.hideAndShow()
        assertEquals(listOf("버릴 글"), app.draftTexts())

        click("취소")
        waitForText("쓰던 내용을 버릴까요?")
        click("계속 쓰기")
        waitUntil { !exists("쓰던 내용을 버릴까요?") }
        assertEquals("버릴 글", editor.text())

        click("취소")
        click("버리기")
        waitForHome()
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `수정을 취소하고 버리면 원래 일기가 그대로다`() = inApp {
        writeEntry("원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))

        openEdit("원래 일기")
        editor.performTextReplacement("버릴 수정")
        click("취소")
        click("버리기")
        waitForText("수정")
        compose.onNodeWithText("원래 일기").assertExists()
        assertEquals(before, app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `바꾼 것이 없으면 취소할 때 묻지 않는다`() = inApp {
        writeEntry("원래 일기")
        openEdit("원래 일기")
        click("취소")
        waitForText("수정")
        assertFalse(exists("쓰던 내용을 버릴까요?"))
    }

    // 읽기와 수정

    @Test
    fun `읽기 화면에서 고치면 읽기 화면으로 돌아와 바뀐 글이 보인다`() = inApp { scenario ->
        writeEntry("첫 줄\n둘째 줄\n셋째 줄\n넷째 줄")
        openEdit("첫 줄\n둘째 줄\n셋째 줄\n넷째 줄")
        assertEquals("첫 줄\n둘째 줄\n셋째 줄\n넷째 줄", editor.text())
        editor.performTextInput("\n다섯째 줄")
        click("저장")

        waitForText("수정")
        waitForText("첫 줄\n둘째 줄\n셋째 줄\n넷째 줄\n다섯째 줄")
        compose.onNodeWithText("2027년 1월 15일 (금) 오전 9:00").assertExists()
        scenario.pressBack()
        waitForHome()
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `고치지 않고 나가면 updatedAt이 그대로다`() = inApp { scenario ->
        writeEntry("원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        openEdit("원래 일기")
        scenario.pressBack()
        waitForText("수정")
        assertEquals(before, app.entryRows())
    }

    @Test
    fun `고치다가 모두 지우고 나가면 원래 일기를 두고 알린다`() = inApp { scenario ->
        writeEntry("원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        openEdit("원래 일기")
        editor.performTextClearance()
        scenario.pressBack()
        waitForText("내용이 비어 있어 원래 일기를 그대로 두었어요.")
        waitForText("원래 일기")
        assertEquals(before, app.entryRows())
    }

    // 삭제

    @Test
    fun `삭제는 확인한 뒤 그 일기만 휴지통으로 옮긴다`() = inApp {
        writeEntry("남을 일기")
        app.clock.advance(Duration.ofMinutes(1))
        writeEntry("지울 일기")
        val before = app.entryRows()

        click("지울 일기")
        waitForText("수정")
        click("삭제")
        waitForText("이 일기를 삭제할까요? 휴지통에서 30일 동안 되살릴 수 있어요.")
        click("그대로 두기")
        waitUntil { !exists("그대로 두기") }
        assertEquals(before, app.entryRows())

        click("삭제")
        waitForText("그대로 두기")
        // 확인 창의 버튼이 나중에 그려진다.
        compose.onAllNodesWithText("삭제")[1].performClick()
        waitForText("휴지통으로 옮겼어요.")
        waitForHome()
        waitUntil { !exists("지울 일기") }
        compose.onNodeWithText("남을 일기").assertExists()
        assertEquals(listOf(before[0], before[1].copy(trashDaysLeft = 30)), app.entryRows())
    }

    @Test
    fun `삭제하지 못하면 읽기 화면에 남아 알린다`() = inApp {
        writeEntry("지우지 못한 일기")
        app.breakEntryWrites()
        click("지우지 못한 일기")
        waitForText("수정")
        click("삭제")
        waitForText("그대로 두기")
        compose.onAllNodesWithText("삭제")[1].performClick()
        waitForText("삭제하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
        compose.onNodeWithText("지우지 못한 일기").assertExists()
        compose.onNodeWithText("수정").assertExists()
        assertEquals(null, app.entryRows().single().trashDaysLeft)
    }

    // 쓰던 글 지키기

    @Test
    fun `앱이 완전히 닫히면 다음에 열 때 쓰던 글이 일기가 된다`() {
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("쓰다 만 글")
            scenario.pressHome()
            assertEquals(emptyList<Any>(), app.entryRows())
        }
        app.clock.set("2027-01-16T09:00")
        inApp {
            waitForText("쓰다 만 일기를 저장했어요.")
            waitForHome()
            assertEquals(emptyList<String>(), app.draftTexts())
            assertEquals(listOf("쓰다 만 글" to "2027-01-15"), app.entryRows().map { it.content to it.date })
        }
        inApp {
            waitForHome()
            assertFalse(exists("쓰다 만 일기를 저장했어요."))
            assertEquals(1, app.entryRows().size)
        }
    }

    @Test
    fun `쓰다 만 글을 저장하지 못하면 알리고 다음에 다시 저장한다`() {
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("쓰다 만 글")
            scenario.pressHome()
        }
        app.breakEntryWrites()
        inApp {
            waitForText("쓰다 만 일기를 저장하지 못했어요. 글은 지우지 않았고, 앱을 다시 열 때 또 저장해 볼게요.")
            assertEquals(listOf("쓰다 만 글"), app.draftTexts())
        }
        app.repairEntryWrites()
        inApp {
            waitForText("쓰다 만 글")
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `화면이 다시 만들어져도 쓰던 화면과 글이 그대로다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("만들어지기 전")
        scenario.recreate()
        waitUntil { hasEditor() }
        editor.performTextInput(" 만들어진 뒤")
        assertEquals("만들어지기 전 만들어진 뒤", editor.text())
        assertEquals(emptyList<Any>(), app.entryRows())
        click("저장")
        waitForHome()
        assertEquals(listOf("만들어지기 전 만들어진 뒤"), app.entryRows().map { it.content })
    }

    @Test
    fun `시스템이 화면을 없앴다가 되살려도 10만 자가 그대로이고 상태에는 본문이 없다`() {
        val long = "가나다라마\n".repeat(MAX_ENTRY_LENGTH / 6)
        throughSystemKill(
            before = {
                openNewEntry()
                editor.performTextInput(long)
            },
        ) { state ->
            assertTrue("상태 크기 ${state.size}", state.size < 20_000)
            waitUntil { hasEditor() }
            assertEquals(long, editor.text())
            assertEquals("아직 일기로 저장하지 않는다", emptyList<Any>(), app.entryRows())

            editor.performTextInput("끝")
            click("저장")
            waitForHome()
            assertEquals(listOf(long + "끝"), app.entryRows().map { it.content })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    // 색

    @Test
    @Config(qualifiers = "+notnight")
    fun `버튼 색은 밝은 모드의 설계와 같다`() =
        checkButtonColors(text = Color(0xFF1A1A1A), disabled = Color(0xFF8C8C8C), red = Color(0xFFB23A3A))

    @Test
    @Config(qualifiers = "+night")
    fun `버튼 색은 어두운 모드의 설계와 같다`() =
        checkButtonColors(text = Color(0xFFEDEDED), disabled = Color(0xFF6E6E6E), red = Color(0xFFE8918B))

    /** 빨강은 확인 창의 없애는 버튼에만 쓴다. */
    private fun checkButtonColors(text: Color, disabled: Color, red: Color) = inApp {
        openNewEntry()
        assertEquals("누를 수 없는 저장", disabled, compose.onNodeWithText("저장").color())
        editor.performTextInput("일기")
        compose.waitForIdle()
        assertEquals("저장", text, compose.onNodeWithText("저장").color())
        assertEquals("취소", text, compose.onNodeWithText("취소").color())
        click("취소")
        waitForText("버리기")
        assertEquals("버리기", red, compose.onNodeWithText("버리기").color())
        click("계속 쓰기")
        click("저장")
        waitForHome()
        click("일기")
        waitForText("수정")
        assertEquals("읽기 화면의 삭제", text, compose.onNodeWithText("삭제").color())
        click("삭제")
        waitForText("그대로 두기")
        assertEquals("확인 창의 삭제", red, compose.onAllNodesWithText("삭제")[1].color())
    }

    // 목록과 손상된 파일

    @Test
    fun `목록의 일기는 세 줄까지 보이고 넘으면 줄임표가 붙는다`() = inApp {
        writeEntry("가\n나\n다")
        app.clock.advance(Duration.ofMinutes(1))
        writeEntry("라\n마\n바\n사")

        val three = compose.onNodeWithText("가\n나\n다").layout()
        assertEquals(3, three.lineCount)
        assertFalse(three.isLineEllipsized(2))
        val four = compose.onNodeWithText("라\n마\n바\n사").layout()
        assertEquals(3, four.lineCount)
        assertTrue(four.isLineEllipsized(2))
    }

    @Test
    fun `손상은 아니지만 읽지 못하는 파일이면 빈 목록 대신 읽지 못했다고 알리고 파일을 그대로 둔다`() {
        val before = makeDiaryFileUnreadable()
        inApp { waitForText("일기를 불러오지 못했어요.") }
        assertArrayEquals(before, app.getDatabasePath(DiaryDatabase.FILE_NAME).readBytes())
    }

    /** 더 새로운 앱이 만든 파일로 바꾼다. 손상된 파일은 옮기고 새로 여는 것을 [DamageScreenTest]가 시험한다. */
    private fun makeDiaryFileUnreadable(): ByteArray {
        AppRun(app, app.time).apply { await { store.saveLeftovers(emptySet()) } }.stop()
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
        SQLiteDatabase.openDatabase(app.diaryFile.path, null, flags).use { it.execSQL("PRAGMA user_version = 2") }
        return app.diaryFile.readBytes()
    }
}
