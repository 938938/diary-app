package com.localdiary.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import com.localdiary.app.ui.home.HomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

private const val EMPTY = "이 날 쓴 일기가 없어요."
private const val FAILED = "일기를 불러오지 못했어요."

/** 일기 영역을 옆으로 밀어 어제와 내일로 옮기기(R23). */
@RunWith(RobolectricTestRunner::class)
class DaySwipeTest : HomeScreenTest() {
    private val title get() = compose.onNodeWithText(titles().single())

    @Test
    fun `날짜 줄과 일기 영역을 밀면 하루씩 옮겨 가고 화면의 날짜가 모두 같다`() {
        app.addEntry("2027-01-14", "어제 일기")
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-16", "내일 일기")
        for (millis in listOf(80L, 200L, 600L)) for (area in listOf("날짜 줄", "일기")) inApp {
            waitForText("오늘 일기")
            fun area() = if (area == "일기") list else title
            area().toNextDay(millis)
            assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", "내일 일기")
            area().toPreviousDay(millis)
            assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", "오늘 일기")
            area().toPreviousDay(millis)
            assertDay("2027년 1월 14일", "1월 14일 (목)", "1월 14일 일기 쓰기", "어제 일기")
        }
    }

    @Test
    fun `짧게 튕겨도 옮겨 가고, 조금 밀었다 놓거나 되돌리면 그대로다`() = inApp {
        waitForText(EMPTY)
        list.performTouchInput { swipe(Offset(250f, 100f), Offset(190f, 100f), 60) }
        assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", EMPTY)
        list.performTouchInput { swipe(Offset(190f, 100f), Offset(250f, 100f), 60) }
        assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", EMPTY)

        for (distance in listOf(-60f, 60f, -170f, 170f)) {
            list.performTouchInput { hold(distance); advanceEventTime(300); up() }
            assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", EMPTY)
        }
        // 많이 밀었다가 반대쪽으로 튕기며 놓으면 그만두려는 것이다.
        list.performTouchInput { hold(-250f); repeat(4) { moveBy(Offset(25f, 0f), 16) }; up() }
        assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", EMPTY)
        // 튕기지 않아도 반을 넘겨 밀었으면 옮겨 간다.
        list.performTouchInput { hold(-250f); advanceEventTime(300); up() }
        assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", EMPTY)
    }

    @Test
    fun `일기가 없는 날, 하나인 날, 많은 날을 이어서 밀 수 있고 새 날짜는 첫 일기부터 보인다`() {
        repeat(20) { app.addEntry("2027-01-15", "금요일 ${it + 1}번") }
        repeat(20) { app.addEntry("2027-01-16", "토요일 ${it + 1}번") }
        app.addEntry("2027-01-17", "일요일 하나")
        inApp {
            waitForText("금요일 1번")
            repeat(4) { pushUp() }
            assertTrue(listOffset() > 0f)
            list.toNextDay()
            assertFolded("2027년 1월 16일", others = "2027년 1월 8일")
            assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", "토요일 1번")
            assertEquals(0f, listOffset(), 0f)
            pushUp()
            list.toNextDay()
            assertDay("2027년 1월 17일", "1월 17일 (일)", "1월 17일 일기 쓰기", "일요일 하나")
            list.toNextDay()
            assertDay("2027년 1월 18일", "1월 18일 (월)", "1월 18일 일기 쓰기", EMPTY)
            repeat(3) { list.toPreviousDay() }
            assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", "금요일 1번")
            assertEquals(0f, listOffset(), 0f)
        }
    }

