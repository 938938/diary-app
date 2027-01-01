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

    /** 마지막으로 성공한 백업을 만든 시각. 화면에 보여주기만 한다. 이 폰에서 백업한 적이 없으면 `null`이다. */
    fun lastBackupAt(): Long? = attempt(null) { if (LAST_BACKUP_AT in prefs) prefs.getLong(LAST_BACKUP_AT, 0) else null }

    /** 기록하지 못해도 백업 파일은 온전하므로 실패를 알리지 않는다. */
    fun recordLastBackup(at: Long) {
        attempt(false) { prefs.edit().putLong(LAST_BACKUP_AT, at).commit() }
    }

    private fun <T> attempt(onFailure: T, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        Log.e("Diary", "설정을 읽거나 쓰지 못함", e)
        onFailure
    }

    companion object {
        const val FILE_NAME = "settings"
        const val TRASH_CHECKED_DATE = "trash_checked_date"
        const val LAST_BACKUP_AT = "last_backup_at"
    }
}
