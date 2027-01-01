package com.localdiary.app.ui.home

import com.localdiary.app.data.DIARY_DATES
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

private val FIRST_MONTH = YearMonth.from(DIARY_DATES.start)
private val LAST_MONTH = YearMonth.from(DIARY_DATES.endInclusive)

/** 달력에서 넘길 수 있는 달의 수. */
val MONTH_COUNT = FIRST_MONTH.until(LAST_MONTH, ChronoUnit.MONTHS).toInt() + 1

/** 달력의 [page]번째 달. 첫 번째가 0이다. */
fun monthAt(page: Int): YearMonth = FIRST_MONTH.plusMonths(page.toLong())

/** 폰의 날짜가 달력의 범위를 벗어나면 가장 가까운 달이다. */
fun pageOf(month: YearMonth): Int =
    FIRST_MONTH.until(month, ChronoUnit.MONTHS).coerceIn(0L, MONTH_COUNT - 1L).toInt()

/** 일요일부터 시작하는 주의 목록. 앞뒤 달의 날짜 자리는 비어 있다. */
fun weeksOf(month: YearMonth): List<List<LocalDate?>> {
    val blanks = month.atDay(1).column
    val dates = List<LocalDate?>(blanks) { null } + (1..month.lengthOfMonth()).map(month::atDay)
    return dates.chunked(7) { week -> week + List(7 - week.size) { null } }
}

/** 그 달의 몇 번째 주인지. 첫 번째가 0이다. */
val LocalDate.weekRow: Int get() = (withDayOfMonth(1).column + dayOfMonth - 1) / 7

private val LocalDate.column: Int get() = dayOfWeek.value % 7

enum class DayRing {
    NONE,

    /** 숫자를 두른 테두리. 오늘. */
    BORDER,

    /** 채워진 동그라미 바깥에 조금 떨어진 테두리. 오늘을 선택했을 때. */
    OUTER,
}

enum class NumberColor { TEXT, RED, ON_FILL }

/** 날짜 칸 하나의 모양(설계 1.8). 테두리와 점은 항상 강조색이다. */
data class DayLook(val filled: Boolean, val ring: DayRing, val dot: Boolean, val number: NumberColor, val bold: Boolean)

fun dayLook(selected: Boolean, today: Boolean, hasEntries: Boolean, sunday: Boolean) = DayLook(
    filled = selected,
    ring = when {
        !today -> DayRing.NONE
        selected -> DayRing.OUTER
        else -> DayRing.BORDER
    },
    dot = hasEntries,
    number = when {
        selected -> NumberColor.ON_FILL
        sunday -> NumberColor.RED
        else -> NumberColor.TEXT
    },
    bold = today,
)

val LocalDate.isSunday: Boolean get() = dayOfWeek == DayOfWeek.SUNDAY
