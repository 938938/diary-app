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

/** SQLite 파일의 한 페이지. [ids]는 표의 일기 페이지일 때 그 안에 든 행의 번호다. */
class DbPage(val number: Int, val isLeaf: Boolean, val ids: List<Long>)

/** [name] 표나 인덱스의 페이지를 앞에서부터. 긴 글이 넘쳐서 따로 놓인 페이지는 들어 있지 않다. */
fun File.pagesOf(name: String): List<DbPage> {
    val root = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = ?", arrayOf(name)).use { it.moveToFirst(); it.getInt(0) }
    }
    val bytes = readBytes()
    fun byte(at: Int) = bytes[at].toInt() and 0xFF
    fun short(at: Int) = byte(at) shl 8 or byte(at + 1)
    fun int(at: Int) = short(at) shl 16 or short(at + 2)
    fun walk(page: Int): List<DbPage> {
        val start = (page - 1) * PAGE_SIZE
        val type = byte(start)
        val cells = (0 until short(start + 3)).map { start + short(start + (if (type == 5 || type == 2) 12 else 8) + it * 2) }
        return when (type) {
            5, 2 -> listOf(DbPage(page, isLeaf = false, emptyList())) + (cells.map(::int) + int(start + 8)).flatMap(::walk)
            13 -> listOf(DbPage(page, isLeaf = true, cells.map { varint(bytes, varint(bytes, it).second).first }))
            10 -> listOf(DbPage(page, isLeaf = true, emptyList()))
            else -> error("페이지 종류 $type")
        }
    }
    return walk(root)
}

private fun varint(bytes: ByteArray, at: Int): Pair<Long, Int> {
    var value = 0L
    var i = at
    while (bytes[i] < 0) value = value shl 7 or (bytes[i++].toLong() and 0x7F)
    return (value shl 7 or bytes[i].toLong()) to i + 1
}

const val PAGE_SIZE = 4_096

/** [page]번째 페이지를 쓰레기로 덮는다. 1부터 센다. */
fun File.breakPage(page: Int, byte: Byte = 'x'.code.toByte()) =
    writeBytes(readBytes().also { it.fill(byte, (page - 1) * PAGE_SIZE, page * PAGE_SIZE) })
