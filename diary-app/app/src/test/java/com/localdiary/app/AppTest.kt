package com.localdiary.app

import android.os.Looper
import android.os.Bundle
import android.os.Parcel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.Writing
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.GraphicsMode

/** 앱을 실제로 켜서 사용자가 누르는 대로 따라가는 테스트의 공통 부분. 화면 크기는 흔한 폰과 비슷하게 둔다. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestDiaryApp::class, qualifiers = "w384dp-h800dp")
abstract class AppTest {
    @get:Rule(order = 0)
    val mainThread = MainThreadRule()

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    protected val app = RuntimeEnvironment.getApplication() as TestDiaryApp

    /** 쓰기 화면의 입력칸. 메인의 바로 입력칸은 목록 안에 있다. */
    protected val editor get() = compose.onNode(hasSetTextAction() and !hasAnyAncestor(hasScrollToIndexAction()))

    /** 앱을 새로 켜서 [test]를 실행하고 완전히 닫는다. */
    protected fun inApp(test: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForHome()
            test(scenario)
        }
        await { app.store.inOrder {}.await() }
    }

    /**
     * 앱을 쓰다가 시스템이 화면을 없앤 뒤 저장된 상태로 되살린다. [away]는 그 사이에 일어난 일이다.
     * [restoring]은 되살아난 화면이 준비되기 전에 시스템이 하는 일이다.
     * [again]을 주면 되살아난 화면이 그만큼 준비되기를 기다렸다가 그대로 둔 채 한 번 더 없애고 되살린다.
     */
    protected fun throughSystemKill(
        before: (MainActivity) -> Unit,
        away: () -> Unit = {},
        again: (() -> Boolean)? = null,
        restoring: (MainActivity) -> Unit = {},
        after: (state: ByteArray) -> Unit,
    ) {
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        waitForHome()
        before(first.get())
        var state = first.killBySystem()
        away()
        var restored = restore(state)
        restoring(restored.get())
        if (again != null) {
            waitUntil(again)
            state = restored.killBySystem()
            restored = restore(state)
        }
        after(state)
        restored.pause().stop().destroy()
        await { app.store.inOrder {}.await() }
    }

    private fun ActivityController<MainActivity>.killBySystem(): ByteArray {
        compose.waitForIdle()
        val state = Bundle()
        pause().stop().saveInstanceState(state)
        // 시스템처럼 화면을 없애기 전에 내보낸다. 없애고 나면 아직 내보내지 않은 상태에서 화면별 상태가 지워진다.
        val bytes = Parcel.obtain().run {
            writeBundle(state)
            marshall().also { recycle() }
        }
        destroy()
        return bytes
    }

    private fun restore(bytes: ByteArray): ActivityController<MainActivity> {
        val state = Parcel.obtain().run {
            unmarshall(bytes, 0, bytes.size)
            setDataPosition(0)
            readBundle(MainActivity::class.java.classLoader).also { recycle() }
        }
        return Robolectric.buildActivity(MainActivity::class.java).setup(state)
    }

    /** 달력의 날짜 칸. [date]는 "2027년 1월 15일"처럼 적는다. */
    protected fun day(date: String) = compose.onNode(isDay(date))

    protected fun hasDay(date: String) = compose.onAllNodes(isDay(date)).fetchSemanticsNodes().isNotEmpty()

    private fun isDay(date: String) = hasContentDescription(date, substring = true) and keyIsDefined(SemanticsProperties.Selected)

    protected fun clickDay(date: String) {
        waitUntil { hasDay(date) }
        day(date).performClick()
    }

    protected fun openNewEntry() {
        click("오늘 일기 쓰기")
        waitUntil { hasEditor() }
    }

    protected fun writeEntry(text: String) {
        openNewEntry()
        editor.performTextInput(text)
        click("저장")
        waitForHome()
        waitForText(text)
    }

    protected fun openEdit(text: String) {
        click(text)
        waitForText("수정")
        click("수정")
        waitUntil { hasEditor() }
    }

    protected fun click(text: String) {
        waitForText(text)
        compose.onNodeWithText(text).performClick()
    }

    /** 쓰기 화면이 완전히 사라질 때까지 기다린다. 그전에는 입력칸의 글을 목록의 글로 착각할 수 있다. */
    protected fun waitForHome() {
        waitUntil { compose.onAllNodesWithText("일기 쓰기", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitUntil { !hasEditor() }
    }

    /** 입력할 수 있는지와 관계없이 쓰기 화면이 있는지. 나가는 중에는 입력칸이 남아 있어도 글을 받지 않는다. */
    protected fun hasEditor() = compose
        .onAllNodes(keyIsDefined(SemanticsProperties.EditableText) and !hasAnyAncestor(hasScrollToIndexAction()))
        .fetchSemanticsNodes().isNotEmpty()

    /** 화면 아래에 잠깐 나오는 안내만 찾는다. 화면에 적힌 같은 문구와 헷갈리지 않는다. */
    protected fun hasNotice(text: String) =
        compose.onAllNodes(hasText(text) and hasAnyAncestor(keyIsDefined(SemanticsProperties.LiveRegion)))
            .fetchSemanticsNodes().isNotEmpty()

    protected fun waitForNotice(text: String) = waitUntil { hasNotice(text) }

    /** 입력이 멈춘 뒤의 임시 저장을 실행하고 끝나기를 기다린다. */
    protected fun letDraftRun() {
        compose.waitForIdle()
        passTime(Writing.DRAFT_IDLE_MILLIS)
        await { app.store.inOrder {}.await() }
        compose.waitForIdle()
    }

    protected fun waitForText(text: String) = waitUntil { exists(text) }

    protected fun waitUntil(condition: () -> Boolean) = compose.waitUntil(timeoutMillis = 10_000) {
        // DB만 보는 조건이면 메인 스레드의 일이 멈춰 있어, 앞의 DB 작업을 기다리던 저장이 시작되지 못한다.
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    protected fun exists(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    protected fun SemanticsNodeInteraction.text(): String =
        fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    protected fun SemanticsNodeInteraction.layout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val read = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!
        assertTrue(read(results))
        return results.single()
    }

    /** 글자가 놓인 자리보다 넓거나 높아서 잘리는지. 한 줄이 짧게 놓인 것은 잘린 것이 아니다. */
    protected fun TextLayoutResult.isCut() =
        didOverflowHeight || (0 until lineCount).any { isLineEllipsized(it) || getLineRight(it) - getLineLeft(it) > size.width + 1 }

    protected fun SemanticsNodeInteraction.color(): Color = layout().layoutInput.style.color

    protected fun SemanticsNodeInteraction.isEnabled(): Boolean =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null

    protected fun ActivityScenario<MainActivity>.pressBack() {
        compose.waitForIdle()
        onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    /** 홈 버튼을 눌러 화면이 가려진 상태. */
    protected fun ActivityScenario<MainActivity>.pressHome() {
        compose.waitForIdle()
        moveToState(Lifecycle.State.CREATED)
        await { app.store.inOrder {}.await() }
    }

    protected fun ActivityScenario<MainActivity>.hideAndShow() {
        pressHome()
        moveToState(Lifecycle.State.RESUMED)
    }
}
