package com.localdiary.app

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.BackupEntry
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.BackupWriter
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val OVERDUE = "30일 넘게 백업하지 않은 일기가 있어요"
private const val NOW = "백업하기"
private const val MAKE = "백업 파일 만들기"

/** 오래 백업하지 않았을 때 메인에 나오는 한 줄(R16). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class BackupNoticeTest : HomeScreenTest() {
    private val file = Uri.parse("content://files/1")
    private val notice get() = compose.onNodeWithText(OVERDUE)

    /** 그날의 일기를 처음 읽는 동안에는 입력칸이 없다. */
    private val quick: SemanticsNodeInteraction
        get() {
            val field = hasSetTextAction() and hasAnyAncestor(hasScrollToIndexAction())
            waitUntil { compose.onAllNodes(field).fetchSemanticsNodes().size == 1 }
            return compose.onNode(field)
        }

    // 언제 나오는지

    @Test
    fun `29일이 지났으면 없고 30일이 되기 직전까지 없다가 꼭 30일에 나온다`() {
        app.addEntry("2027-01-15", "일기")
        val written = app.entryRows().single().updatedAt
        for ((passed, shown) in listOf(
            Duration.ZERO to false,
            Duration.ofDays(29) to false,
            Duration.ofDays(30).minusMillis(1) to false,
            Duration.ofDays(30) to true,
            Duration.ofDays(400) to true,
        )) {
            setNow(written + passed.toMillis())
            inApp { assertNotice(shown, "$passed") }
        }
    }

    @Test
    fun `메인을 보는 사이에 30일이 되면 바로 나온다`() {
        app.addEntry("2027-01-15", "일기")
        setNow(app.entryRows().single().updatedAt + Duration.ofDays(30).toMillis() - 30_000)
        inApp {
            assertNotice(false)
            app.clock.advance(Duration.ofSeconds(30))
            compose.waitForIdle()
            passTime(29_000)
            assertNotice(false, "아직 예약한 시각이 아니다")
            passTime(2_000)
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `앱을 켜 둔 채 다른 앱에 갔다가 30일 뒤에 돌아오면 나온다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            assertNotice(false)
            scenario.returnAt("2027-02-13T09:00")
            assertNotice(false)
            scenario.returnAt("2027-02-14T09:00")
            waitForText(OVERDUE)
            waitForText("2월 14일 (일) · 오늘")
            scenario.recreate()
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `폰 날짜가 뒤로 가서 고친 시각이 미래여도 오류 없이 나오지 않고 오래된 다른 일기는 알린다`() {
        add("미래", updatedAt = 253_402_300_799_999)
        inApp {
            waitForText("미래")
            assertNotice(false)
        }
        add("오래된 일기", updatedAt = app.time.now() - Duration.ofDays(30).toMillis())
        inApp { scenario ->
            waitForText(OVERDUE)
            // 안내가 나온 채 날짜가 뒤로 가면 사라진다.
            scenario.returnAt("2026-01-15T09:00")
            waitUntil { !exists(OVERDUE) }
        }
    }

    // 백업과 복구

    @Test
    fun `백업하고 돌아온 메인에는 안내가 한 장면도 보이지 않고 쓰거나 고치면 그때부터 30일 뒤에 다시 나온다`() {
        app.addEntry("2027-01-15", "첫 일기")
        app.clock.set("2027-03-01T09:00")
        inApp { scenario ->
            click(OVERDUE)
            backUpOnScreen(scenario)
            frameByFrame {
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                framesUntil {
                    assertFalse("백업했는데 안내가 보였다", exists(OVERDUE))
                    exists("오늘 일기 쓰기")
                }
                repeat(40) { nextFrame(); assertFalse(exists(OVERDUE)) }
            }
            waitForHome()

            // 고치기
            app.clock.set("2027-03-10T09:00")
            edit("첫 일기", "고친 첫 일기")
            scenario.returnAt("2027-04-08T09:00")
            assertNotice(false, "고치고 29일")
            scenario.returnAt("2027-04-09T09:00")
            waitForText(OVERDUE)
            backUp()
            waitUntil { !exists(OVERDUE) }

            // 새로 쓰기
            quick.performTextInput("둘째 일기")
            click("저장")
            waitUntil { app.entryRows().size == 2 }
            scenario.returnAt("2027-05-08T09:00")
            assertNotice(false, "쓰고 29일")
            scenario.returnAt("2027-05-09T09:00")
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `백업이 실패하면 안내가 그대로이고 마지막 백업 날짜도 실패나 취소로 바뀌지 않는다`() {
        app.addEntry("2027-01-15", "첫 일기")
        backUp()
        app.addEntry("2027-01-16", "둘째 일기")
        app.clock.set("2027-03-01T09:00")
        inApp { scenario ->
            click(OVERDUE)
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 2개, 휴지통 0개")
            app.backupFiles.write = { throw IOException() }
            waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
            compose.onNodeWithText(MAKE).performClick()
            scenario.choose(file)
            waitForText("백업하지 못했어요. 방금 만든 파일은 쓰지 말고 다시 백업해 주세요.")
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 2개, 휴지통 0개")
            app.backupFiles.reset()
            compose.onNodeWithText(MAKE).performClick()
            scenario.choose(null)
            compose.waitForIdle()
            waitForText("마지막 백업: 2027년 1월 15일\n지금 일기 2개, 휴지통 0개")
            scenario.pressBack()
            waitForHome()
            assertNotice(true)
            openBackup()
            backUpOnScreen(scenario)
            waitForText("마지막 백업: 2027년 3월 1일\n지금 일기 2개, 휴지통 0개")
        }
    }

    @Test
    fun `백업하는 사이에 고친 일기는 백업하지 않은 것으로 남아 30일 뒤에 안내가 나온다`() {
        app.addEntry("2027-01-15", "고칠 일기")
        val uid = app.entryRows().single().uid
        val opened = CountDownLatch(1)
        val resume = CountDownLatch(1)
        app.backupFiles.write = { uri ->
            opened.countDown()
            check(resume.await(20, TimeUnit.SECONDS))
            app.backupFiles.defaultWrite(uri)
        }
        app.backup.backUp(file)
        waitUntil { opened.count == 0L }
        await { app.store.startWriting(uid, null) {}!!.let { it.edit("백업 중에 고친 글"); it.save() } }
        resume.countDown()
        waitUntil { app.backup.state.value is BackupState.BackedUp }
        app.backup.dismiss()
        assertEquals(listOf("백업 중에 고친 글" to 0), app.entryRows().map { it.content to it.backedUp })
        app.clock.set("2027-02-20T09:00")
        inApp { waitForText(OVERDUE) }
    }

    @Test
    fun `빈 폰에 30일 넘은 일기가 든 파일을 복구하면 안내가 나오지 않는다`() {
        putFile("복구한 일기", updatedAt = app.time.now() - Duration.ofDays(100).toMillis())
        inApp { scenario ->
            openBackup()
            compose.onNodeWithText("백업 파일에서 복구하기").performClick()
            scenario.choose(file)
            click("합치기")
            waitForText("새로 추가 1개, 최신 내용으로 바뀜 0개, 휴지통에서 되살림 0개, 그대로 0개")
            scenario.pressBack()
            waitForHome()
            waitForText("복구한 일기")
            assertNotice(false)
        }
    }

    @Test
    fun `폰 날짜가 앞서 있을 때 백업하고 바로잡은 뒤에도 새 일기가 30일 지나면 나온다`() {
        app.clock.set("2030-01-01T09:00")
        app.addEntry("2027-01-15", "앞선 날짜에 쓴 일기")
        backUp()
        app.clock.set("2027-01-15T09:00")
        app.addEntry("2027-01-15", "바로잡고 쓴 일기")
        app.clock.set("2027-02-13T09:00")
        inApp { scenario ->
            assertNotice(false)
            scenario.returnAt("2027-02-14T09:00")
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `휴지통의 일기로는 나오지 않고 지우면 사라지며 되살리면 다시 나온다`() {
        app.addEntry("2027-01-15", "오래된 일기")
        app.clock.set("2027-03-01T09:00")
        inApp { scenario ->
            waitForText(OVERDUE)
            clickDayOf("2027년 1월 15일")
            click("오래된 일기")
            waitForText("수정")
            click("삭제")
            waitForText("그대로 두기")
            compose.onAllNodes(hasText("삭제"))[1].performClick()
            waitForHome()
            assertNotice(false)
            openTrash()
            click("오래된 일기")
            click("되살리기")
            waitForText("휴지통이 비어 있어요.")
            scenario.pressBack()
            waitForHome()
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `백업에 들어가지 않는 빈 일기 때문에 안내가 나오거나 남지 않는다`() {
        val old = app.time.now() - Duration.ofDays(60).toMillis()
        add("", updatedAt = old)
        add(" \n\u3000", updatedAt = old + 1)
        inApp {
            assertNotice(false)
            // 눈에 보이지 않아도 백업에 들어가는 글은 센다.
            add(" \uFEFF", updatedAt = old + 2)
            add("보통 일기", updatedAt = old + 3)
            app.database.invalidationTracker.refreshAsync()
            waitForText(OVERDUE)
            backUp()
            waitUntil { !exists(OVERDUE) }
        }
        assertEquals(listOf(0, 0, 1, 1), app.entryRows().map { it.backedUp })
        inApp { assertNotice(false) }
    }

    @Test
    fun `오래 쓰다 만 글은 일기가 된 뒤부터 세고 백업하면 사라진다`() {
        inApp { scenario ->
            quick.performTextInput("오래 둔 글")
            letDraftRun()
            assertEquals(listOf("오래 둔 글"), app.draftTexts())
            // 시계만 흘러서는 일기가 아니므로 세지 않는다. 다음 날 돌아오면 일기가 되고, 쓴 지 30일이 넘었다.
            assertNotice(false)
            scenario.returnAt("2027-02-20T09:00")
            waitForText(OVERDUE)
            backUp()
            waitUntil { !exists(OVERDUE) }
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `저장하지 못한 임시 글이 있어도 저장할 수 있게 된 뒤 백업하면 안내가 사라진다`() {
        app.addEntry("2027-01-15", "원래 글")
        val uid = app.entryRows().single().uid
        check(await { app.store.putDraft(uid, LocalDate.of(2027, 1, 15), "고치다 만 글") })
        app.clock.set("2027-03-01T09:00")
        app.breakEntryWrites()
        inApp {
            waitForText(OVERDUE)
            backUp()
            // 고치다 만 글만 파일에 들어갔고 폰의 일기에는 표시하지 못했다. 백업했다고 하지 않는다.
            assertNotice(true)
            app.repairEntryWrites()
            backUp()
            waitUntil { !exists(OVERDUE) }
        }
        assertEquals(listOf("고치다 만 글" to 1), app.entryRows().map { it.content to it.backedUp })
    }

    @Test
    fun `안내에 쓸 것을 읽지 못하면 안내만 없고 메인의 다른 부분은 그대로다`() {
        val old = app.time.now() - Duration.ofDays(60).toMillis()
        // 폰이 한 번에 읽을 수 있는 크기를 넘는 일기. 오늘의 목록에는 없다.
        add("가".repeat(3_000_000), updatedAt = old, date = "2027-01-04")
        app.addEntry("2027-01-15", "오늘 일기")
        inApp { scenario ->
            waitForText("오늘 일기")
            assertNotice(false)
            waitUntil { spoken("2027년 1월 15일").contains("일기 1개") }
            app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET content = '줄인 글' WHERE date = '2027-01-04'")
            // 돌아오면 다시 읽는다.
            scenario.hideAndShow()
            waitForText(OVERDUE)
        }
    }

    @Test
    fun `일기를 읽지 못하게 되면 나와 있던 안내도 사라지고 되면 돌아온다`() {
        addOld()
        inApp { scenario ->
            waitForText(OVERDUE)
            app.breakReads("entries")
            scenario.hideAndShow()
            waitUntil { !exists(OVERDUE) }
            waitForText("일기를 불러오지 못했어요.")
            app.repairReads("entries")
            scenario.hideAndShow()
            waitForText(OVERDUE)
        }
    }

    // 누르기

    @Test
    fun `누르면 백업 화면이 열리고 쓰던 글은 쓰던 날짜의 일기로 먼저 저장된다`() {
        addOld()
        inApp { scenario ->
            waitForText(OVERDUE)
            assertEquals("폰 알림을 쓰지 않는다", 0, shadowOf(app.getSystemService(NotificationManager::class.java)).size())
            clickDayOf("2027년 1월 8일")
            quick.performTextInput("누르기 전에 쓴 글")
            waitForText("넓게 쓰기")
            click(NOW)
            waitForText(MAKE)
            assertEquals(
                listOf("2027-01-08"),
                app.entryRows().filter { it.content == "누르기 전에 쓴 글" }.map { it.date },
            )
            assertEquals(emptyList<String>(), app.draftTexts())
            scenario.pressBack()
            waitForHome()
            assertNotice(true)
            day("2027년 1월 8일").assertIsSelected()
        }
    }

    @Test
    fun `쓰던 글을 저장하지 못하면 눌러도 백업 화면이 열리지 않는다`() {
        addOld()
        inApp {
            waitForText(OVERDUE)
            quick.performTextInput("저장되지 않은 글")
            app.breakEntryWrites()
            click(OVERDUE)
            waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
            compose.waitForIdle()
            assertFalse(exists(MAKE))
            assertEquals("저장되지 않은 글", quick.text())
        }
    }

    // 모양

    @Test
    fun `맨 윗줄과 달력 사이의 한 줄이고 달력과 목록을 가리지 않는다`() {
        addOld()
        inApp {
            waitForText(OVERDUE)
            compose.waitForIdle()
            val bounds = notice.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$bounds", bounds.top >= compose.onNodeWithText("2027년 1월").getUnclippedBoundsInRoot().bottom)
            assertTrue("$bounds", bounds.bottom <= compose.onNodeWithText("월").getUnclippedBoundsInRoot().top)
            assertEquals("한 줄", 48f, (bounds.bottom - bounds.top).value, 0.5f)
            assertEquals("달력만큼 넓게 누를 수 있다", 368f, (bounds.right - bounds.left).value, 0.5f)
            assertExpanded()
            assertSettled()
            quick.assertIsDisplayed()
            compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
            // 목록을 밀어도 달력과 함께 남는다.
            pushUp()
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            notice.assertIsDisplayed()
            // 화면 읽기 기능은 두 글자를 한 버튼으로 읽는다.
            val spoken = notice.fetchSemanticsNode().config
            assertEquals(listOf(OVERDUE, NOW), spoken[SemanticsProperties.Text].map { it.text })
            assertEquals(Role.Button, spoken[SemanticsProperties.Role])
            assertTrue(SemanticsActions.OnClick in spoken)
        }
    }

    @Test
    fun `글을 쓰거나 목록을 민 채 안내가 나오고 사라져도 글, 커서, 목록의 자리, 줄어든 달력이 그대로다`() {
        repeat(20) { app.addEntry("2027-01-15", "일기 ${it + 1}번") }
        backUp()
        inApp { scenario ->
            waitForText("일기 1번")
            quick.performTextInput("쓰던 글")
            scenario.keyboardHeight(300)
            compose.waitForIdle()
            makeOld()
            waitForText(OVERDUE)
            compose.waitForIdle()
            assertEquals("쓰던 글", quick.text())
            quick.assertIsDisplayed().assertIsFocused()
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
            assertTrue(quick.getUnclippedBoundsInRoot().bottom <= compose.onNodeWithText("저장").getUnclippedBoundsInRoot().top)
            makeBackedUp()
            waitUntil { !exists(OVERDUE) }
            assertEquals("쓰던 글", quick.text())
            quick.assertIsFocused()

            scenario.keyboardHeight(0)
            click("저장")
            waitUntil { exists("오늘 일기 쓰기") }
            // 저장했다는 안내가 손가락을 막지 않게 사라지기를 기다린다.
            waitForNotice("1월 15일 일기로 저장했어요.")
            compose.mainClock.advanceTimeBy(10_000)
            waitUntil { !hasNotice("1월 15일 일기로 저장했어요.") }
            pushUp()
            pushUp()
            compose.waitForIdle()
            val offset = listOffset()
            assertTrue(offset > 0)
            makeOld()
            waitForText(OVERDUE)
            compose.waitForIdle()
            assertEquals(offset, listOffset(), 0f)
            makeBackedUp()
            waitUntil { !exists(OVERDUE) }
            compose.waitForIdle()
            assertEquals(offset, listOffset(), 0f)
            assertFolded("2027년 1월 15일", others = "2027년 1월 8일")
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun `좁은 화면에서 글자가 가장 커도 안내가 잘리지 않고 달력과 입력칸이 보인다`() {
        addOld()
        inApp {
            waitForText(OVERDUE)
            compose.waitForIdle()
            val bounds = notice.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("$bounds", bounds.left.value >= 0 && bounds.right.value <= 320)
            for (text in listOf(OVERDUE, NOW)) {
                val part = compose.onNode(hasText(text), useUnmergedTree = true)
                assertFalse(text, part.layout().isCut())
                val at = part.getUnclippedBoundsInRoot()
                assertTrue("$text $at $bounds", at.top >= bounds.top && at.bottom <= bounds.bottom && at.right.value <= 300)
            }
            day("2027년 1월 1일").assertIsDisplayed()
            compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
            quick.assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = HALF_SCREEN)
    fun `나눠 쓰는 낮은 화면에서는 달력보다 안내가 먼저 숨고 날짜와 두 줄은 늘 보인다`() = checkLowScreen(keyboard = 140)

    @Test
    @Config(qualifiers = "w384dp-h560dp", fontScale = 2f)
    fun `낮은 화면에서 글자가 가장 커도 달력보다 안내가 먼저 숨고 날짜와 두 줄은 늘 보인다`() = checkLowScreen(keyboard = 240)

    private fun checkLowScreen(keyboard: Int) {
        addOld()
        inApp { scenario ->
            waitForText("오늘 일기 쓰기")
            compose.waitForIdle()
            assertTrue("달력", day("2027년 1월 1일").isShown())
            // 낮은 화면에서는 입력칸의 가운데를 쓰기 버튼이 가릴 수 있다.
            quick.performTouchInput { down(Offset(20f, centerY)); up() }
            waitForText("넓게 쓰기")
            quick.performTextInput("1\n2")
            val seen = mutableSetOf<Pair<Boolean, Boolean>>()
            for (height in 0..keyboard step 2) {
                scenario.keyboardHeight(height)
                compose.waitForIdle()
                val calendar = day15Shown()
                val shown = noticeShown()
                seen += calendar to shown
                assertTrue("$height: 달력은 숨었는데 안내가 남았다", calendar || !shown)
                compose.onNodeWithText("1월 15일 (금) · 오늘").assertIsDisplayed()
                assertTrue("$height: 두 줄", quick.getUnclippedBoundsInRoot().bottom <= compose.onNodeWithText("저장").getUnclippedBoundsInRoot().top)
                assertTrue("$height: 두 줄", quick.fetchSemanticsNode().size.height >= quick.layout().getLineBottom(1))
            }
            // 셋을 모두 지났어야 시험한 것이다.
            assertEquals(setOf(true to true, true to false, false to false), seen)
        }
    }

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드의 안내는 무채색이다`() = checkColors(background = Color(0xFFFFFFFF), text = Color(0xFF1A1A1A), second = Color(0xFF595959))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드의 안내는 무채색이다`() = checkColors(background = Color(0xFF121212), text = Color(0xFFEDEDED), second = Color(0xFFB3B3B3))

    private fun checkColors(background: Color, text: Color, second: Color) {
        addOld()
        inApp {
            waitForText(OVERDUE)
            compose.waitForIdle()
            val pixels = notice.captureToImage().toPixelMap()
            assertEquals(background, pixels[0, 0])
            assertEquals(emptyList<Int>(), pixels.rows { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.01f })
            assertEquals(second, compose.onNode(hasText(OVERDUE), useUnmergedTree = true).color())
            assertEquals(text, compose.onNode(hasText(NOW), useUnmergedTree = true).color())
            val arrow = pixels.columns { it != background }.last()
            val label = compose.onNode(hasText(NOW), useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue("$arrow $label", arrow > label.right.value)
        }
    }

    // 도구

    private fun setNow(millis: Long) = app.clock.advance(Duration.ofMillis(millis - app.time.now()))

    /** 안내가 나올 수 있는 조회가 끝난 뒤에 본다. */
    private fun assertNotice(shown: Boolean, message: String = "") {
        await { runCatching { app.store.watchOldestNotBackedUp().first() } }
        waitUntil { exists("오늘 일기 쓰기") || exists("저장") || exists("오늘") }
        compose.waitForIdle()
        if (shown) waitForText(OVERDUE)
        compose.waitForIdle()
        assertEquals(message, shown, exists(OVERDUE))
    }

    private fun SemanticsNodeInteraction.isShown() = runCatching { assertIsDisplayed() }.isSuccess

    private fun noticeShown() = exists(OVERDUE) && notice.isShown()

    private fun day15Shown() = hasDay("2027년 1월 15일") && day("2027년 1월 15일").isShown()

    /** 오늘이 3월이면 1월까지 넘긴 뒤 누른다. */
    private fun clickDayOf(date: String) {
        for (month in listOf("2027년 2월", "2027년 1월")) if (!hasDay(date)) previousMonth(month)
        clickDay(date)
        compose.waitForIdle()
    }

    private fun add(content: String, updatedAt: Long, date: String = "2027-01-15") =
        app.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO entries VALUES (NULL, ?, ?, ?, 1, ?, NULL, 0)",
            arrayOf<Any?>(UUID.randomUUID().toString(), date, content, updatedAt),
        )

    private fun addOld() = add("오래된 일기", updatedAt = app.time.now() - Duration.ofDays(31).toMillis())

    /** 화면을 보는 사이에 30일이 지난 것과 같은 상태로 만든다. */
    private fun makeOld() = change("UPDATE entries SET backedUp = 0, updatedAt = 1 WHERE id = 1")

    private fun makeBackedUp() = change("UPDATE entries SET backedUp = 1")

    private fun change(sql: String) {
        app.database.openHelper.writableDatabase.execSQL(sql)
        app.database.invalidationTracker.refreshAsync()
    }

    private fun backUp() {
        app.backup.backUp(file)
        val result = await { app.backup.state.first { it !is BackupState.Working } }
        assertTrue("$result", result is BackupState.BackedUp)
        app.backup.dismiss()
    }

    private fun edit(from: String, to: String) {
        val row = app.entryRows().single { it.content == from }
        await { app.store.startWriting(row.uid, null) {}!!.let { it.edit(to); it.save() } }
    }

    private fun putFile(content: String, updatedAt: Long) {
        val out = ByteArrayOutputStream()
        BackupWriter(out, app.time.now())
            .apply { add(BackupEntry("00000000-0000-4000-8000-000000000001", LocalDate.of(2027, 1, 15), content, 1, updatedAt, false)) }
            .finish()
        app.backupFiles.contents[file] = out.toByteArray()
    }

    private fun backUpOnScreen(scenario: ActivityScenario<MainActivity>) {
        waitForText(MAKE)
        waitUntil { compose.onNodeWithText(MAKE).isEnabled() }
        compose.onNodeWithText(MAKE).performClick()
        scenario.choose(file)
        waitUntil { compose.onAllNodes(hasText("백업했어요.", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    /** 파일 창에서 [uri]를 골랐다. `null`이면 취소했다. */
    private fun ActivityScenario<MainActivity>.choose(uri: Uri?) {
        compose.waitForIdle()
        onActivity {
            val intent = shadowOf(it).nextStartedActivityForResult.intent
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            shadowOf(it).receiveResult(intent, result, uri?.let { chosen -> Intent().setData(chosen) })
        }
    }
}
