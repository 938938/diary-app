package com.localdiary.app.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** 안드로이드 없이 JVM에서 실행한다. */
class MonthGridTest {
    @Test
    fun `윤년 2월은 29일까지, 평년 2월은 28일까지 나온다`() {
        assertEquals((1..29).toList(), daysOf("2028-02"))
        assertEquals((1..28).toList(), daysOf("2027-02"))
    }

    @Test
    fun `주는 일요일부터 시작하고 앞뒤 달의 자리는 비어 있다`() {
        // 2027년 1월 1일은 금요일, 31일은 일요일이다.
        val january = weeksOf(YearMonth.parse("2027-01"))
        assertEquals(listOf(null, null, null, null, null, 1, 2), january.first().map { it?.dayOfMonth })
        assertEquals(listOf(31, null, null, null, null, null, null), january.last().map { it?.dayOfMonth })
        // 2026년 2월은 일요일에 시작해 빈 자리 없이 네 주다.
        assertEquals((1..28).toList(), weeksOf(YearMonth.parse("2026-02")).flatten().map { it?.dayOfMonth })
        assertEquals(4, weeksOf(YearMonth.parse("2026-02")).size)
    }

    @Test
    fun `달력의 모든 날짜가 제 요일 자리와 제 주에 있다`() {
        for (page in 0 until MONTH_COUNT) {
            val month = monthAt(page)
            val weeks = weeksOf(month)
            assertEquals((1..month.lengthOfMonth()).toList(), weeks.flatten().mapNotNull { it?.dayOfMonth })
            weeks.forEachIndexed { row, week ->
                assertEquals(7, week.size)
                week.forEachIndexed { column, date ->
                    if (date != null) {
                        assertEquals("$date 요일 자리", column, date.dayOfWeek.value % 7)
                        assertEquals("$date 주", row, date.weekRow)
                    }
                }
            }
        }
    }

    @Test
    fun `달력은 1900년 1월부터 2100년 12월까지이고 12월 다음은 이듬해 1월이다`() {
        assertEquals(YearMonth.parse("1900-01"), monthAt(0))
        assertEquals(YearMonth.parse("2100-12"), monthAt(MONTH_COUNT - 1))
        assertEquals(YearMonth.parse("2028-01"), monthAt(pageOf(YearMonth.parse("2027-12")) + 1))
        for (page in 0 until MONTH_COUNT) assertEquals(page, pageOf(monthAt(page)))
        // 폰의 날짜가 이상해도 앱이 멈추지 않는다.
        assertEquals(0, pageOf(YearMonth.parse("1899-12")))
        assertEquals(MONTH_COUNT - 1, pageOf(YearMonth.parse("2101-01")))
    }

    /** 기대값은 docs/design.md 1.8의 표에서 옮겼다. */
    @Test
    fun `날짜 칸의 모양은 열여섯 가지 조합에서 설계와 같다`() {
        val table = """
            선택 오늘 일기 일요일 | 채움 테두리 점 숫자    굵게
            -    -    -    -      | -    NONE   -  TEXT    -
            -    -    -    o      | -    NONE   -  RED     -
            -    -    o    -      | -    NONE   o  TEXT    -
            -    -    o    o      | -    NONE   o  RED     -
            -    o    -    -      | -    BORDER -  TEXT    o
            -    o    -    o      | -    BORDER -  RED     o
            -    o    o    -      | -    BORDER o  TEXT    o
            -    o    o    o      | -    BORDER o  RED     o
            o    -    -    -      | o    NONE   -  ON_FILL -
            o    -    -    o      | o    NONE   -  ON_FILL -
            o    -    o    -      | o    NONE   o  ON_FILL -
            o    -    o    o      | o    NONE   o  ON_FILL -
            o    o    -    -      | o    OUTER  -  ON_FILL o
            o    o    -    o      | o    OUTER  -  ON_FILL o
            o    o    o    -      | o    OUTER  o  ON_FILL o
            o    o    o    o      | o    OUTER  o  ON_FILL o
        """.trimIndent().lines().drop(1).map { it.replace("|", " ").trim().split(Regex(" +")) }
        assertEquals(16, table.map { it.take(4) }.toSet().size)
        for (row in table) {
            val (selected, today, hasEntries, sunday) = row.take(4).map { it == "o" }
            val expected = DayLook(
                filled = row[4] == "o",
                ring = DayRing.valueOf(row[5]),
                dot = row[6] == "o",
                number = NumberColor.valueOf(row[7]),
                bold = row[8] == "o",
            )
            assertEquals(row.toString(), expected, dayLook(selected, today, hasEntries, sunday))
        }
    }

    @Test
    fun `일요일만 일요일이다`() {
        val week = (10..16).map { LocalDate.of(2027, 1, it) }
        assertEquals(listOf(true, false, false, false, false, false, false), week.map { it.isSunday })
    }

    private fun daysOf(month: String) = weeksOf(YearMonth.parse(month)).flatten().mapNotNull { it?.dayOfMonth }
}
