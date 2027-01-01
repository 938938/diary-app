package com.localdiary.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 쓰기 화면을 나갈 때 키보드를 먼저 내리기(R24).
 */
@RunWith(RobolectricTestRunner::class)
class KeyboardTest : HomeScreenTest() {
    @Test
    fun `저장, 뒤로 가기, 버리기는 키보드가 다 내려간 뒤에 메인을 보여준다`() {
        for ((name, leave) in waysOut) inApp { scenario ->
            openNewEntry()
            editor.performTextInput("$name 전에 쓴 글")
            scenario.keyboardHeight(300)
            assertTrue(scenario.keyboardRequested())
            frameByFrame {
                leave(scenario)
                waitForHide(scenario)
                for (height in listOf(300, 200, 100, 1)) {
                    scenario.keyboardHeight(height)
                    repeat(3) { nextFrame() }
                    assertFalse("$name: 키보드가 ${height}만큼 남았는데 메인이 나왔다", homeShown())
                    assertFalse("$name: 안내는 다음 화면에 나온다", exists("저장했어요."))
                }
                scenario.keyboardHeight(0)
                repeat(4) { nextFrame() }
                assertTrue("$name: 키보드가 내려갔는데 메인이 나오지 않는다", homeShown())
            }
            waitForHome()
            if (name != "버리기") waitForText("저장했어요.")
            assertFalse(scenario.keyboardRequested())
        }
        assertEquals(waysOut.keys.filter { it != "버리기" }.map { "$it 전에 쓴 글" }, app.entryRows().map { it.content })
    }

    @Test
    fun `고친 뒤에도 키보드가 다 내려간 뒤에 읽기 화면을 보여준다`() {
        app.addEntry("2027-01-15", "원래 일기")
        for ((name, leave) in waysOut) inApp { scenario ->
            val before = app.entryRows().single().content
            openEdit(before)
            editor.performTextInput(" $name")
            scenario.keyboardHeight(300)
            frameByFrame {
                leave(scenario)
                waitForHide(scenario)
                repeat(5) { nextFrame() }
                assertFalse(name, exists("수정"))
                scenario.keyboardHeight(0)
                repeat(4) { nextFrame() }
                assertTrue(name, exists("수정"))
            }
            waitUntil { !hasEditor() }
            waitForText(if (name == "버리기") before else "$before $name")
        }
    }

