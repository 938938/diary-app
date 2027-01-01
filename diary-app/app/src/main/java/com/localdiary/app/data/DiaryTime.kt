package com.localdiary.app.data

import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/**
 * 지금 시각과 오늘 날짜. 필요한 순간마다 물어본다.
 * 시간대를 따로 받는 이유는 Clock이 만들 때의 시간대에 고정되어, 앱이 켜진 채 시간대가 바뀌면 틀리기 때문이다.
 */
class DiaryTime(
    private val clock: Clock = Clock.systemUTC(),
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    fun now(): Long = clock.millis()

    fun today(): LocalDate = clock.instant().atZone(zone()).toLocalDate()
}
