package com.localdiary.app.data

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import java.time.LocalDate

/** 화면 모드(A12). [saved]는 설정 파일에 적는 값이라 바꾸지 않는다. */
enum class ThemeMode(val saved: String) { SYSTEM("system"), LIGHT("light"), DARK("dark") }

/** 일기 DB와 따로 두는 설정(설계 4.6, 4.7). 파일을 읽고 쓰므로, 화면 모드 말고는 메인 스레드에서 부르지 않는다. */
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

    /** 첫 화면을 그리기 전에 알아야 해서 메인 스레드에서 읽는다. 기록이 없거나 모르는 값이면 휴대폰 설정을 따른다. */
    fun themeMode(): ThemeMode = attempt(null) { prefs.getString(THEME_MODE, null) }
        .let { saved -> ThemeMode.entries.find { it.saved == saved } ?: ThemeMode.SYSTEM }

    /** 파일에는 뒤에서 쓴다. 쓰지 못하면 다음에 켤 때 앞의 모드로 돌아간다. */
    fun recordThemeMode(mode: ThemeMode) = attempt(Unit) { prefs.edit { putString(THEME_MODE, mode.saved) } }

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
        const val THEME_MODE = "theme_mode"
    }
}
