package com.localdiary.app.data

import android.database.sqlite.SQLiteException
import com.localdiary.app.await
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

/** 가장 낮은 지원 버전과 시험할 수 있는 가장 높은 버전에서 실제 DB 파일을 연다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class DiaryDatabaseTest {
    private val context = RuntimeEnvironment.getApplication()
    private val file: File = context.getDatabasePath(DiaryDatabase.FILE_NAME)
    private val day = LocalDate.of(2028, 2, 29)
    private val entry = Entry(uid = "a", date = day, content = "첫 줄\n\n  끝 줄 😀\"'\\", createdAt = 1, updatedAt = 2)

    @Test
    fun `앱을 다시 열어도 일기가 그대로 있다`() {
        use { it.entries().insert(entry) }
        use { assertEquals(entry, it.entries().watchDate(day).first().single().copy(id = 0)) }
    }

    @Test
    fun `파일 전체가 손상되어도 지우지 않고 오류를 낸다`() {
        use { it.entries().insert(entry) }
        keepsDamagedFile(ByteArray(8_192) { 'x'.code.toByte() })
    }

    @Test
    fun `파일 앞부분은 멀쩡하고 안쪽만 손상되어도 지우지 않고 오류를 낸다`() {
        use { db -> repeat(50) { db.entries().insert(entry.copy(uid = "$it", content = "가".repeat(2_000))) } }
        // 첫 페이지에는 DB 정보가 있고 나머지가 일기다.
        val bytes = file.readBytes()
        keepsDamagedFile(ByteArray(bytes.size) { if (it < PAGE_SIZE) bytes[it] else 'x'.code.toByte() })
    }

    @Test
    fun `파일은 열리지만 Room이 여는 중에 읽는 표가 손상되어도 지우지 않고 오류를 낸다`() {
        use { it.entries().insert(entry) }
        val error = keepsDamagedFile(damagePageOf("room_master_table"))
        // 열기가 거듭 실패하면 DB를 지우고 새로 만드는 분기로 가는 길이다. 다른 곳에서 실패하면 이 테스트는 뜻이 없다.
        assertTrue(error.stackTraceToString(), failedWhileOpening(error))
    }

    @Test
    fun `일기 표만 손상되어 앱은 열리고 조회가 실패해도 지우지 않고 오류를 낸다`() {
        use { it.entries().insert(entry) }
        val error = keepsDamagedFile(damagePageOf("entries"))
        assertFalse(error.stackTraceToString(), failedWhileOpening(error))
        use { assertEquals("다른 표는 읽힌다", emptyList<Draft>(), it.drafts().all()) }
    }

    private fun failedWhileOpening(error: Throwable) = "KeepDamagedFile.onOpen" in error.stackTraceToString()

    /** [table]의 첫 페이지만 망가뜨린 파일 내용. */
    private fun damagePageOf(table: String): ByteArray {
        var pageSize = 0
        var page = 0
        use { db ->
            fun number(sql: String) = db.openHelper.readableDatabase.query(sql).use {
                check(it.moveToFirst()) { sql }
                it.getInt(0)
            }
            pageSize = number("PRAGMA page_size")
            page = number("SELECT rootpage FROM sqlite_master WHERE type = 'table' AND name = '$table'")
        }
        assertTrue("첫 페이지를 망가뜨리면 파일 자체가 열리지 않는다", page > 1)
        val start = (page - 1) * pageSize
        return file.readBytes().also { it.fill('x'.code.toByte(), start, start + pageSize) }
    }

    /** 손상된 파일을 열어 일기를 읽는다. 그때 난 오류를 돌려준다. */
    private fun keepsDamagedFile(damaged: ByteArray): Throwable {
        listOf("-wal", "-shm").forEach { File(file.path + it).delete() }
        file.writeBytes(damaged)
        lateinit var error: Throwable

        use { db ->
            val read = runCatching { db.entries().watchDate(day).first() }
            assertTrue("빈 목록을 돌려주면 안 된다: $read", read.exceptionOrNull() is SQLiteException)
            error = read.exceptionOrNull()!!
        }

        assertArrayEquals(damaged, file.readBytes())
        val names = file.parentFile!!.list()!!.toList()
        assertTrue("$names", DiaryDatabase.FILE_NAME in names)
        return error
    }

    private fun use(block: suspend (DiaryDatabase) -> Unit) {
        val db = DiaryDatabase.open(context)
        try {
            await { block(db) }
        } finally {
            db.close()
        }
    }

    private companion object {
        const val PAGE_SIZE = 4_096
    }
}
