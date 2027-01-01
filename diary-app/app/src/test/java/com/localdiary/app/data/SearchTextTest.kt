package com.localdiary.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.text.Normalizer

/** 검색어 다듬기와, 찾은 글자 주변의 글과 강조할 자리 정하기. */
@RunWith(RobolectricTestRunner::class)
class SearchTextTest {
    /** 강조할 곳을 `[ ]`로 감싼다. */
    private fun show(content: String, query: String): String {
        val excerpt = excerptOf(normalizeDiaryText(content), searchQuery(query))
        return buildString {
            append(excerpt.text)
            for (match in excerpt.matches.reversed()) {
                insert(match.last + 1, "]")
                insert(match.first, "[")
            }
        }
    }

    @Test
    fun `검색어는 앞뒤 빈칸을 떼고 본문과 같은 방법으로 정리한다`() {
        assertEquals("한강 공원", searchQuery("  \n한강 공원 \t"))
        assertEquals("한강\n공원", searchQuery("한강\r\n공원"))
        assertEquals("공원", searchQuery(Normalizer.normalize("공원", Normalizer.Form.NFD)))
        assertEquals("", searchQuery(" \n "))
    }

    @Test
    fun `퍼센트와 밑줄과 역슬래시를 글자 그대로 찾는 모양으로 바꾼다`() {
        assertEquals("""%100\%\_\\a%""", likePattern("""100%_\a"""))
    }

    @Test
    fun `단어 중간과 맨 앞과 맨 끝과 글 전체를 찾는다`() {
        assertEquals("한강[공원]에 갔다", show("한강공원에 갔다", "공원"))
        assertEquals("[공원]에 갔다", show("공원에 갔다", "공원"))
        assertEquals("갔다 [공원]", show("갔다 공원", "공원"))
        assertEquals("[공원]", show("공원", "공원"))
    }

    @Test
    fun `여러 번 나오면 모두 표시하고 겹치는 것은 앞에서부터 센다`() {
        assertEquals("[공원] 옆 [공원]과 [공원]", show("공원 옆 공원과 공원", "공원"))
        assertEquals("[하하][하하]하", show("하하하하하", "하하"))
    }

    @Test
    fun `영어는 대소문자를 구분하지 않고 길이가 바뀌는 글자가 앞에 있어도 자리가 맞다`() {
        assertEquals("İİİ [HeLLo] World", show("İİİ HeLLo World", "hEllO"))
        assertEquals("ßßﬁ [Hello]", show("ßßﬁ Hello", "HELLO"))
        // 소문자로 바꾸면 길이가 달라지는 글자 자체
        assertEquals("a[İ]b", show("aİb", "İ"))
        assertEquals("[École]", show("École", "éCOLE"))
    }

    @Test
    fun `조합형 검색어로 찾은 자리도 맞다`() {
        val nfd = Normalizer.normalize("공원", Normalizer.Form.NFD)
        assertEquals("한강[공원]에", show("한강공원에", nfd))
        assertEquals("한강[공원]에", show(Normalizer.normalize("한강공원에", Normalizer.Form.NFD), "공원"))
    }

    @Test
    fun `이모지와 결합 문자의 일부를 찾으면 한 글자 전체를 표시한다`() {
        assertEquals("우리 [👨‍👩‍👧] 가족", show("우리 👨‍👩‍👧 가족", "👩"))
        assertEquals("[👍🏽]", show("👍🏽", "👍"))
        // 한 글자로 합쳐지지 않는 결합 문자
        assertEquals("a[x\u0323\u0302]b", show("ax\u0323\u0302b", "x"))
        assertEquals("[🇰🇷]", show("🇰🇷", "🇰🇷"))
    }

