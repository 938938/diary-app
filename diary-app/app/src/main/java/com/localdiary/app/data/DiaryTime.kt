package com.localdiary.app.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/** 일기를 쓸 수 있는 날짜(D16). 달력과 복구 검사가 함께 쓴다. */
val DIARY_DATES: ClosedRange<LocalDate> = LocalDate.of(1900, 1, 1)..LocalDate.of(2100, 12, 31)

/**
 * 지금 시각과 오늘 날짜. 필요한 순간마다 물어본다.
 * 시간대를 따로 받는 이유는 Clock이 만들 때의 시간대에 고정되어, 앱이 켜진 채 시간대가 바뀌면 틀리기 때문이다.
 */
class DiaryTime(
    private val clock: Clock = Clock.systemUTC(),
    val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    fun now(): Long = clock.millis()

    fun today(): LocalDate = clock.instant().atZone(zone()).toLocalDate()

    fun untilTomorrow(): Duration =
        Duration.between(clock.instant(), today().plusDays(1).atStartOfDay(zone()).toInstant())

    /** [since]부터 [period]만큼 지났는지 바로 알리고, 지켜보는 동안 지나면 다시 알린다. [since]가 지금보다 뒤면 아직 지나지 않은 것이다. */
    fun watchPassed(since: Long, period: Duration): Flow<Boolean> = flow {
        while (true) {
            val left = since - now() + period.toMillis()
            emit(left <= 0)
            if (left <= 0) break
            delay(left)
        }
    }

    /** 오늘 날짜를 바로 알리고, 지켜보는 동안 자정마다 다시 알린다. */
    fun watchToday(): Flow<LocalDate> = flow {
        while (true) {
            emit(today())
            delay(untilTomorrow().toMillis() + 1)
        }
    }
}
