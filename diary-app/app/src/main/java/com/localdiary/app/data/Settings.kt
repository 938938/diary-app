package com.localdiary.app.data

import android.content.Context
import android.util.Log
import java.time.LocalDate

/** 일기 DB와 따로 두는 설정(설계 4.6, 4.7). 파일을 읽고 쓰므로 메인 스레드에서 부르지 않는다. */
class Settings(context: Context) {
    private val prefs by lazy { context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE) }

    /** 휴지통의 남은 날을 마지막으로 줄인 날짜. 기록이 없거나 읽을 수 없는 값이면 `null`이다. */
    fun trashCheckedDate(): LocalDate? = attempt(null) { prefs.getString(TRASH_CHECKED_DATE, null)?.let(LocalDate::parse) }

    /** 파일에 다 쓸 때까지 기다린다. 쓰지 못했으면 `false`다. 값이 그대로여도 앞에서 쓰지 못한 것이 있으면 다시 쓴다. */
    fun recordTrashChecked(date: LocalDate): Boolean =
        attempt(false) { prefs.edit().putString(TRASH_CHECKED_DATE, date.toString()).commit() }

    private fun <T> attempt(onFailure: T, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        Log.e("Diary", "설정을 읽거나 쓰지 못함", e)
        onFailure
    }

    companion object {
        const val FILE_NAME = "settings"
        const val TRASH_CHECKED_DATE = "trash_checked_date"
    }
}
