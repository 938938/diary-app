package com.localdiary.app

import android.provider.Settings
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.ZoneId

/** 읽기 화면의 날짜와 처음 쓴 시간(R22, D29). */
@RunWith(RobolectricTestRunner::class)
class ReadTimeTest : AppTest() {
    @Test
    fun `같은 날 쓴 일기는 날짜 옆에 처음 쓴 시간이 나오고 고쳐도 그대로다`() {
        use24Hours(false)
        app.clock.set("2027-01-15T21:30")
        inApp { scenario ->
            writeEntry("저녁 일기")
            assertFalse("목록에는 시간이 없다", anyText("오후") || anyText("9:30"))

            click("저녁 일기")
            waitForText("2027년 1월 15일 (금) 오후 9:30")
            assertFalse(anyText("에 씀"))

            app.clock.set("2027-01-15T23:10")
            click("수정")
            waitUntil { hasEditor() }
            compose.onNodeWithText("2027년 1월 15일 (금)").assertExists()
            assertFalse("쓰기 화면에는 시간이 없다", anyText("오후") || anyText("9:30"))
            editor.performTextInput(" 고침")
            click("저장")
            waitForText("저녁 일기 고침")
            waitForText("2027년 1월 15일 (금) 오후 9:30")
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `시간은 휴대폰의 12시간제와 24시간제 설정을 따르고 돌아왔을 때 다시 읽는다`() {
        use24Hours(true)
        app.clock.set("2027-01-15T21:30")
        app.addEntry("2027-01-15", "저녁 일기")
        app.clock.set("2027-01-15T09:05")
        app.addEntry("2027-01-15", "아침 일기")
        inApp { scenario ->
            click("아침 일기")
            waitForText("2027년 1월 15일 (금) 09:05")
            scenario.pressBack()
            click("저녁 일기")
            waitForText("2027년 1월 15일 (금) 21:30")

            scenario.pressHome()
            use24Hours(false)
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForText("2027년 1월 15일 (금) 오후 9:30")
        }
    }

    @Test
    fun `낮 12시와 밤 12시도 헷갈리지 않게 나온다`() {
        use24Hours(false)
        app.clock.set("2027-01-15T00:05")
        app.addEntry("2027-01-15", "자정 일기")
        app.clock.set("2027-01-15T12:05")
        app.addEntry("2027-01-15", "정오 일기")
        inApp { scenario ->
            click("자정 일기")
            waitForText("2027년 1월 15일 (금) 오전 12:05")
            scenario.pressBack()
            click("정오 일기")
            waitForText("2027년 1월 15일 (금) 오후 12:05")
        }
    }

    @Test
    fun `다른 날에 쓴 일기는 날짜 옆에 시간이 없고 아래 줄에 쓴 날짜와 시간이 나온다`() {
        use24Hours(false)
        app.clock.set("2027-01-16T09:10")
        app.addEntry("2027-01-15", "어제 일기")
        app.clock.set("2027-01-16T09:10")
        app.addEntry("2027-01-20", "미래 일기")
        for ((day, text, title) in listOf(
            Triple(15, "어제 일기", "2027년 1월 15일 (금)"),
            Triple(20, "미래 일기", "2027년 1월 20일 (수)"),
        )) {
            inApp {
                clickDay("2027년 1월 ${day}일")
                click(text)
                waitForText("수정")
                compose.onNodeWithText(title).assertExists()
                compose.onNodeWithText("2027년 1월 16일 (토) 오전 9:10에 씀").assertExists()
            }
        }
    }

    @Test
    fun `자정을 넘겨 쓰기 시작한 일기는 쓴 날짜를 따로 적는다`() {
        use24Hours(true)
        app.clock.set("2027-01-15T23:59")
        inApp {
            openNewEntry()
            app.clock.set("2027-01-16T00:03")
            editor.performTextInput("자정을 넘긴 일기")
            click("저장")
            waitForHome()
            click("자정을 넘긴 일기")
            waitForText("2027년 1월 16일 (토) 00:03에 씀")
            compose.onNodeWithText("2027년 1월 15일 (금)").assertExists()
        }
    }

    @Test
    fun `시간은 폰의 지금 시간대로 보여주고 저장된 날짜는 바꾸지 않는다`() {
        use24Hours(true)
        app.clock.set("2027-01-15T09:00")
        app.addEntry("2027-01-15", "서울에서 쓴 일기")
        inApp { scenario ->
            click("서울에서 쓴 일기")
            waitForText("2027년 1월 15일 (금) 09:00")
            scenario.pressHome()
            app.zone = ZoneId.of("America/New_York")
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForText("2027년 1월 14일 (목) 19:00에 씀")
            compose.onNodeWithText("2027년 1월 15일 (금)").assertExists()
        }
        assertEquals("2027-01-15", app.entryRows().single().date)
    }

    private fun anyText(part: String) =
        compose.onAllNodesWithText(part, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun use24Hours(on: Boolean) {
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, if (on) "24" else "12")
    }
}