    @Test
    fun `키보드가 처음부터 없으면 기다리지 않는다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("글")
        frameByFrame {
            compose.onNodeWithText("저장").performClick()
            waitForHide(scenario)
            repeat(3) { nextFrame() }
            assertTrue(homeShown())
        }
    }

    @Test
    fun `키보드가 내려갔다는 신호가 오지 않아도 0_5초 안에 나간다`() = inApp { scenario ->
        openNewEntry()
        editor.performTextInput("글")
        scenario.keyboardHeight(300)
        frameByFrame {
            compose.onNodeWithText("저장").performClick()
            while (app.entryRows().isEmpty()) await { app.store.inOrder {}.await() }
            val saved = compose.mainClock.currentTime
            while (!homeShown()) {
                nextFrame()
                assertTrue("0.5초가 지났다", compose.mainClock.currentTime - saved <= 500)
            }
            assertTrue("기다리지 않았다", compose.mainClock.currentTime - saved > 300)
        }
        scenario.keyboardHeight(0)
        waitForHome()
    }

    @Test
    fun `저장하지 못하면 키보드를 내리지 않고 글과 함께 그대로 둔다`() = inApp { scenario ->
        app.breakEntryWrites()
        openNewEntry()
        editor.performTextInput("저장되지 않은 글")
        scenario.keyboardHeight(300)
        for (leave in listOf<() -> Unit>({ click("저장") }, { scenario.pressBack() })) {
            leave()
            waitForNotice("저장하지 못했어요. 폰의 저장 공간을 확인해 주세요.")
            // 두 번째에는 앞의 안내가 남아 있어, 안내만 기다리면 저장이 끝나기 전에 넘어간다. 저장하는 동안에는 글을 받지 않는다.
            waitUntil { compose.onAllNodes(hasText("저장") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertTrue(scenario.keyboardRequested())
            assertEquals("저장되지 않은 글", editor.text())
            assertFalse(homeShown())
        }
        // 이어서 쓸 수 있다.
        editor.performTextInput(" 더")
        assertEquals("저장되지 않은 글 더", editor.text())
    }

    @Test
    fun `기다리는 동안 또 눌러도 한 번만 저장하고 한 번만 닫으며 글을 더 받지 않는다`() {
        app.addEntry("2027-01-15", "원래 일기")
        inApp { scenario ->
            openEdit("원래 일기")
            editor.performTextInput(" 고침")
            scenario.keyboardHeight(300)
            frameByFrame {
                compose.onNodeWithText("저장").performClick()
                waitForHide(scenario)
                repeat(3) {
                    compose.onNodeWithText("저장").performClick()
                    scenario.pressBack()
                    compose.onNodeWithContentDescription("뒤로 가기").performClick()
                    nextFrame()
                }
                // 입력칸을 눌러도 키보드가 다시 올라오지 않는다.
                val field = compose.onNode(keyIsDefined(SemanticsProperties.EditableText))
                assertFalse(field.fetchSemanticsNode().config.contains(SemanticsActions.SetText))
                field.performTouchInput { click() }
                repeat(3) { nextFrame() }
                assertFalse(scenario.keyboardRequested())
                scenario.keyboardHeight(0)
            }
            // 두 번 닫히면 읽기 화면까지 닫혀 메인이 나온다.
            waitForText("수정")
            waitUntil { !hasEditor() }
            assertFalse(homeShown())
            assertEquals(listOf("원래 일기 고침"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `기다리는 동안 앱이 가려지거나 화면이 다시 만들어져도 닫힌다`() {
        for ((name, leave) in mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
            "가려짐" to { it.moveToState(Lifecycle.State.CREATED); it.moveToState(Lifecycle.State.RESUMED) },
            "다시 만들어짐" to { it.recreate() },
        )) inApp { scenario ->
            openNewEntry()
            editor.performTextInput("$name 전에 쓴 글")
            scenario.keyboardHeight(300)
            frameByFrame {
                compose.onNodeWithText("저장").performClick()
                waitForHide(scenario)
                leave(scenario)
            }
            waitForHome()
            waitForText("$name 전에 쓴 글")
            waitForText("저장했어요.")
            compose.onNodeWithText("오늘 일기 쓰기").assertIsDisplayed()
        }
        assertEquals(2, app.entryRows().size)
    }

    @Test
    fun `기다리는 동안 시스템이 앱을 끝내도 저장한 글의 쓰기 화면이 되살아나지 않는다`() = throughSystemKill(
        before = {
            openNewEntry()
            editor.performTextInput("저장한 글")
            it.keyboardHeight(300)
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("저장").performClick()
            while (app.entryRows().isEmpty() || hasEnabledEditor()) nextFrame()
            assertFalse(homeShown())
        },
    ) {
        compose.mainClock.autoAdvance = true
        waitForHome()
        waitForText("저장한 글")
        assertFalse(hasEditor())
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `저장하거나 버리는 사이에 앱이 가려지고 시스템이 앱을 끝내도 끝난 글의 쓰기 화면이 되살아나지 않는다`() {
        for (way in listOf("저장", "버리기")) {
            val gate = CompletableDeferred<Unit>()
            throughSystemKill(
                before = {
                    openNewEntry()
                    editor.performTextInput("$way 누른 글")
                    letDraftRun()
                    if (way == "버리기") click("취소")
                    waitForText(way)
                    // 앞의 DB 작업이 늦어져, 화면 상태를 내보낸 뒤에 끝난다.
                    app.store.inOrder { gate.await() }
                    compose.onNodeWithText(way).performClick()
                },
                away = {
                    gate.complete(Unit)
                    await { app.store.inOrder {}.await() }
                },
            ) {
                waitForHome()
                assertEquals(way, if (way == "저장") 1 else 0, app.entryRows().count { it.content == "$way 누른 글" })
                assertEquals(emptyList<String>(), app.draftTexts())
            }
        }
    }

    @Test
    fun `고친 것을 저장하는 사이에 앱이 가려지고 시스템이 앱을 끝내면 읽기 화면이 나온다`() {
        app.addEntry("2027-01-15", "원래 일기")
        val gate = CompletableDeferred<Unit>()
        throughSystemKill(
            before = {
                openEdit("원래 일기")
                editor.performTextInput(" 고침")
                app.store.inOrder { gate.await() }
                click("저장")
            },
            away = {
                gate.complete(Unit)
                await { app.store.inOrder {}.await() }
            },
        ) {
            waitForText("수정")
            waitUntil { !hasEditor() }
            waitForText("원래 일기 고침")
            assertEquals(1, app.entryRows().size)
        }
    }

    @Test
    fun `저장하는 사이에 시스템이 앱을 끝냈지만 저장하지 못했으면 쓰던 글이 그대로 있다`() {
        val gate = CompletableDeferred<Unit>()
        throughSystemKill(
            before = {
                openNewEntry()
                editor.performTextInput("저장되지 않은 글")
                letDraftRun()
                app.breakEntryWrites()
                app.store.inOrder { gate.await() }
                click("저장")
            },
            away = {
                gate.complete(Unit)
                await { app.store.inOrder {}.await() }
                app.repairEntryWrites()
            },
        ) {
            waitUntil { hasEditor() }
            compose.waitForIdle()
            assertEquals("저장되지 않은 글", editor.text())
            click("저장")
            waitForHome()
            assertEquals(listOf("저장되지 않은 글"), app.entryRows().map { it.content })
        }
    }

    @Test
    fun `자정을 넘겨 저장할 때 키보드를 기다려도 메인에 오늘이 보이지 않는다`() {
        app.addEntry("2027-01-16", "새 날의 일기")
        app.clock.set("2027-01-15T22:00")
        inApp { scenario ->
            openNewEntry()
            editor.performTextInput("전날 쓰던 글")
            scenario.returnAt("2027-01-16T07:00")
            scenario.keyboardHeight(300)
            frameByFrame {
                compose.onNodeWithText("저장").performClick()
                waitForHide(scenario)
                repeat(5) { nextFrame() }
                scenario.keyboardHeight(0)
                repeat(60) {
                    nextFrame()
                    assertFalse(exists("1월 16일 (토) · 오늘") || exists("새 날의 일기") || exists("오늘 일기 쓰기"))
                }
            }
            waitForHome()
            waitForText("전날 쓰던 글")
            day("2027년 1월 15일").assertIsSelected()
        }
    }

    @Test
    fun `저장하고 나온 직후에 뒤로 가도 한 번에 읽기 화면을 나간다`() {
        app.addEntry("2027-01-15", "일기")
        inApp { scenario ->
            for (frames in listOf(0, 1, 2, 3, 5, 10, 20, 35)) {
                val before = app.entryRows().single().content
                openEdit(before)
                editor.performTextInput(" $frames")
                frameByFrame {
                    compose.onNodeWithText("저장").performClick()
                    framesUntil { bothShown() }
                    repeat(frames) { nextFrame() }
                    assertTrue("$frames: 쓰기 화면이 벌써 사라졌다", bothShown())
                    scenario.pressBack()
                }
                compose.waitForIdle()
                assertTrue("${frames}장면 뒤의 뒤로 가기가 듣지 않았다", homeShown() && !exists("수정"))
                waitForText("$before $frames")
            }
        }
    }

    @Test
    fun `넓게 쓰기로 쓰기 화면이 열리는 중에 뒤로 가도 글이 저장된다`() {
        for (frames in 0..12) inApp { scenario ->
            waitForText("오늘 일기 쓰기")
            waitUntil { hasEnabledEditor() }
            compose.onNode(hasSetTextAction()).performTextInput("$frames 이어 쓸 글")
            waitForText("넓게 쓰기")
            frameByFrame {
                compose.onNodeWithText("넓게 쓰기").performClick()
                repeat(frames) { nextFrame() }
                scenario.pressBack()
            }
            // 아주 일찍 누르면 쓰기 화면이 열린 채 남는다. 이때는 글이 그 화면에 있어야 한다.
            waitUntil { app.entryRows().any { it.content == "$frames 이어 쓸 글" } || hasEditor() }
            compose.waitForIdle()
            if (hasEditor()) {
                assertEquals("$frames 이어 쓸 글", editor.text())
                scenario.pressBack()
            }
            waitForHome()
            assertEquals(1, app.entryRows().count { it.content == "$frames 이어 쓸 글" })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `화면이 바뀌는 순간에 같은 일기를 또 눌러도 돌아온 메인이 그 일기를 저절로 다시 열지 않는다`() {
        app.addEntry("2027-01-15", "한 번 열 일기")
        inApp { scenario ->
            waitForText("한 번 열 일기")
            val press = pressing("한 번 열 일기")
            frameByFrame {
                framesUntil {
                    press()
                    exists("수정")
                }
            }
            waitUntil { !homeShown() }
            scenario.pressBack()
            waitUntil { homeShown() && !exists("수정") }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertFalse(exists("수정"))
            click("한 번 열 일기")
            waitForText("수정")
        }
    }

    @Test
    fun `바로 쓴 글을 저장하며 키보드가 내려가는 내내 눌러도 입력칸을 다시 쓸 수 있다`() = inApp { scenario ->
        waitUntil { hasEnabledEditor() }
        compose.onNode(hasSetTextAction()).performTextInput("먼저 쓴 글")
        waitForText("넓게 쓰기")
        scenario.keyboardHeight(300)
        val press = pressing("저장")
        frameByFrame {
            press()
            waitForHide(scenario)
            repeat(3) { press(); nextFrame() }
            scenario.keyboardHeight(0)
            framesUntil {
                press()
                homeShown()
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("나중에 쓴 글")
        click("저장")
        waitUntil { app.entryRows().size == 2 && !exists("넓게 쓰기") }
        assertEquals(listOf("먼저 쓴 글", "나중에 쓴 글"), app.entryRows().map { it.content })
    }

    private val waysOut = mapOf<String, (ActivityScenario<MainActivity>) -> Unit>(
        "저장" to { compose.onNodeWithText("저장").performClick() },
        "뒤로 가기" to { it.pressBack() },
        "버리기" to {
            compose.onNodeWithText("취소").performClick()
            while (!exists("버리기")) nextFrame()
            compose.onNodeWithText("버리기").performClick()
        },
    )

    private fun hasEnabledEditor() = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()

    private fun homeShown() = exists("오늘 일기 쓰기") || exists("1월 15일 일기 쓰기")
}
