package com.localdiary.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.localdiary.app.data.DamageGuard
import com.localdiary.app.data.DiaryDatabase
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

/** 앱이 한 번 켜져 있는 동안. 새로 만들면 앱을 껐다 켠 것과 같다. */
class AppRun(context: Context, time: DiaryTime, val guard: DamageGuard = DamageGuard(context, time)) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val db = DiaryDatabase.open(context, guard)
    val store = DiaryStore(db, Settings(context), time, guard, scope)

    fun stop() {
        await { store.inOrder {}.await() }
        scope.cancel()
        db.close()
    }
}

val Context.diaryFile: File get() = getDatabasePath(DiaryDatabase.FILE_NAME)

/** 일기 파일이 있는 폴더의 파일과 내용. 빈 파일은 뺀다. */
fun Context.databaseFiles(): Map<String, ByteArray> = diaryFile.parentFile!!.listFiles().orEmpty()
    .filter { it.length() > 0 }.associate { it.name to it.readBytes() }

fun Context.damagedNames(): List<String> = databaseFiles().keys.filter { it.startsWith("damaged-") }.sorted()

/** [change]를 하는 도중에 앱이 꺼진 것과 같다. `-wal`이 본체에 합쳐지지 않고 남는다. */
fun Context.dieAfter(run: AppRun, change: () -> Unit) {
    change()
    val left = databaseFiles()
    run.stop()
    for ((name, bytes) in left) File(diaryFile.parentFile, name).writeBytes(bytes)
}

/** [table]의 첫 페이지만 망가뜨린다. 앱은 열리고 그 표를 읽거나 쓸 때 손상이 드러난다. */
fun Context.damagePageOf(table: String) {
    val (size, page) = SQLiteDatabase.openDatabase(diaryFile.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING) { error("이미 손상됐다") }.use { db ->
        fun number(sql: String) = db.rawQuery(sql, null).use {
            check(it.moveToFirst()) { sql }
            it.getInt(0)
        }
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        number("PRAGMA page_size") to number("SELECT rootpage FROM sqlite_master WHERE type = 'table' AND name = '$table'")
    }
    check(page > 1) { "첫 페이지를 망가뜨리면 파일 자체가 열리지 않는다" }
    diaryFile.writeBytes(diaryFile.readBytes().also { it.fill('x'.code.toByte(), (page - 1) * size, page * size) })
}

/** [text]가 이어지는 일기가 든 첫 페이지 하나만 망가뜨린다. 옛 일기를 읽을 때만 손상이 드러나고 새 일기는 쓸 수 있다. */
fun Context.damagePageFullOf(text: Char) {
    val size = 4_096
    val bytes = diaryFile.readBytes()
    val start = (size until bytes.size step size).first { page -> (page until page + size).count { bytes[it] == text.code.toByte() } > size / 2 }
    diaryFile.writeBytes(bytes.also { it.fill('x'.code.toByte(), start, start + size) })
}