    @Test
    fun `다 움직이기 전에 잇달아 밀어도 민 횟수만큼 옮겨 간다`() {
        for (day in 10..20) app.addEntry("2027-01-$day", "${day}일의 일기")
        // 앞의 움직임이 막 시작했을 때, 한창일 때, 거의 끝났을 때.
        for (pause in listOf(16L, 64L, 112L, 240L)) for (length in listOf(80f, 200f)) inApp {
            waitForText("15일의 일기")
            frameByFrame {
                repeat(4) {
                    flickOnRoot(-length)
                    compose.mainClock.advanceTimeBy(pause)
                }
            }
            assertDay("2027년 1월 19일", "1월 19일 (화)", "1월 19일 일기 쓰기", "19일의 일기")
            frameByFrame {
                repeat(6) {
                    flickOnRoot(length)
                    compose.mainClock.advanceTimeBy(pause)
                }
            }
            assertDay("2027년 1월 13일", "1월 13일 (수)", "1월 13일 일기 쓰기", "13일의 일기")
        }
    }

    @Test
    fun `달과 해가 바뀌면 달력도 그 달을 보여주고 펼친 상태와 줄어든 상태를 지킨다`() {
        app.addEntry("2027-02-01", "이월 첫날")
        app.addEntry("2027-01-01", "새해 첫날")
        for (folded in listOf(false, true)) inApp {
            clickDay("2027년 1월 31일")
            waitForText("1월 31일 (일)")
            if (folded) pushUp()
            list.toNextDay()
            assertDay("2027년 2월 1일", "2월 1일 (월)", "2월 1일 일기 쓰기", "이월 첫날")
            assertTrue(exists("2027년 2월"))
            assertEquals(!folded, hasDay("2027년 2월 20일"))
            list.toPreviousDay()
            assertDay("2027년 1월 31일", "1월 31일 (일)", "1월 31일 일기 쓰기", EMPTY)
            assertEquals(!folded, hasDay("2027년 1월 20일"))

            clickDay("2027년 1월 ${if (folded) 31 else 1}일")
            if (folded) repeat(30) { list.toPreviousDay(80) }
            assertDay("2027년 1월 1일", "1월 1일 (금)", "1월 1일 일기 쓰기", "새해 첫날")
            list.toPreviousDay()
            assertDay("2026년 12월 31일", "2026년 12월 31일 (목)", "2026년 12월 31일 일기 쓰기", EMPTY)
            assertTrue(exists("2026년 12월"))
            assertEquals(!folded, hasDay("2026년 12월 20일"))
            list.toNextDay()
            assertDay("2027년 1월 1일", "1월 1일 (금)", "1월 1일 일기 쓰기", "새해 첫날")
            assertEquals(!folded, hasDay("2027년 1월 20일"))
        }
    }

    @Test
    fun `다른 달을 보다가 밀면 선택한 날짜의 하루 뒤로 가고 달력도 그 달로 온다`() {
        app.addEntry("2027-01-16", "내일 일기")
        inApp {
            waitForText(EMPTY)
            nextMonth("2027년 2월")
            nextMonth("2027년 3월")
            list.toNextDay()
            assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", "내일 일기")
            assertTrue(exists("2027년 1월"))
            assertExpanded()
        }
    }

    @Test
    fun `달력의 첫날과 마지막 날에서는 더 넘어가지 않는다`() {
        for ((now, date, out) in listOf(
            Triple("2100-12-31T09:00", "2100년 12월 31일", -1),
            Triple("1900-01-01T09:00", "1900년 1월 1일", 1),
        )) {
            app.clock.set(now)
            inApp {
                waitForText(EMPTY)
                day(date).assertIsSelected()
                frameByFrame {
                    list.performTouchInput { hold(250f * out) }
                    nextFrame()
                    assertEquals("그 너머로 밀리지 않는다", 1, titles().size)
                    list.performTouchInput { up() }
                }
                repeat(2) { if (out < 0) list.toNextDay() else list.toPreviousDay() }
                day(date).assertIsSelected()
                if (out < 0) list.toPreviousDay() else list.toNextDay()
                day(if (out < 0) "2100년 12월 30일" else "1900년 1월 2일").assertIsSelected()
                // 끝으로 돌아오는 움직임이 끝나기 전에 한 번 더 밀어도 넘어가지 않는다.
                frameByFrame { repeat(3) { flickOnRoot(200f * out); compose.mainClock.advanceTimeBy(64) } }
                day(date).assertIsSelected()
                assertEquals(1, titles().size)
            }
        }
    }

