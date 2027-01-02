package com.localdiary.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.text.Normalizer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 안드로이드 없이 JVM에서 실행한다. */
class DiaryTextTest {
    @Test
    fun `조합형 한글은 완성형으로 바뀐다`() {
        val decomposed = Normalizer.normalize("한강공원", Normalizer.Form.NFD)
        assertNotEquals("한강공원", decomposed)
        assertEquals("한강공원", normalizeDiaryText(decomposed))
    }

    @Test
    fun `줄바꿈은 모두 한 가지로 바뀌고 개수는 그대로다`() {
        assertEquals("가\n나\n\n다\n\n라\n", normalizeDiaryText("가\r\n나\r\n\r\n다\n\n라\r"))
    }

    @Test
    fun `앞뒤 공백과 빈 줄은 건드리지 않는다`() {
        val text = "\n\n  \t가  \n\n\n 나 \n\n"
        assertEquals(text, normalizeDiaryText(text))
    }

    @Test
    fun `맨 앞의 보이지 않는 표시만 떼고 짝 없는 서로게이트는 바꾼다`() {
        for ((text, expected) in listOf(
            "\uFEFF\uFFFE\uFEFF 글" to " 글",
            " \uFEFF글\uFFFE" to " \uFEFF글\uFFFE",
            "\uFEFF" to "",
            "\uD83D" to "\uFFFD",
            "\uDE00\uD83D\uDE00\uD83D" to "\uFFFD\uD83D\uDE00\uFFFD",
            "\uD83D\r\n\uDE00" to "\uFFFD\n\uFFFD",
        )) {
            assertEquals(expected, normalizeDiaryText(text))
            assertEquals("한 번 더 해도 같다", expected, normalizeDiaryText(expected))
        }
        // 임시 글은 줄바꿈과 조합을 쓰던 그대로 둔다.
        assertEquals("가\r\n\u1100\u1161", storableText("\uFEFF가\r\n\u1100\u1161"))
    }

    @Test
    fun `빈 글의 판정은 정리한 글이 비었는지와 언제나 같다`() {
        val chars = (0..0xFFFF).map { it.toChar() }
        for (text in chars.map { "$it" } + chars.map { "\uFEFF$it\n" } + chars.map { " $it" } + listOf("", "\uFEFF\uFFFE", " \uFEFF")) {
            assertEquals(text.map { it.code }.toString(), normalizeDiaryText(text).isNotBlank(), hasDiaryText(text))
        }
    }

    @Test
    fun `한 줄만 보여줄 때는 글이 있는 첫 줄을 고른다`() {
        assertEquals("첫 줄", firstWrittenLine("첫 줄\n둘째 줄"))
        assertEquals("글", firstWrittenLine("\n \t\n\u3000\n  글  \n다음"))
        assertEquals("\uD83C\uDF19", firstWrittenLine("\n\uD83C\uDF19"))
        assertEquals("", firstWrittenLine(" \n\n"))
    }
}

class DiaryTimeTest {
    @Test
    fun `오늘은 물어볼 때의 시각과 시간대로 구한다`() {
        var now = Instant.parse("2027-12-31T14:59:59Z")
        var zone = ZoneId.of("Asia/Seoul")
        val clock = object : Clock() {
            override fun instant() = now
            override fun getZone() = error("쓰지 않는다")
            override fun withZone(zone: ZoneId) = error("쓰지 않는다")
        }
        val time = DiaryTime(clock) { zone }

        assertEquals(LocalDate.of(2027, 12, 31), time.today())
        now = now.plusSeconds(1)
        assertEquals(LocalDate.of(2028, 1, 1), time.today())
        zone = ZoneId.of("America/New_York")
        assertEquals(LocalDate.of(2027, 12, 31), time.today())
        now = Instant.parse("2028-02-29T12:00:00Z")
        assertEquals(LocalDate.of(2028, 2, 29), time.today())
    }
}
