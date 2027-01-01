package com.localdiary.app

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsMatcher.Companion.keyIsDefined
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ActivityScenario
import com.localdiary.app.data.MAX_ENTRY_LENGTH
import com.localdiary.app.ui.search.SearchViewModel
import com.localdiary.app.ui.search.endsWithConsonant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.text.Normalizer
import java.time.LocalDate

private const val GUIDE = "찾고 싶은 글자를 입력하세요."
private const val FAILED = "일기를 불러오지 못했어요."
private const val TOO_LONG = "검색어는 100자까지 쓸 수 있어요. 방금 넣은 글은 들어가지 않았어요."

/** 검색 화면(R10). 시계는 2027년 1월 15일 금요일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
class SearchTest : HomeScreenTest() {
    // 열기와 입력

    @Test
    fun `열면 안내와 함께 바로 입력할 수 있고 뒤로 가면 메인이다`() = inApp { scenario ->
        app.addEntry("2027-01-15", "오늘 일기")
        for (leave in listOf({ scenario.pressBack() }, { back() })) {
            openSearch()
            waitForText(GUIDE)
            editor.assertIsFocused()
            assertTrue(scenario.keyboardRequested())
            leave()
            waitForHome()
            assertFalse(exists(GUIDE))
            assertFalse(scenario.keyboardRequested())
        }
    }

    @Test
    fun `단어 중간의 글자를 찾아 날짜와 주변의 글을 보여준다`() {
        app.addEntry("2026-12-25", "가족과 한강공원에 갔다")
        app.addEntry("2026-10-03", "공원에서 커피를 마셨다")
        app.addEntry("2027-01-15", "집에 있었다")
        inApp {
            searchFor("공원")
            waitForText("2개 찾음")
            assertEquals(
                listOf(listOf("2026년 12월 25일 (금)", "가족과 한강공원에 갔다"), listOf("2026년 10월 3일 (토)", "공원에서 커피를 마셨다")),
                rows(),
            )
        }
    }

    @Test
    fun `기호는 글자 그대로, 조합형과 대소문자는 구분 없이 찾는다`() {
        app.addEntry("2027-01-15", "100% 했다")
        app.addEntry("2027-01-15", "1000원 냈다")
        app.addEntry("2027-01-15", "Hello 한강공원")
        inApp {
            openSearch()
            for ((query, text) in listOf(
                "100%" to "100% 했다",
                "hELLO" to "Hello 한강공원",
                Normalizer.normalize("공원", Normalizer.Form.NFD) to "Hello 한강공원",
            )) {
                type(query)
                waitForText("1개 찾음")
                waitUntil { rows().single().last() == text }
            }
        }
    }

    @Test
    fun `비었거나 빈칸뿐이면 일기를 보여주지 않고 안내한다`() {
        app.addEntry("2027-01-15", "띄어 쓴 일기")
        inApp {
            openSearch()
            for (blank in listOf("   ", "")) {
                type("일기")
                waitForText("1개 찾음")
                type(blank)
                waitForText(GUIDE)
                assertFalse(exists("1개 찾음"))
                assertFalse(exists("띄어 쓴 일기"))
            }
        }
    }

    @Test
    fun `찾은 일기가 없으면 검색어와 조사를 맞춰 알린다`() {
        app.addEntry("2027-01-15", "일기")
        inApp {
            openSearch()
            for ((query, text) in listOf(
                "공원" to "'공원'이 들어간 일기가 없어요.",
                " 커피 " to "'커피'가 들어간 일기가 없어요.",
                "100%" to "'100%'이(가) 들어간 일기가 없어요.",
            )) {
                type(query)
                waitForText(text)
                assertFalse(exists("0개 찾음"))
            }
        }
        assertEquals(listOf(true, false, true, false, null), listOf("각", "가", "힣", "히", "a").map(::endsWithConsonant))
    }

    @Test
    fun `지우기를 누르면 검색어가 비고 이어서 입력할 수 있으며 비었을 때는 버튼이 없다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            openSearch()
            waitForText(GUIDE)
            assertFalse(hasClear())
            type("공원")
            waitForText("1개 찾음")
            editor.performImeAction()
            compose.waitForIdle()
            assertFalse("찾기 키는 키보드를 내린다", scenario.keyboardRequested())
            assertTrue(exists("1개 찾음"))
            compose.onNodeWithContentDescription("검색어 지우기").performClick()
            waitForText(GUIDE)
            assertEquals("", editor.text())
            editor.assertIsFocused()
            assertTrue(scenario.keyboardRequested())
            assertFalse(hasClear())
        }
    }

    @Test
    fun `백 자까지 입력되고 넘치는 입력은 통째로 거부하고 알린다`() {
        app.addEntry("2027-01-15", "가".repeat(100))
        inApp {
            searchFor(Normalizer.normalize("가".repeat(100), Normalizer.Form.NFD))
            waitForText("1개 찾음")
            assertFalse(hasNotice(TOO_LONG))
            val before = editor.text()
            editor.performTextInput("나")
            waitForNotice(TOO_LONG)
            assertEquals(before, editor.text())
            editor.performTextClearance()
            editor.performTextInput(" ".repeat(200_000))
            compose.waitForIdle()
            assertEquals("", editor.text())
        }
    }

    // 결과

    @Test
    fun `둘째 줄, 넷째 줄, 아주 긴 글의 끝에만 있는 글자도 찾아 굵은 강조색으로 보여준다`() {
        app.addEntry("2027-01-13", "첫 줄\n둘째 줄에 공원")
        app.addEntry("2027-01-14", "1\n2\n3\n4 공원")
        app.addEntry("2027-01-15", "가".repeat(MAX_ENTRY_LENGTH - 2) + "공원")
        inApp {
            searchFor("공원")
            waitForText("3개 찾음")
            assertEquals(listOf("…" + "가".repeat(12) + "공원", "1 2 3 4 공원", "첫 줄 둘째 줄에 공원"), rows().map { it.last() })
            for (row in rows()) assertMarked(row.last(), "공원", Color(0xFF2A6F73))
        }
    }

    @Test
    fun `결과는 최근 날짜부터이고 휴지통의 일기는 빠졌다가 되살리면 다시 나온다`() {
        for (date in listOf("2026-10-03", "2027-02-01", "2027-01-15")) app.addEntry(date, "$date 공원")
        val uid = app.entryRows().single { it.date == "2027-01-15" }.uid
        inApp {
            searchFor("공원")
            waitForText("3개 찾음")
            assertEquals(listOf("2027-02-01 공원", "2027-01-15 공원", "2026-10-03 공원"), rows().map { it.last() })
            await { app.store.moveToTrash(uid) }
            waitForText("2개 찾음")
            assertEquals(listOf("2027-02-01 공원", "2026-10-03 공원"), rows().map { it.last() })
            await { app.store.restore(uid) }
            waitForText("3개 찾음")
            assertEquals("2027-01-15 공원", rows()[1].last())
        }
    }

    @Test
    fun `검색어를 바꾸면 앞 검색어의 결과를 보여주지 않는다`() {
        app.addEntry("2027-01-15", "한강공원")
        app.addEntry("2027-01-15", "바다")
        inApp {
            searchFor("공원")
            waitForText("한강공원")
            editor.performTextReplacement("바다")
            compose.waitForIdle()
            assertFalse("아직 찾지 않았다", exists("한강공원") || exists("1개 찾음"))
            // 찾는 중에 검색어를 되돌려도 찾던 것이 되돌린 검색어의 결과로 나오지 않는다.
            passTime(SearchViewModel.SEARCH_IDLE_MILLIS)
            editor.performTextReplacement("공원")
            repeat(100) {
                compose.waitForIdle()
                Thread.sleep(1)
                assertFalse(exists("바다") && editor.text() == "공원")
            }
            passTime(SearchViewModel.SEARCH_IDLE_MILLIS)
            waitUntil { rows().map { it.last() } == listOf("한강공원") }
        }
    }

    @Test
    fun `아래쪽을 보다가 검색어를 바꾸면 첫 결과부터 보여준다`() {
        addMany(60)
        inApp {
            searchFor("번째")
            waitForText("60개 찾음")
            results.performScrollToIndex(40)
            waitForText("21번째 공원")
            type("공원")
            waitForText("60개 찾음")
            assertEquals("60번째 공원", rows().first().last())
        }
    }

    @Test
    fun `읽지 못하면 없다고 하지 않고 알리며 돌아오면 다시 찾는다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            openSearch()
            app.breakReads("entries")
            type("공원")
            waitForText(FAILED)
            assertFalse(exists("'공원'이 들어간 일기가 없어요."))
            app.repairReads("entries")
            scenario.hideAndShow()
            waitForText("1개 찾음")
            assertFalse(exists(FAILED))
        }
    }

    @Test
    fun `일기가 삼천 개여도 개수가 맞고 끝까지 밀면 마지막 일기의 글이 보인다`() {
        addMany(3_000)
        inApp {
            searchFor("공원")
            waitForText("3000개 찾음")
            assertTrue(rows().size < 30)
            results.performScrollToIndex(3_000)
            waitForText("1번째 공원")
            assertMarked("1번째 공원", "공원", Color(0xFF2A6F73))
            results.performScrollToIndex(1_500)
            waitForText("1501번째 공원")
        }
    }

    // 읽고 돌아오기

    @Test
    fun `결과를 누르면 읽기 화면이 열리고 돌아오면 검색어와 결과와 보던 자리가 그대로이며 키보드는 없다`() {
        addMany(60)
        inApp { scenario ->
            searchFor("공원")
            waitForText("60개 찾음")
            results.performScrollToIndex(30)
            waitForText("31번째 공원")
            val before = compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot()
            click("31번째 공원")
            waitForText("수정")
            waitUntil { !exists("60개 찾음") && !hasEditor() }
            compose.onNodeWithText("31번째 공원").assertIsDisplayed()
            assertFalse(scenario.keyboardRequested())
            // 오래 읽고 와도 그대로다.
            passTime(10_000)
            scenario.pressBack()
            waitUntil { hasEditor() && !exists("수정") }
            assertEquals("공원", editor.text())
            assertEquals(before, compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot())
            compose.waitForIdle()
            editor.assertIsNotFocused()
            assertFalse(scenario.keyboardRequested())
            results.performScrollToIndex(0)
            waitForText("60개 찾음")
        }
    }

    @Test
    fun `결과를 누르거나 나가면 키보드가 다 내려간 뒤에 다음 화면이 나온다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            for ((next, leave) in listOf<Pair<String, () -> Unit>>(
                "수정" to { compose.onNodeWithText("한강공원").performClick() },
                "오늘 일기 쓰기" to { scenario.pressBack() },
                "오늘 일기 쓰기" to { back() },
            )) {
                searchFor("공원")
                waitForText("1개 찾음")
                scenario.keyboardHeight(300)
                frameByFrame {
                    leave()
                    // 앞 테스트가 끝난 뒤에는 시계를 멈춘 동안 상태가 바뀐 것이 화면에 저절로 전해지지 않을 때가 있다.
                    compose.runOnUiThread { Snapshot.sendApplyNotifications() }
                    waitForHide(scenario)
                    repeat(5) { nextFrame() }
                    assertFalse(next, exists(next))
                    scenario.keyboardHeight(0)
                    // 읽기 화면은 열린 뒤에 일기를 읽는다.
                    framesUntil { exists(next) }
                }
                if (next == "수정") {
                    waitUntil { !hasEditor() }
                    scenario.pressBack()
                    waitUntil { hasEditor() && !exists("수정") }
                    scenario.pressBack()
                }
                waitForHome()
            }
        }
    }

    @Test
    fun `결과를 잇달아 눌러도 한 번만 열린다`() {
        app.addEntry("2027-01-15", "한강공원 하나")
        app.addEntry("2027-01-15", "한강공원 둘")
        inApp { scenario ->
            searchFor("공원")
            waitForText("2개 찾음")
            frameByFrame {
                for (name in listOf("한강공원 둘", "한강공원 하나", "한강공원 둘")) compose.onNodeWithText(name).performClick()
                repeat(5) { nextFrame() }
            }
            waitForText("수정")
            waitUntil { !hasEditor() }
            assertTrue(exists("한강공원 둘"))
            scenario.pressBack()
            waitForText("2개 찾음")
        }
    }

    @Test
    fun `화면이 바뀌는 순간에 결과를 또 누르고 바로 돌아와도 검색 화면이 반응한다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            val press = pressing("한강공원")
            frameByFrame {
                framesUntil {
                    press()
                    exists("수정")
                }
                assertTrue("검색 화면이 벌써 사라졌다", hasEditor())
                compose.onAllNodesWithContentDescription("뒤로 가기").onLast().performClick()
            }
            waitUntil { hasEditor() && !exists("수정") }
            click("한강공원")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitUntil { hasEditor() && !exists("수정") }
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `결과를 연 직후에 뒤로 가도 한 번에 검색으로 돌아온다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            for (frames in listOf(0, 1, 2, 3, 5, 10, 20, 35)) {
                waitForText("1개 찾음")
                frameByFrame {
                    compose.onNodeWithText("한강공원").performClick()
                    framesUntil { bothShown() }
                    repeat(frames) { nextFrame() }
                    assertTrue("$frames: 검색 화면이 벌써 사라졌다", bothShown())
                    scenario.pressBack()
                }
                compose.waitForIdle()
                assertTrue("${frames}장면 뒤의 뒤로 가기가 듣지 않았다", hasEditor() && !exists("수정"))
            }
            // 돌아온 검색 화면의 뒤로 가기도 듣는다.
            scenario.pressBack()
            waitForHome()
        }
    }

    @Test
    fun `읽기 화면에서 삭제하면 검색으로 돌아와 알리고 결과에서도 사라진다`() {
        app.addEntry("2027-01-15", "공원 남을 일기")
        app.addEntry("2027-01-15", "공원 지울 일기")
        inApp {
            searchFor("공원")
            click("공원 지울 일기")
            click("삭제")
            waitForText("그대로 두기")
            compose.onNode(hasText("삭제") and hasAnyAncestor(isDialog())).performClick()
            waitForNotice("휴지통으로 옮겼어요.")
            waitForText("1개 찾음")
            assertEquals(listOf("공원 남을 일기"), rows().map { it.last() })
            assertEquals("공원", editor.text())
        }
    }

    @Test
    fun `읽기 화면에서 고치면 결과의 글이 바뀌고 검색어가 사라지면 결과에서 빠진다`() {
        app.addEntry("2027-01-15", "공원 하나")
        app.addEntry("2027-01-14", "공원 둘")
        inApp { scenario ->
            searchFor("공원")
            waitForText("2개 찾음")
            edit(scenario, "공원 하나", "새로 고친 공원")
            waitForText("2개 찾음")
            assertEquals(listOf("새로 고친 공원", "공원 둘"), rows().map { it.last() })
            assertMarked("새로 고친 공원", "공원", Color(0xFF2A6F73))
            edit(scenario, "새로 고친 공원", "바다")
            waitForText("1개 찾음")
            assertEquals(listOf("공원 둘"), rows().map { it.last() })
            edit(scenario, "공원 둘", "산")
            waitForText("'공원'이 들어간 일기가 없어요.")
        }
    }

    @Test
    fun `읽기 화면에서 날짜를 바꾸면 결과의 날짜와 차례가 바뀌고 메인은 그 날짜를 보여준다`() {
        app.addEntry("2027-01-15", "공원 하나")
        app.addEntry("2027-01-14", "공원 둘")
        inApp { scenario ->
            searchFor("공원")
            waitForText("2개 찾음")
            click("공원 하나")
            click("수정")
            click("2027년 1월 15일 (금)")
            clickDay("2027년 1월 5일")
            waitForText("2027년 1월 5일 (화)")
            click("저장")
            waitForText("수정")
            waitUntil { !hasEditor() }
            scenario.pressBack()
            waitUntil { hasEditor() && !exists("수정") }
            assertEquals(
                listOf(listOf("2027년 1월 14일 (목)", "공원 둘"), listOf("2027년 1월 5일 (화)", "공원 하나")),
                rows(),
            )
            scenario.pressBack()
            waitForHome()
            waitForText("1월 5일 일기 쓰기")
        }
    }

    // 다시 만들어질 때

    @Test
    fun `시스템이 앱을 끝냈다가 되살려도 검색어와 결과와 보던 자리가 남는다`() {
        addMany(60)
        var before = 0f
        throughSystemKill(
            before = {
                searchFor("공원")
                waitForText("60개 찾음")
                results.performScrollToIndex(30)
                waitForText("31번째 공원")
                before = compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot().top.value
            },
        ) {
            waitUntil { hasEditor() }
            assertEquals("공원", editor.text())
            waitForText("31번째 공원")
            compose.waitForIdle()
            assertEquals(before, compose.onNodeWithText("31번째 공원").getUnclippedBoundsInRoot().top.value, 1f)
        }
    }

    @Test
    fun `읽기 화면에서 되살아나도 돌아가면 검색어와 결과가 있고 키보드는 없다`() {
        app.addEntry("2027-01-15", "한강공원")
        throughSystemKill(
            before = {
                searchFor("공원")
                click("한강공원")
                waitForText("수정")
                waitUntil { !hasEditor() }
            },
        ) {
            waitForText("수정")
            back()
            waitUntil { hasEditor() && !exists("수정") }
            waitForText("1개 찾음")
            assertEquals("공원", editor.text())
            editor.assertIsNotFocused()
        }
    }

    @Test
    fun `입력하던 중에 화면이 다시 만들어지면 이어서 입력할 수 있다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            searchFor("공")
            waitForText("1개 찾음")
            scenario.recreate()
            waitUntil { hasEditor() }
            compose.waitForIdle()
            assertEquals("공", editor.text())
            editor.assertIsFocused()
            editor.performTextInput("원")
            assertEquals("공원", editor.text())
        }
    }

    @Test
    fun `키보드만 내린 뒤 화면이 다시 만들어지면 키보드가 올라오지 않는다`() {
        app.addEntry("2027-01-15", "한강공원")
        inApp { scenario ->
            searchFor("공원")
            waitForText("1개 찾음")
            scenario.keyboardHeight(300)
            compose.waitForIdle()
            editor.performImeAction()
            scenario.keyboardHeight(0)
            compose.waitForIdle()
            scenario.recreate()
            waitUntil { hasEditor() && exists("1개 찾음") }
            compose.waitForIdle()
            editor.assertIsNotFocused()
            assertFalse(scenario.keyboardRequested())
        }
    }

    // 모양

    @Test
    @Config(qualifiers = "+notnight")
    fun `밝은 모드에서 강조색은 찾은 글자에만 있다`() =
        checkColors(Color(0xFFFFFFFF), text = Color(0xFF1A1A1A), second = Color(0xFF595959), accent = Color(0xFF2A6F73))

    @Test
    @Config(qualifiers = "+night")
    fun `어두운 모드에서 강조색은 찾은 글자에만 있다`() =
        checkColors(Color(0xFF121212), text = Color(0xFFEDEDED), second = Color(0xFFB3B3B3), accent = Color(0xFF7FBFC2))

    private fun checkColors(background: Color, text: Color, second: Color, accent: Color) {
        app.addEntry("2027-01-15", "한강공원")
        inApp {
            searchFor("공원")
            waitForText("1개 찾음")
            compose.waitForIdle()
            assertEquals(background, compose.onNodeWithText("한강공원").captureToImage().toPixelMap()[0, 0])
            assertEquals(text, part("한강공원").color())
            assertEquals(text, editor.color())
            assertEquals(second, part("2027년 1월 15일 (금)").color())
            assertEquals(second, part("1개 찾음").color())
            assertMarked("한강공원", "공원", accent)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun `좁은 화면에서 글자가 가장 커도 찾은 글자가 세 줄 안에 보인다`() {
        val queries = listOf("공원", "internationalization", "👨‍👩‍👧")
        for (query in queries) for (before in listOf("가나다라마바사아자차카타파하", "abcdefghijklmnopqrstuvwxyz", "가\n\n\n\n나 다 라 마 바 사 아 자 차", "😀".repeat(20))) {
            app.addEntry("2027-01-15", "$before$query" + " 뒤".repeat(200))
        }
        inApp {
            openSearch()
            for (query in queries) {
                type(query)
                waitForText("4개 찾음")
                for (index in 1..4) {
                    results.performScrollToIndex(index)
                    compose.waitForIdle()
                    for (row in rows()) {
                        assertTrue(row.last(), query in row.last())
                        val layout = part(row.last()).layout()
                        assertTrue(layout.lineCount <= 3)
                        val end = row.last().indexOf(query) + query.length
                        assertTrue("$query: ${row.last()}", end <= layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
                    }
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp", fontScale = 2f)
    fun `글자가 가장 커도 메인 맨 윗줄은 연월, 오늘, 검색, 메뉴 차례로 잘리지 않고 있다`() = inApp {
        fun icon(name: String) = compose.onNodeWithContentDescription(name).assertIsDisplayed().getUnclippedBoundsInRoot()
        waitForText("2027년 1월")
        assertFalse("오늘을 볼 때는 없다", exists("오늘"))
        previousMonth("2026년 12월")
        waitForText("오늘")
        val title = compose.onNodeWithText("2026년 12월").assertIsDisplayed()
        assertFalse(title.layout().hasVisualOverflow)
        val today = compose.onNodeWithText("오늘").assertIsDisplayed()
        assertEquals(1, today.layout().lineCount)
        assertFalse(today.layout().isCut())
        val bounds = listOf(title.getUnclippedBoundsInRoot(), today.getUnclippedBoundsInRoot(), icon("검색"), icon("메뉴"))
        for ((left, right) in bounds.zipWithNext()) assertTrue("$bounds", left.right <= right.left)
        assertTrue("$bounds", bounds.last().right.value <= 360 && bounds.takeLast(2).all { (it.right - it.left).value >= 40 })
        click("오늘")
        waitForText("2027년 1월")
        waitUntil { !exists("오늘") }
        icon("검색")
    }

    // 도구

    private val results get() = compose.onNode(hasScrollToIndexAction())

    private fun back() {
        compose.onNodeWithContentDescription("뒤로 가기").performClick()
    }

    private fun hasClear() = compose.onAllNodesWithContentDescription("검색어 지우기").fetchSemanticsNodes().isNotEmpty()

    private fun type(query: String) {
        editor.performTextReplacement(query)
        compose.waitForIdle()
        passTime(SearchViewModel.SEARCH_IDLE_MILLIS)
    }

    private fun searchFor(query: String) {
        openSearch()
        type(query)
    }

    private fun edit(scenario: ActivityScenario<MainActivity>, text: String, newText: String) {
        openEdit(text)
        editor.performTextReplacement(newText)
        click("저장")
        waitForText("수정")
        waitUntil { !hasEditor() }
        scenario.pressBack()
        waitUntil { hasEditor() && !exists("수정") }
    }

    /** 결과마다 날짜와 글. */
    private fun rows(): List<List<String>> =
        compose.onAllNodes(keyIsDefined(SemanticsActions.OnClick) and hasText("년 ", substring = true) and !isField)
            .fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].map { it.text } }

    private val isField: SemanticsMatcher = keyIsDefined(SemanticsProperties.EditableText)

    private fun part(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text) and !isField, useUnmergedTree = true)

    /** [text]에서 [marked]만 굵은 [color]이고 나머지는 보통 글자다. */
    private fun assertMarked(text: String, marked: String, color: Color) {
        val spans = part(text).layout().layoutInput.text.spanStyles
        assertEquals(listOf(marked), spans.map { text.substring(it.start, it.end) })
        for (span in spans) {
            assertEquals(color, span.item.color)
            assertEquals(FontWeight.Bold, span.item.fontWeight)
        }
    }

    /** "1번째 공원"부터 하루에 하나씩. 나중 것이 위에 온다. */
    private fun addMany(count: Int) {
        val db = app.database.openHelper.writableDatabase
        db.beginTransaction()
        for (i in 1..count) {
            val date = LocalDate.of(2000, 1, 1).plusDays(i.toLong())
            db.execSQL("INSERT INTO entries (uid, date, content, createdAt, updatedAt) VALUES ('u$i', '$date', '${i}번째 공원', $i, $i)")
        }
        db.setTransactionSuccessful()
        db.endTransaction()
    }
}