    @Test
    fun `미는 동안 옆 날짜의 날짜 줄과 일기가 손가락을 따라 들어온다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-16", "내일 일기")
        inApp {
            waitForText("오늘 일기")
            frameByFrame {
                list.performTouchInput { hold(-100f) }
                nextFrame()
                for ((here, next) in listOf("오늘 일기" to "내일 일기", "1월 15일 (금) · 오늘" to "1월 16일 (토)")) {
                    val left = compose.onNodeWithText(here).getUnclippedBoundsInRoot().left.value
                    val right = compose.onNodeWithText(next).assertIsDisplayed().getUnclippedBoundsInRoot().left.value
                    assertEquals("$here $left, $next $right", 384f, right - left, 1f)
                    assertTrue("$left", left in -100f..-60f)
                }
                assertFalse("날짜는 놓아야 바뀐다", exists("1월 16일 일기 쓰기"))
                // 놓으면 그 자리에서 이어서 움직인다. 갑자기 건너뛰지 않는다.
                compose.onNode(isRoot()).performTouchInput { repeat(5) { moveBy(Offset(-25f, 0f), 16) }; up() }
                nextFrame()
                assertEquals("1월 16일 일기 쓰기", writeButton())
                var left = 200f
                repeat(5) {
                    val now = compose.onNodeWithText("내일 일기").getUnclippedBoundsInRoot().left.value
                    assertTrue("$left -> $now", now < left && now > 0f && left - now < 70f)
                    left = now
                    nextFrame()
                }
            }
        }
    }

    @Test
    fun `옆 날짜의 일기가 없다고 잠깐도 보이지 않는다`() {
        for (day in 13..19) app.addEntry("2027-01-$day", "${day}일의 일기")
        inApp {
            waitForText("15일의 일기")
            frameByFrame {
                repeat(4) {
                    val start = Offset(300f, 600f)
                    compose.onNode(isRoot()).performTouchInput { down(start) }
                    repeat(8) {
                        compose.onNode(isRoot()).performTouchInput { moveBy(Offset(-25f, 0f)) }
                        nextFrame()
                        assertBodiesShown()
                    }
                    compose.onNode(isRoot()).performTouchInput { up() }
                    repeat(40) { nextFrame(); assertBodiesShown() }
                }
            }
            assertDay("2027년 1월 19일", "1월 19일 (화)", "1월 19일 일기 쓰기", "19일의 일기")
        }
    }

    @Test
    fun `읽지 못한 날짜에서만 불러오지 못했다고 알린다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.addEntry("2027-01-17", "모레 일기")
        // 안드로이드가 한 번에 읽을 수 있는 크기(2MB)를 넘는 일기.
        app.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO entries (uid, date, content, createdAt, updatedAt, backedUp) " +
                "VALUES ('big', '2027-01-16', hex(zeroblob(3000000)), 1, 1, 0)",
        )
        inApp {
            waitForText("오늘 일기")
            assertFalse(exists(FAILED))
            list.toNextDay()
            waitForText(FAILED)
            assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", FAILED)
            list.toNextDay()
            assertDay("2027년 1월 17일", "1월 17일 (일)", "1월 17일 일기 쓰기", "모레 일기")
            app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET content = '줄인 일기' WHERE uid = 'big'")
            list.toPreviousDay()
            waitForText("줄인 일기")
            assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", "줄인 일기")
        }
    }

    @Test
    fun `읽지 못했던 일기는 앱으로 돌아오면 다시 읽는다`() {
        app.addEntry("2027-01-15", "오늘 일기")
        app.breakReads("entries")
        inApp { scenario ->
            waitForText(FAILED)
            scenario.pressHome()
            app.repairReads("entries")
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForText("오늘 일기")
        }
    }

    @Test
    fun `목록을 위아래로 밀면 날짜가 바뀌지 않고, 옆으로 밀면 달력이 줄거나 펼쳐지지 않는다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        inApp {
            waitForText("일기 1번")
            // 조금 비스듬히 민다.
            list.performTouchInput { swipe(Offset(150f, bottom - 100), Offset(230f, top - 200), 300) }
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            assertEquals(1, titles().size)
            list.performTouchInput { swipe(Offset(200f, top + 10), Offset(150f, top + 400), 300) }
            title.performTouchInput { swipe(center, center + Offset(20f, -300f), 300) }
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            title.performTouchInput { swipe(center, center + Offset(20f, 300f), 300) }
            assertExpanded()

            list.performTouchInput { swipe(Offset(300f, 100f), Offset(60f, 160f), 200) }
            day("2027년 1월 16일").assertIsSelected()
            assertExpanded()
            title.performTouchInput { swipe(Offset(60f, centerY), Offset(300f, centerY + 50f), 200) }
            day("2027년 1월 15일").assertIsSelected()
            assertExpanded()
        }
    }

    @Test
    fun `미는 도중과 민 직후에 쓰기를 눌러도 버튼에 적힌 날짜로 저장된다`() {
        for (day in 14..16) app.addEntry("2027-01-$day", "${day}일의 일기")
        // 손을 뗀 뒤 지난 시간. 비어 있으면 손을 떼지 않은 채 누른다.
        for (after in listOf(null, 0L, 16L, 48L, 150L)) inApp {
            waitForText("15일의 일기")
            lateinit var written: String
            frameByFrame {
                compose.onNode(isRoot()).performTouchInput {
                    down(0, Offset(330f, 600f))
                    repeat(10) { moveBy(0, Offset(-28f, 0f), 16) }
                    if (after != null) up(0)
                }
                if (after != null && after > 0) compose.mainClock.advanceTimeBy(after) else nextFrame()
                val button = writeButton()
                written = button
                val at = compose.onNodeWithText(button).fetchSemanticsNode().boundsInRoot.center
                compose.onNode(isRoot()).performTouchInput {
                    down(1, at)
                    up(1)
                    if (after == null) up(0)
                }
            }
            waitUntil { hasEditor() }
            waitUntil { compose.onAllNodesWithText("일기 쓰기", substring = true).fetchSemanticsNodes().isEmpty() }
            editor.performTextInput("$after 에 쓴 글")
            click("저장")
            waitForHome()
            val date = app.entryRows().single { it.content == "$after 에 쓴 글" }.date
            val expected = if (written == "오늘 일기 쓰기") "2027-01-15" else "2027-01-16"
            assertEquals("$after: 버튼 '$written'", expected, date)
            if (after != null && after > 0) assertEquals("1월 16일 일기 쓰기", written)
            compose.waitForIdle()
            assertEquals(1, titles().size)
        }
    }

    @Test
    fun `미는 도중이나 놓은 직후에 화면이 다시 만들어져도 하루만 제자리에 보인다`() {
        for (day in 14..16) app.addEntry("2027-01-$day", "${day}일의 일기")
        for (released in listOf(false, true)) for (distance in listOf(-150f, -280f, 280f)) inApp { scenario ->
            waitForText("15일의 일기")
            compose.mainClock.autoAdvance = false
            list.performTouchInput { hold(distance); if (released) up() }
            compose.mainClock.advanceTimeBy(32)
            assertEquals(2, titles().size)
            scenario.recreate()
            compose.mainClock.autoAdvance = true
            compose.waitUntil(10_000) { titles().isNotEmpty() }
            compose.waitForIdle()
            val day = compose.onNode(keyIsSelected()).fetchSemanticsNode()
                .config[SemanticsProperties.ContentDescription].single().substringAfter("월 ").substringBefore("일").toInt()
            waitForText("${day}일의 일기")
            assertTrue(titles().single().startsWith("1월 ${day}일"))
            assertEquals(0f, title.getBoundsInRoot().left.value - 20f, 1f)
            assertEquals(20f, compose.onNodeWithText("${day}일의 일기").getUnclippedBoundsInRoot().left.value, 20f)
            assertTrue(writeButton() == if (day == 15) "오늘 일기 쓰기" else "1월 ${day}일 일기 쓰기")
            // 그대로 계속 밀 수 있다.
            list.toNextDay()
            assertTrue(titles().single().startsWith("1월 ${day + 1}일"))
        }
    }

    @Test
    fun `미는 도중에 다른 손가락으로 날짜를 고르면 그 날짜가 선택되고 밀던 것은 무시한다`() {
        app.addEntry("2027-01-05", "멀리 있는 일기")
        inApp {
            waitForText(EMPTY)
            val far = day("2027년 1월 5일").fetchSemanticsNode().boundsInRoot.center
            frameByFrame {
                val root = compose.onNode(isRoot())
                root.performTouchInput { down(0, Offset(330f, 600f)); repeat(10) { moveBy(0, Offset(-15f, 0f), 16) } }
                nextFrame()
                root.performTouchInput { down(1, far); up(1) }
                nextFrame()
                root.performTouchInput { repeat(5) { moveBy(0, Offset(-28f, 0f), 16) }; up(0) }
            }
            assertDay("2027년 1월 5일", "1월 5일 (화)", "1월 5일 일기 쓰기", "멀리 있는 일기")
        }
    }

    @Test
    fun `미는 도중에 앱이 가려졌다가 다음 날 돌아오면 오늘만 제자리에 보이고 밀던 것은 무시한다`() {
        for (day in 14..17) app.addEntry("2027-01-$day", "${day}일의 일기")
        for (released in listOf(false, true)) {
            app.clock.set("2027-01-15T22:00")
            inApp { scenario ->
                waitForText("15일의 일기")
                compose.mainClock.autoAdvance = false
                list.performTouchInput { hold(-280f); if (released) up() }
                compose.mainClock.advanceTimeBy(32)
                assertEquals(2, titles().size)
                scenario.returnAt("2027-01-17T07:00")
                compose.mainClock.autoAdvance = true
                compose.waitForIdle()
                // 손을 늦게 떼어도 날짜가 더 바뀌지 않는다.
                if (!released) compose.onNode(isRoot()).performTouchInput { moveBy(Offset(-40f, 0f)); up() }
                assertDay("2027년 1월 17일", "1월 17일 (일) · 오늘", "오늘 일기 쓰기", "17일의 일기")
                list.toPreviousDay()
                assertDay("2027년 1월 16일", "1월 16일 (토)", "1월 16일 일기 쓰기", "16일의 일기")
            }
        }
    }

    @Test
    fun `멀리 있는 날짜를 누르거나 오늘을 누르면 사이의 날짜를 거치지 않는다`() {
        for (day in 5..15) app.addEntry("2027-01-%02d".format(day), "${day}일의 일기")
        inApp {
            waitForText("15일의 일기")
            for ((tap, from, to) in listOf(
                Triple(day("2027년 1월 5일"), "1월 15일 (금) · 오늘", "1월 5일 (화)"),
                Triple(compose.onNodeWithText("오늘"), "1월 5일 (화)", "1월 15일 (금) · 오늘"),
            )) frameByFrame {
                tap.performClick()
                var frames = 0
                while (titles() != listOf(to)) {
                    assertEquals(listOf(from), titles())
                    assertBodiesShown()
                    assertTrue("넘어가지 않는다", frames++ < 500)
                    nextFrame()
                }
                repeat(30) {
                    assertEquals(listOf(to), titles())
                    assertBodiesShown()
                    nextFrame()
                }
            }
            assertDay("2027년 1월 15일", "1월 15일 (금) · 오늘", "오늘 일기 쓰기", "15일의 일기")
        }
    }

    @Test
    fun `새로 고른 날짜의 일기를 읽기 전에는 옆 날짜를 먼저 읽었어도 앞의 일기를 치우지 않는다`() {
        for (day in 10..28) app.addEntry("2027-01-$day", "${day}일의 일기")
        val viewModel = HomeViewModel(SavedStateHandle(), app.store, app.time, app.salvage, app.theme, app.notices)
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        scope.launch {
            viewModel.days.filter { it.isNotEmpty() }.collect { days ->
                assertTrue("${viewModel.selected.value} 없이 ${days.keys}", viewModel.selected.value in days)
            }
        }
        for (day in listOf(10, 20, 11, 28, 15, 22, 10, 27)) {
            val date = LocalDate.of(2027, 1, day)
            viewModel.select(date)
            await { viewModel.days.first { date in it } }
        }
        scope.cancel()
    }

    @Test
    @Config(qualifiers = HALF_SCREEN)
    fun `화면을 나눠 써서 목록이 가려져도 날짜 줄을 밀면 하루씩 옮겨 간다`() = inApp {
        title.assertIsDisplayed()
        // 오른쪽에는 쓰기 버튼이 떠 있어 왼쪽에서 민다.
        title.toPreviousDay()
        day("2027년 1월 14일").assertIsSelected()
        assertEquals(listOf("1월 14일 (목)"), titles())
    }

    // 도구

    private fun SemanticsNodeInteraction.toNextDay(millis: Long = 200) = flick(300f, 60f, millis)

    private fun SemanticsNodeInteraction.toPreviousDay(millis: Long = 200) = flick(60f, 300f, millis)

    private fun SemanticsNodeInteraction.flick(from: Float, to: Float, millis: Long) {
        performTouchInput {
            val y = minOf(centerY, 100f)
            swipe(Offset(from, y), Offset(to, y), millis)
        }
        compose.waitForIdle()
    }

    /** 움직이는 중에는 목록이 둘이라 화면 전체의 좌표로 민다. */
    private fun flickOnRoot(distance: Float) = compose.onNode(isRoot()).performTouchInput {
        swipe(Offset(192f - distance / 2, 600f), Offset(192f + distance / 2, 600f), 64)
    }

    /** 누른 채 천천히 [distance]만큼 옆으로 민다. 놓지 않는다. */
    private fun TouchInjectionScope.hold(distance: Float) {
        down(Offset(if (distance < 0) 340f else 44f, minOf(centerY, 100f)))
        repeat(10) { moveBy(Offset(distance / 10, 0f), 30) }
    }

    /** 지금 그려진 날짜 줄. 멈춰 있으면 하나다. */
    private fun titles(): List<String> = compose.onAllNodes(keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes()
        .map { it.config[SemanticsProperties.Text].single().text }
        .filter { it.contains("일 (") }

    private fun writeButton(): String = compose.onAllNodesWithText("일기 쓰기", substring = true)
        .fetchSemanticsNodes().single().config[SemanticsProperties.Text].single().text

    private fun keyIsSelected() = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)

    /** 화면에 보이는 날짜마다 그날의 일기가 함께 있다. */
    private fun assertBodiesShown() {
        assertFalse(exists(EMPTY))
        for (title in titles()) {
            val day = title.substringAfter("월 ").substringBefore("일")
            assertTrue("$title 의 일기가 없다", exists("${day}일의 일기"))
        }
    }

    /** 달력의 선택, 날짜 줄, 쓰기 버튼, 목록이 모두 같은 날짜이고 옆 날짜는 남아 있지 않다. */
    private fun assertDay(date: String, title: String, button: String, body: String) {
        waitForText(body)
        compose.waitForIdle()
        val selected = compose.onNode(keyIsSelected()).fetchSemanticsNode()
        assertTrue("달력 선택", selected.config[SemanticsProperties.ContentDescription].single().startsWith("$date "))
        assertEquals(listOf(title), titles())
        assertEquals(button, writeButton())
        compose.onNodeWithText(body).assertIsDisplayed()
        assertEquals("목록 수", 1, compose.onAllNodes(keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().size)
        assertEquals(20f, compose.onNodeWithText(title).getUnclippedBoundsInRoot().left.value, 20f)
    }
}