    @Test
    fun `앞뒤를 자를 때 이모지와 결합 문자의 중간에서 자르지 않는다`() {
        val family = "👨‍👩‍👧"
        for (shift in 0..12) {
            val excerpt = excerptOf(family.repeat(5) + "가".repeat(shift) + "공원" + "나".repeat(shift) + family.repeat(40), "공원")
            val around = excerpt.text.trim('…').replace(family, "").trim('가', '나')
            assertEquals("$shift", "공원", around.trimStart('가').trimEnd('나'))
            assertEquals("공원", excerpt.text.substring(excerpt.matches.single()))
        }
        // 짝이 맞지 않는 반쪽 글자가 남지 않는다.
        for (shift in 0..3) {
            val text = excerptOf("😀".repeat(30) + "a".repeat(shift) + "공원" + "b".repeat(shift) + "😀".repeat(200), "공원").text
            assertEquals(text, String(text.toByteArray(), Charsets.UTF_8))
        }
    }

    @Test
    fun `결합 문자가 비정상으로 많아도 글이 끝없이 길어지지 않는다`() {
        val excerpt = excerptOf("a" + "\u0323".repeat(50_000) + "공원" + "\u0323".repeat(50_000), "공원")
        assertTrue("${excerpt.text.length}", excerpt.text.length < 400)
        assertTrue(excerpt.text.substring(excerpt.matches.single()).startsWith("공원"))
    }

    @Test
    fun `줄바꿈과 이어진 빈칸은 빈칸 하나로 보이고 표시한 자리는 그대로 맞다`() {
        assertEquals("제목 [공원] 둘째", show("제목\n\n\n\n\n   공원\n\n둘째", "공원"))
        assertEquals("[공원] 끝", show("\n\n\n공원\n끝\n\n", "공원"))
        // 검색어 안의 빈칸과 줄바꿈은 줄이지 않는다.
        assertEquals("첫 [한강  산책] 끝", show("첫 한강  산책 끝", "한강  산책"))
        assertEquals("첫 [한강 산책] 끝", show("첫\n한강\n산책\n끝", "한강\n산책"))
    }

    @Test
    fun `일기에 쓴 말줄임표 뒤의 빈칸과 줄바꿈도 빈칸 하나로 남는다`() {
        assertEquals("음… [공원]", show("음… 공원", "공원"))
        assertEquals("음… [공원]… 끝", show("음…\n공원…\n\n끝", "공원"))
        assertEquals("… [공원]", show("…\n공원", "공원"))
        // 생략했다고 앞에 붙인 표시 뒤에는 빈칸을 두지 않는다.
        assertEquals("…" + "나".repeat(10) + " [공원]", show("가".repeat(50) + "     " + "나".repeat(10) + " 공원", "공원"))
    }

    @Test
    fun `긴 글은 찾은 글자 주변만 남기고 생략한 쪽에만 생략 표시가 있다`() {
        val long = "가".repeat(99_998)
        val end = excerptOf(long + "공원", "공원")
        assertTrue(end.text.startsWith("…가") && end.text.endsWith("가공원"))
        assertTrue(end.text.length < 20)
        val start = excerptOf("공원$long", "공원")
        assertTrue(start.text.startsWith("공원가") && start.text.endsWith("가…"))
        assertEquals(listOf(0..1), start.matches)
        assertTrue(start.text.length in 100..200)
    }

    @Test
    fun `보여줄 글의 끝에 걸린 찾은 글자를 반만 보여주지 않는다`() {
        for (gap in 110..125) {
            val excerpt = excerptOf("공원" + "가".repeat(gap) + "공원" + "나".repeat(50), "공원")
            for (match in excerpt.matches) assertEquals("공원", excerpt.text.substring(match))
            assertFalse("$gap", excerpt.text.endsWith("공…"))
        }
    }

    @Test
    fun `찾은 글자가 없으면 표시 없이 첫머리를 보여준다`() {
        assertEquals("첫머리 둘째", show("첫머리\n둘째", "공원"))
        assertEquals("", show("", "공원"))
    }
}
