package com.localdiary.app.data

import android.database.sqlite.SQLiteDatabase
import com.localdiary.app.AppRun
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.await
import com.localdiary.app.diaryFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

/** 망가진 첫 페이지를 빈 DB의 것으로 바꿔 읽어도 되는 까닭(설계 4.8, F14의 3번). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class, sdk = [26, 35])
class SalvagePremiseTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp

    @Test
    fun `같은 방법으로 만든 빈 DB는 표의 위치가 언제나 같고 앱을 쓴 뒤에도 그 자리다`() {
        val blanks = (1..3).map { n -> File(app.noBackupFilesDir, "blank-$n.db").also(::createBlank) }
        fillDiary()
        val used = pages(app.diaryFile)
        for (blank in blanks) assertEquals(used, pages(blank))
        assertEquals("표의 구조는 첫 페이지에 모두 들어 있다", read(app.diaryFile, SCHEMA), read(blanks[0], SCHEMA))
        assertTrue(used.size >= 7)
    }

    /** 폰의 SQLite도 이 시험의 것처럼 빈 페이지를 스스로 정리하도록(1) 만들어진다. 그렇지 않게 만든 폰에서도 같아야 한다. */
    @Test
    fun `빈 페이지를 스스로 정리하지 않는 설정에서도 표의 위치가 같다`() {
        assertEquals(listOf(listOf("1")), read(File(app.noBackupFilesDir, "normal.db").also(::createBlank), "PRAGMA auto_vacuum"))
        val blank = File(app.noBackupFilesDir, "blank.db").also(::stopAutoVacuum)
        createBlank(blank)
        stopAutoVacuum(app.diaryFile)
        fillDiary()
        assertEquals(listOf(listOf("0")), read(app.diaryFile, "PRAGMA auto_vacuum"))
        assertEquals(pages(app.diaryFile), pages(blank))
    }

    private fun fillDiary() {
        val run = AppRun(app, app.time)
        await {
            repeat(300) { n ->
                val writing = run.store.startNew(LocalDate.of(2026, 1, 1).plusDays(n.toLong())) {}
                writing.edit("일기 $n ".repeat(40))
                check(writing.save() == SaveResult.SAVED)
                if (n % 3 == 0) {
                    run.store.moveToTrash(writing.uid)
                    run.store.deleteForever(writing.uid)
                }
            }
        }
        run.stop()
    }

    private fun createBlank(file: File) = await { withContext(Dispatchers.IO) { DiaryDatabase.createBlank(app, file) } }

    private fun stopAutoVacuum(file: File) {
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use {
            it.execSQL("PRAGMA auto_vacuum = 0")
            it.execSQL("VACUUM")
        }
    }

    private fun pages(file: File) = read(file, "SELECT name, rootpage FROM sqlite_master ORDER BY rowid")

    private fun read(file: File, sql: String) = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery(sql, null).use { buildList { while (it.moveToNext()) add((0 until it.columnCount).map(it::getString)) } }
    }

    private companion object {
        const val SCHEMA = "SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY rowid"
    }
}
