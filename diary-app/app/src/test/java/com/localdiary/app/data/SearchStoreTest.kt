package com.localdiary.app.data

import com.localdiary.app.TestDiaryApp
import com.localdiary.app.addEntry
import com.localdiary.app.await
import com.localdiary.app.entryRows
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.text.Normalizer
import kotlin.random.Random

/** 일기에서 글자 찾기(R10). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class SearchStoreTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp

    private fun search(input: String) = await { app.store.watchMatches(searchQuery(input)).first() }

    private fun found(input: String): List<String> {
        val rows = app.entryRows().associateBy { it.uid }
        return search(input).map { rows.getValue(it.uid).content }
    }

    @Test
    fun `단어 중간의 글자를 찾고 띄어쓰기까지 그대로 견준다`() {
        for (text in listOf("한강공원에 갔다", "한강 산책", "한강에서 산책", "집에 있었다")) app.addEntry("2027-01-15", text)
        assertEquals(listOf("한강공원에 갔다"), found("공원"))
        assertEquals(listOf("한강 산책"), found("한강 산책"))
        assertEquals(emptyList<String>(), found("바다"))
    }

    @Test
    fun `퍼센트와 밑줄과 역슬래시와 따옴표를 글자 그대로 찾는다`() {
        for (text in listOf("100% 했다", "1000원 냈다", "a_b", "aXb", """c\d""", "cd", "it's", """\%""")) {
            app.addEntry("2027-01-15", text)
        }
        assertEquals(listOf("100% 했다"), found("100%"))
        assertEquals(listOf("a_b"), found("a_b"))
        assertEquals(listOf("a_b"), found("_"))
        assertEquals(listOf("""\%""", """c\d"""), found("""\"""))
        assertEquals(listOf("""\%"""), found("""\%"""))
        assertEquals(listOf("it's"), found("'"))
        assertEquals(listOf("""\%""", "100% 했다"), found("%"))
    }

    @Test
    fun `붙여 넣은 검색어 맨 앞의 보이지 않는 표시는 무시하고 반쪽 글자는 저장된 모양으로 찾는다`() {
        for (text in listOf("\uFEFF한강공원", "반쪽\uD83D 글자", "중간\uFEFF표시")) app.addEntry("2027-01-15", text)
        assertEquals(listOf("한강공원"), found("\uFEFF공원"))
        assertEquals(listOf("반쪽\uFFFD 글자"), found("쪽\uD83D 글"))
        assertEquals(listOf("중간\uFEFF표시"), found("간\uFEFF표"))
        assertEquals("", searchQuery("\uFEFF"))
    }

    @Test
    fun `조합형으로 입력해도, 영어의 대소문자가 달라도 찾는다`() {
        app.addEntry("2027-01-15", "한강공원")
        app.addEntry("2027-01-15", "Hello World")
        assertEquals(listOf("한강공원"), found(Normalizer.normalize("공원", Normalizer.Form.NFD)))
        assertEquals(listOf("Hello World"), found("hELLO w"))
    }

    @Test
    fun `최근 날짜부터, 같은 날은 나중에 쓴 것부터 나오고 휴지통의 일기는 빠진다`() {
        for ((date, text) in listOf(
            "2026-10-03" to "글 1", "2027-01-15" to "글 2", "2027-01-15" to "글 3", "2027-03-01" to "글 4", "2027-01-20" to "지운 글",
        )) app.addEntry(date, text)
        val trashed = app.entryRows().single { it.content == "지운 글" }.uid
        assertTrue(await { app.store.moveToTrash(trashed) })
        assertEquals(listOf("글 4", "글 3", "글 2", "글 1"), found("글"))
        await { app.store.restore(trashed) }
        assertEquals(listOf("글 4", "지운 글", "글 3", "글 2", "글 1"), found("글"))
    }

    @Test
    fun `십만 자 일기가 여러 개여도 끝의 글자까지 찾고 주변의 글을 읽는다`() {
        // 한 번에 읽으면 안드로이드가 한 번에 옮기는 크기(2MB)를 넘는다.
        repeat(12) { app.addEntry("2027-01-15", "가".repeat(MAX_ENTRY_LENGTH - 2) + "공원") }
        val entries = search("공원")
        assertEquals(12, entries.size)
        for (entry in entries) {
            val excerpt = await { app.store.excerpt(entry.uid, "공원") }!!
            assertEquals("공원", excerpt.text.substring(excerpt.matches.single()))
            assertTrue(excerpt.text.length < 200)
        }
        assertNull(await { app.store.excerpt("없는 일기", "공원") })
    }

    @Test
    fun `일기가 오천 개여도 개수가 실제와 같다`() {
        val db = app.database.openHelper.writableDatabase
        db.beginTransaction()
        for (i in 1..5_000) {
            db.execSQL(
                "INSERT INTO entries (uid, date, content, createdAt, updatedAt) VALUES (?, '2027-01-15', ?, $i, $i)",
                arrayOf("u$i", "오늘의 기록 $i " + if (i % 5 == 0) "집" else "공원"),
            )
        }
        db.setTransactionSuccessful()
        db.endTransaction()
        val entries = search("공원")
        assertEquals(4_000, entries.size)
        assertEquals((5_000 downTo 1).filter { it % 5 != 0 }.map { "u$it" }, entries.map { it.uid })
    }

    /** 둘의 규칙이 다르면 결과에는 나오는데 강조할 곳이 없다. */
    @Test
    fun `LIKE가 찾은 글에는 언제나 강조할 곳이 있고 영어와 한글에서는 둘이 똑같다`() {
        val plain = listOf("a", "A", "b", "B", "가", "각", " ", "\n", "%", "_", "\\", "1")
        val tricky = plain + listOf(
            "İ", "ı", "i", "I", "ß", "ẞ", "ſ", "s", "S", "K", "k", "Å", "å", "é", "É", "Σ", "ς", "σ", "ﬁ", "ǅ", "ǆ",
            "x\u0323", "e\u0301", "\u0301", "👩", "👨‍👩‍👧", "👍🏽", "🇰🇷", "\u200D", "ᄀ", "ᅡ", "ᆨ", "\uFE0F",
        )
        val random = Random(1)
        fun text(letters: List<String>, length: Int) = (1..length).joinToString("") { letters.random(random) }
        val db = app.database.openHelper.readableDatabase
        var hits = 0
        for (letters in listOf(plain, tricky)) repeat(4_000) {
            val content = normalizeDiaryText(text(letters, random.nextInt(1, 12)))
            val query = searchQuery(text(letters, random.nextInt(1, 4)))
            if (query.isEmpty()) return@repeat
            val liked = db.query("SELECT ? LIKE ? ESCAPE '\\'", arrayOf<Any?>(content, likePattern(query)))
                .use { it.moveToFirst() && it.getInt(0) == 1 }
            val marked = excerptOf(content, query).matches.isNotEmpty()
            val detail = "본문 ${content.map { it.code.toString(16) }} 검색어 ${query.map { it.code.toString(16) }}"
            if (liked) assertTrue(detail, marked)
            if (letters === plain) assertEquals(detail, liked, marked)
            if (liked) hits++
        }
        assertTrue("$hits", hits > 500)
    }
}
