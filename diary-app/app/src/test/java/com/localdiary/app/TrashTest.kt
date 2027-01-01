package com.localdiary.app

import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

private const val EMPTY_TRASH = "휴지통이 비어 있어요."
private const val ASK_TRASH = "이 일기를 삭제할까요? 휴지통에서 30일 동안 되살릴 수 있어요."
private const val ASK_FOREVER = "이 일기를 완전히 삭제할까요? 되돌릴 수 없어요."
private const val GONE = "휴지통에서 완전히 사라진 일기예요."

/** 휴지통 화면과 휴지통 일기의 읽기 화면(R15). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class TrashTest : HomeScreenTest() {
    // 메뉴

    @Test
    fun `메뉴에는 휴지통만 있고 누르면 휴지통이 열리며 뒤로 가면 메인이다`() = inApp { scenario ->
        assertFalse(exists("휴지통"))
        compose.onNodeWithContentDescription("메뉴").performClick()
        waitForText("휴지통")
        val items = compose.onAllNodes(hasAnyAncestor(isPopup()) and keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
        assertEquals(listOf("휴지통"), items)

        // 뒤로 가기는 메뉴만 닫는다.
        compose.runOnUiThread { pressBackOnTopWindow() }
        waitUntil { !exists("휴지통") }
        compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
        openTrash()
        waitForText(EMPTY_TRASH)
        compose.onNodeWithText("지운 일기는 30일 뒤에 완전히 사라져요.\n앱을 오래 열지 않으면 더 오래 남아 있어요.").assertIsDisplayed()
        scenario.pressBack()
        waitForHome()
        assertFalse(exists("휴지통"))

        openTrash()
        waitForText(EMPTY_TRASH)
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
        waitForHome()
    }

    @Test
    fun `글을 쓰다가 메뉴를 펼치기만 하면 저장하지 않고 입력칸에 남는다`() = inApp {
        // 입력칸은 그날의 일기를 읽은 뒤에 나온다.
        waitForText("이 날 쓴 일기가 없어요.")
        compose.onNode(hasSetTextAction()).performTextInput("쓰던 글")
        compose.onNodeWithContentDescription("메뉴").performClick()
        waitForText("휴지통")
        letDraftRun()
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(listOf("쓰던 글"), app.draftTexts())
        click("휴지통")
        waitForText(EMPTY_TRASH)
        waitForNotice("1월 15일 일기로 저장했어요.")
        assertEquals(listOf("쓰던 글"), app.entryRows().map { it.content })
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp", fontScale = 2f)
    fun `글자가 가장 커도 오늘 버튼과 메뉴가 화면 안에 겹치지 않고 있다`() = inApp {
        previousMonth("2026년 12월")
        waitForText("오늘")
        val title = compose.onNodeWithText("2026년 12월")
        assertFalse(title.layout().hasVisualOverflow)
        val today = compose.onNodeWithText("오늘").assertIsDisplayed()
        assertFalse(today.layout().isCut())
        assertEquals(1, today.layout().lineCount)
        val menu = compose.onNodeWithContentDescription("메뉴").assertIsDisplayed().getUnclippedBoundsInRoot()
        val button = today.getUnclippedBoundsInRoot()
        assertTrue("$button $menu", title.getUnclippedBoundsInRoot().right <= button.left && button.right <= menu.left)
        assertTrue("$menu", menu.right.value <= 360 && (menu.right - menu.left).value >= 40)
    }

    // 목록

    @Test
    fun `지운 일기는 달력의 점과 목록에서 빠지고 휴지통에 30일 남음으로 나온다`() {
        app.addEntry("2027-01-15", "지울 일기")
        inApp {
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 1개") }
            assertTrue(day("2027년 1월 15일").marks().dot)
            trashFromHome("지울 일기")
            waitUntil { spoken("2027년 1월 15일").endsWith("일기 없음") }
            assertFalse(day("2027년 1월 15일").marks().dot)
            waitForText("이 날 쓴 일기가 없어요.")
            assertFalse(exists("지울 일기"))

            openTrash()
            waitForText("지울 일기")
            compose.onNodeWithText("2027년 1월 15일 (금)").assertIsDisplayed()
            compose.onNodeWithText("30일 남음").assertIsDisplayed()
            assertFalse(exists(EMPTY_TRASH))
        }
    }

    @Test
    fun `휴지통에는 최근에 지운 일기가 위에 있고 일기마다 세 줄까지 보인다`() {
        app.addEntry("2026-12-20", "먼저 지운 일기\n2\n3\n4")
        app.addEntry("2027-01-12", "나중에 지운 일기")
        trash("먼저 지운 일기\n2\n3\n4")
        app.clock.advance(Duration.ofDays(2))
        trash("나중에 지운 일기")
        inApp {
            openTrash()
            waitForText("나중에 지운 일기")
            val first = compose.onNodeWithText("나중에 지운 일기").getUnclippedBoundsInRoot()
            val second = compose.onNodeWithText("먼저 지운 일기\n2\n3\n4").getUnclippedBoundsInRoot()
            assertTrue(first.bottom <= second.top)
            assertEquals(listOf("2027년 1월 12일 (화)", "30일 남음", "나중에 지운 일기"), rowTexts("나중에 지운 일기"))
            assertEquals(listOf("2026년 12월 20일 (일)", "28일 남음", "먼저 지운 일기\n2\n3\n4"), rowTexts("먼저 지운 일기\n2\n3\n4"))
            val content = compose.onNode(hasText("먼저 지운 일기\n2\n3\n4"), useUnmergedTree = true).layout()
            assertEquals(3, content.lineCount)
            assertTrue(content.isLineEllipsized(2))
        }
    }

    @Test
    fun `휴지통을 읽지 못하면 비어 있다고 하지 않고 알린다`() {
        addTrashed("지운 일기")
        inApp {
            app.breakReads("entries")
            openTrash()
            waitForText("일기를 불러오지 못했어요.")
            assertFalse(exists(EMPTY_TRASH))
            app.repairReads("entries")
        }
    }

    // 휴지통의 일기 읽기

    @Test
    fun `휴지통의 일기를 누르면 전체 글이 보이고 수정 대신 되살리기와 완전히 삭제가 있다`() {
        val long = (1..9).joinToString("\n") { "$it 번째 줄" }
        addTrashed(long)
        inApp { scenario ->
            openTrash()
            click(long)
            waitForText("되살리기")
            compose.onNodeWithText("완전히 삭제").assertIsDisplayed()
            assertFalse(exists("수정"))
            assertFalse(exists("삭제"))
            val text = compose.onNodeWithText(long).layout()
            assertEquals(9, text.lineCount)
            assertFalse(text.isLineEllipsized(8))
            compose.onNodeWithText("2027년 1월 15일 (금) 오전 9:00").assertIsDisplayed()
            scenario.pressBack()
            waitForText("30일 남음")
        }
    }

    @Test
    fun `되살리면 휴지통으로 돌아와 알리고 달력과 목록에 지우기 전 그대로 나온다`() {
        app.addEntry("2027-01-12", "되살릴 일기\n둘째 줄")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        trash("되살릴 일기\n둘째 줄")
        inApp { scenario ->
            openTrash()
            click("되살릴 일기\n둘째 줄")
            click("되살리기")
            waitForNotice("1월 12일 일기로 되살렸어요.")
            waitForText(EMPTY_TRASH)
            assertFalse(exists("수정"))
            assertEquals(before, app.entryRows())
            scenario.pressBack()
            waitForHome()
            waitUntil { spoken("2027년 1월 12일").endsWith("일기 1개") }
            assertTrue(day("2027년 1월 12일").marks().dot)
            clickDay("2027년 1월 12일")
            waitForText("되살릴 일기\n둘째 줄")
        }
    }

    @Test
    fun `올해가 아닌 일기를 되살리면 안내에 연도까지 적는다`() {
        addTrashed("지난해 일기", "2026-12-20")
        inApp {
            openTrash()
            click("지난해 일기")
            click("되살리기")
            waitForNotice("2026년 12월 20일 일기로 되살렸어요.")
        }
    }

    @Test
    fun `완전히 삭제는 물은 뒤 그 일기만 없애고 그대로 두기를 누르면 남는다`() {
        app.addEntry("2027-01-15", "산 일기")
        addTrashed("남을 지운 일기")
        addTrashed("없앨 일기")
        val before = app.entryRows()
        inApp {
            openTrash()
            click("없앨 일기")
            click("완전히 삭제")
            waitForText(ASK_FOREVER)
            click("그대로 두기")
            waitUntil { !exists(ASK_FOREVER) }
            compose.onNodeWithText("없앨 일기").assertIsDisplayed()
            assertEquals(before, app.entryRows())

            click("완전히 삭제")
            waitForText(ASK_FOREVER)
            click("삭제")
            waitUntil { exists("남을 지운 일기") && !exists("없앨 일기") && !exists("되살리기") }
            assertEquals(before.dropLast(1), app.entryRows())
            assertFalse("스스로 지운 것은 사라졌다고 알리지 않는다", hasNotice(GONE))
        }
    }

    @Test
    fun `되돌릴 수 없다는 말은 완전히 삭제할 때만 나온다`() {
        app.addEntry("2027-01-15", "산 일기")
        addTrashed("지운 일기")
        inApp { scenario ->
            click("산 일기")
            click("삭제")
            waitForText(ASK_TRASH)
            assertFalse(dialogText().contains("되돌릴 수 없"))
            click("그대로 두기")
            waitUntil { !exists(ASK_TRASH) }
            scenario.pressBack()
            waitForHome()
            openTrash()
            click("지운 일기")
            click("완전히 삭제")
            waitForText(ASK_FOREVER)
            assertTrue(dialogText().contains("되돌릴 수 없"))
        }
    }

    // 잇달아 누르기와 실패

    @Test
    fun `되살리기와 완전히 삭제를 잇달아 눌러도 먼저 누른 것만 된다`() {
        for (first in listOf("되살리기", "삭제")) {
            addTrashed("$first 먼저")
            inApp {
                openTrash()
                click("$first 먼저")
                waitForText("되살리기")
                click("완전히 삭제")
                waitForText(ASK_FOREVER)
                val gate = CompletableDeferred<Unit>()
                app.store.inOrder { gate.await() }
                frameByFrame {
                    // 창 뒤의 버튼과 창의 버튼을 화면이 바뀌기 전에 잇달아 누른다.
                    val buttons = listOf("되살리기", "삭제").sortedBy { it != first }.map { press(it) }
                    buttons.forEach { it() }
                    buttons.forEach { it() }
                    gate.complete(Unit)
                    await { app.store.inOrder {}.await() }
                }
                waitUntil { !exists("완전히 삭제") }
                val row = app.entryRows().singleOrNull { it.content == "$first 먼저" }
                if (first == "되살리기") assertEquals(null, row!!.trashDaysLeft) else assertEquals(null, row)
                compose.waitForIdle()
                assertFalse("나중에 누른 것의 결과를 알리지 않는다", hasNotice(GONE))
            }
        }
    }

    @Test
    fun `되살리지 못하면 읽기 화면에 남아 알리고 다시 누를 수 있다`() {
        addTrashed("지운 일기")
        inApp {
            openTrash()
            click("지운 일기")
            waitForText("되살리기")
            app.breakEntryWrites()
            click("되살리기")
            waitForNotice("되살리지 못했어요. 폰의 저장 공간을 확인해 주세요.")
            compose.onNodeWithText("지운 일기").assertIsDisplayed()
            assertEquals(30, app.entryRows().single().trashDaysLeft)
            app.repairEntryWrites()
            click("되살리기")
            waitForNotice("1월 15일 일기로 되살렸어요.")
            waitForText(EMPTY_TRASH)
        }
    }

    @Test
    fun `완전히 삭제하지 못하면 읽기 화면에 남아 알리고 다시 누를 수 있다`() {
        addTrashed("지운 일기")
        inApp {
            openTrash()
            click("지운 일기")
            app.breakEntryDeletes()
            repeat(2) {
                click("완전히 삭제")
                waitForText(ASK_FOREVER)
                click("삭제")
                waitUntil { !exists(ASK_FOREVER) }
                if (it == 0) {
                    waitForNotice("완전히 삭제하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
                    compose.onNodeWithText("지운 일기").assertIsDisplayed()
                    assertEquals(1, app.entryRows().size)
                    app.repairEntryDeletes()
                }
            }
            waitForText(EMPTY_TRASH)
            assertEquals(emptyList<Any>(), app.entryRows())
        }
    }

    @Test
    fun `날짜를 기록하지 못해 삭제하지 못하면 알리고 일기는 목록에 그대로 있다`() {
        app.addEntry("2027-01-15", "남을 일기")
        inApp { scenario ->
            click("남을 일기")
            waitForText("수정")
            app.breakSettingsWrites()
            app.clock.advance(Duration.ofDays(1))
            click("삭제")
            waitForText(ASK_TRASH)
            press("삭제", inDialog = true)()
            waitForNotice("삭제하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
            app.repairSettingsWrites()
            scenario.pressBack()
            waitForHome()
            waitForText("남을 일기")
            assertEquals(null, app.entryRows().single().trashDaysLeft)
        }
    }

    @Test
    fun `누르고 바로 화면을 나가도 실패한 것을 알린다`() {
        addTrashed("지운 일기")
        for ((name, notice) in listOf(
            "되살리기" to "되살리지 못했어요. 폰의 저장 공간을 확인해 주세요.",
            "삭제" to "완전히 삭제하지 못했어요. 폰의 저장 공간을 확인해 주세요.",
        )) inApp { scenario ->
            openTrash()
            click("지운 일기")
            click("완전히 삭제")
            waitForText(ASK_FOREVER)
            app.breakEntryWrites()
            app.breakEntryDeletes()
            val gate = CompletableDeferred<Unit>()
            app.store.inOrder { gate.await() }
            press(name)()
            if (exists(ASK_FOREVER)) click("그대로 두기")
            waitUntil { !exists(ASK_FOREVER) }
            scenario.pressBack()
            waitUntil { exists("30일 남음") && !exists("되살리기") }
            compose.waitForIdle()
            gate.complete(Unit)
            waitForNotice(notice)
            app.repairEntryWrites()
            app.repairEntryDeletes()
            assertEquals(30, app.entryRows().single().trashDaysLeft)
        }
    }

    // 날이 지날 때

    @Test
    fun `앱을 켜 둔 채 매일 돌아오면 29일째에는 남아 있고 30일째에 사라진다`() {
        app.addEntry("2027-01-15", "산 일기")
        addTrashed("지운 일기")
        inApp { scenario ->
            openTrash()
            waitForText("30일 남음")
            for (day in 1..29) {
                app.clock.advance(Duration.ofDays(1))
                repeat(2) { scenario.hideAndShow() }
                waitForText("${30 - day}일 남음")
            }
            assertEquals(2, app.entryRows().size)
            app.clock.advance(Duration.ofDays(1))
            scenario.hideAndShow()
            waitForText(EMPTY_TRASH)
            assertEquals(listOf("산 일기"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `매일 앱을 새로 켜도 하루에 한 번만 줄고 30일째에 사라진다`() {
        addTrashed("지운 일기")
        for (day in 1..30) {
            app.clock.advance(Duration.ofDays(1))
            repeat(2) { inApp { } }
            assertEquals("${day}일째", (30 - day).takeIf { it > 0 }, app.entryRows().singleOrNull()?.trashDaysLeft)
        }
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `쓰다 만 글이 남은 일기는 남은 날이 다 됐어도 앱을 켤 때 지워지지 않고 그 글로 되살아난다`() {
        addTrashed("지운 일기")
        val uid = app.entryRows().single().uid
        app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET trashDaysLeft = 1")
        app.database.openHelper.writableDatabase
            .execSQL("INSERT INTO drafts VALUES ('$uid', '2027-01-15', '고치던 글', 1, 1)")
        app.clock.advance(Duration.ofDays(3))
        inApp {
            waitForText("쓰다 만 일기를 저장했어요.")
            await { app.store.inOrder {}.await() }
            assertEquals(listOf("고치던 글" to null), app.entryRows().map { it.content to it.trashDaysLeft })
        }
    }

    @Test
    fun `휴지통의 일기를 읽는 사이에 남은 날이 다 되면 까닭을 알리고 휴지통으로 돌아온다`() {
        for (asking in listOf(false, true)) {
            addTrashed("지운 일기")
            app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET trashDaysLeft = 1")
            inApp { scenario ->
                openTrash()
                click("지운 일기")
                waitForText("되살리기")
                if (asking) {
                    click("완전히 삭제")
                    waitForText(ASK_FOREVER)
                }
                app.clock.advance(Duration.ofDays(1))
                scenario.hideAndShow()
                waitForNotice(GONE)
                waitForText(EMPTY_TRASH)
                assertFalse(exists(ASK_FOREVER))
                assertEquals(emptyList<Any>(), app.entryRows())
            }
        }
    }

    @Test
    fun `남은 날이 다 되어 지워진 직후에 되살리기를 누르면 되살렸다고 하지 않는다`() {
        addTrashed("지운 일기")
        inApp {
            openTrash()
            click("지운 일기")
            waitForText("되살리기")
            val gate = CompletableDeferred<Unit>()
            app.store.inOrder {
                gate.await()
                app.database.entries().deleteForever(app.entryRows().single().uid)
            }
            press("되살리기")()
            gate.complete(Unit)
            waitForNotice(GONE)
            waitForText(EMPTY_TRASH)
            assertFalse(exists("1월 15일 일기로 되살렸어요."))
        }
    }

    // 시스템이 앱을 끝낼 때

    @Test
    fun `되살리는 사이에 시스템이 앱을 끝내면 수정 화면이 아니라 휴지통으로 돌아온다`() {
        addTrashed("지운 일기")
        throughSystemKill(
            before = {
                openTrash()
                click("지운 일기")
                waitForText("되살리기")
            },
            away = { await { app.store.restore(app.entryRows().single().uid) } },
        ) {
            waitForText(EMPTY_TRASH)
            assertFalse(exists("수정"))
        }
    }

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 휴지통 일기는 되살리기 버튼으로 열린다`() {
        addTrashed("지운 일기")
        throughSystemKill(
            before = {
                openTrash()
                click("지운 일기")
                waitForText("되살리기")
            },
        ) {
            waitForText("되살리기")
            compose.onNodeWithText("지운 일기").assertIsDisplayed()
            assertFalse(exists("수정"))
        }
    }

    // 모양

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드에서 빨강은 확인 창의 삭제에만 있다`() =
        checkColors(background = Color(0xFFFFFFFF), text = Color(0xFF1A1A1A), second = Color(0xFF595959), red = Color(0xFFB23A3A))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드에서 빨강은 확인 창의 삭제에만 있다`() =
        checkColors(background = Color(0xFF121212), text = Color(0xFFEDEDED), second = Color(0xFFB3B3B3), red = Color(0xFFE8918B))

    private fun checkColors(background: Color, text: Color, second: Color, red: Color) {
        addTrashed("지운 일기")
        inApp {
            openTrash()
            waitForText("지운 일기")
            compose.waitForIdle()
            val pixels = compose.onNodeWithText("지운 일기").captureToImage().toPixelMap()
            assertEquals(background, pixels[0, 0])
            fun part(name: String) = compose.onNode(hasText(name), useUnmergedTree = true).color()
            assertEquals(text, part("지운 일기"))
            assertEquals(second, part("30일 남음"))
            assertEquals(second, part("2027년 1월 15일 (금)"))
            click("지운 일기")
            waitForText("되살리기")
            assertEquals(text, compose.onNodeWithText("되살리기").color())
            assertEquals(text, compose.onNodeWithText("완전히 삭제").color())
            click("완전히 삭제")
            waitForText(ASK_FOREVER)
            assertEquals(red, compose.onNodeWithText("삭제").color())
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun `좁은 화면에서 글자가 가장 커도 남은 날과 버튼이 잘리지 않는다`() {
        addTrashed("지운 일기", "2026-12-20")
        inApp {
            openTrash()
            waitForText("30일 남음")
            for (name in listOf("2026년 12월 20일 (일)", "30일 남음")) {
                val part = compose.onNode(hasText(name), useUnmergedTree = true)
                assertFalse(name, part.layout().isCut())
                assertTrue(name, part.getUnclippedBoundsInRoot().right.value <= 320)
            }
            click("지운 일기")
            waitForText("되살리기")
            for (name in listOf("되살리기", "완전히 삭제")) {
                val button = compose.onNodeWithText(name).assertIsDisplayed()
                assertFalse(name, button.layout().isCut())
                val bounds = button.getUnclippedBoundsInRoot()
                assertTrue("$name $bounds", bounds.left.value >= 0 && bounds.right.value <= 320)
            }
        }
    }

    // 도구

    /** 화면을 거치지 않고 일기를 쓰고 지운다. */
    private fun addTrashed(text: String, date: String = "2027-01-15") {
        app.addEntry(date, text)
        trash(text)
    }

    private fun trash(text: String) =
        check(await { app.store.moveToTrash(app.entryRows().single { it.content == text && it.trashDaysLeft == null }.uid) })

    private fun trashFromHome(text: String) {
        click(text)
        waitForText("수정")
        click("삭제")
        waitForText(ASK_TRASH)
        press("삭제", inDialog = true)()
        waitForNotice("휴지통으로 옮겼어요.")
        waitForHome()
    }

    /** 지금 보이는 버튼을 누르는 동작. 화면이 바뀌어 버튼이 사라진 뒤에도 늦은 누름처럼 부를 수 있다. */
    private fun press(name: String, inDialog: Boolean = false): () -> Unit {
        val matcher = if (inDialog) hasText(name) and hasAnyAncestor(isDialog()) else hasText(name)
        val action = compose.onNode(matcher).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!
        return { compose.runOnUiThread { action() } }
    }

    /** 글자가 놓인 자리보다 넓거나 높아서 잘리는지. 한 줄이 짧게 놓인 것은 잘린 것이 아니다. */
    private fun TextLayoutResult.isCut() =
        didOverflowHeight || (0 until lineCount).any { isLineEllipsized(it) || getLineRight(it) - getLineLeft(it) > size.width + 1 }

    /** 메뉴는 자기 창에서 뒤로 가기를 받는다. */
    private fun pressBackOnTopWindow() {
        val window = WindowInspector.getGlobalWindowViews().last()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            window.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
        }
    }

    /** 휴지통 목록에서 [content]가 있는 칸의 글자를 모두 차례로. */
    private fun rowTexts(content: String) =
        compose.onNodeWithText(content).fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }

    private fun dialogText() = compose.onAllNodes(hasAnyAncestor(isDialog()) and keyIsDefined(SemanticsProperties.Text))
        .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.joinToString("\n") { it.text }
}
