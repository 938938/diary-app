package com.localdiary.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDiskIOException
import android.net.Uri
import android.os.Looper
import androidx.sqlite.db.SupportSQLiteDatabase
import com.localdiary.app.AppRun
import com.localdiary.app.PAGE_SIZE
import com.localdiary.app.SEOUL
import com.localdiary.app.TestBackupFiles
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.await
import com.localdiary.app.breakPage
import com.localdiary.app.breakSettingsWrites
import com.localdiary.app.databaseFiles
import com.localdiary.app.diaryFile
import com.localdiary.app.dieAfter
import com.localdiary.app.pagesOf
import com.localdiary.app.repairSettingsWrites
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

private const val KEPT = "damaged-20270115-090000"
private const val OLD = "damaged-20261201-120000"

/** 망가진 파일에서 일기 꺼내기(F14). 화면은 거치지 않는다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class, sdk = [26, 35])
class SalvageTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val file = app.diaryFile
    private val folder = file.parentFile!!
    private val copies = File(app.noBackupFilesDir, Salvage.FOLDER)
    private val day = LocalDate.of(2027, 1, 15)
    private val record get() = app.getSharedPreferences(DamageGuard.RECORD_NAME, Context.MODE_PRIVATE)

    /** 파일에 있는 일기. 내부 번호는 꺼내면서 바뀌므로 견주지 않는다. */
    private data class Saved(
        val uid: String,
        val date: String,
        val content: String,
        val createdAt: Long,
        val updatedAt: Long,
        val trashDaysLeft: Int? = null,
        val backedUp: Boolean = false,
    )

    @After
    fun makeWritable() {
        app.repairSettingsWrites()
        app.noBackupFilesDir.setWritable(true)
    }

    // 1~7: 꺼내기

    @Test
    fun `일기 페이지 하나가 망가지면 그 페이지에 없던 일기는 모두 그대로 들어온다`() {
        val all = fill()
        val good = file.readBytes()
        val leaves = file.pagesOf("entries").filter { it.isLeaf }
        assertTrue("표가 여러 페이지여야 한다: ${leaves.size}", leaves.size > 10)
        for (leaf in listOf(leaves.first(), leaves[leaves.size / 2], leaves.last())) for (byte in listOf('x'.code.toByte(), 0)) {
            startOver(good)
            file.breakPage(leaf.number, byte)
            val result = openDamaged()
            val expected = all.filterIndexed { i, _ -> i + 1L !in leaf.ids }
            assertSaved(expected.map { it.salvaged() })
            assertEquals(SalvageResult(expected.count { it.trashDaysLeft == null }, expected.count { it.trashDaysLeft != null }, isMissing = true), result)
        }
    }

    @Test
    fun `인덱스만 망가졌으면 일기가 하나도 빠지지 않는다`() {
        val all = fill()
        val good = file.readBytes()
        val uids = file.pagesOf("index_entries_uid")
        val dates = file.pagesOf("index_entries_date_createdAt")
        val kinds = listOf(listOf(uids.first()), listOf(uids.last()), listOf(dates[dates.size / 2]), uids + dates)
        for (pages in kinds) {
            startOver(good)
            for (page in pages) file.breakPage(page.number)
            assertEquals("읽지 못한 일기가 없다", false, openDamaged()?.isMissing)
            assertSaved(all.map { it.salvaged() })
        }
    }

    @Test
    fun `첫 페이지가 망가져도 일기가 모두 들어온다`() {
        val all = fill()
        val good = file.readBytes()
        val kinds = mapOf<String, (ByteArray) -> Unit>(
            "머리글의 이름" to { it.fill(7, 0, 16) },
            "머리글 전체" to { it.fill(0, 0, 100) },
            "첫 페이지 전체" to { it.fill('x'.code.toByte(), 0, PAGE_SIZE) },
            "첫 페이지가 0" to { it.fill(0, 0, PAGE_SIZE) },
        )
        for ((kind, damage) in kinds) {
            startOver(good)
            file.writeBytes(good.copyOf().also(damage))
            assertEquals(kind, true, openDamaged()?.isMissing)
            assertSaved(all.map { it.salvaged() }, kind)
        }
    }

    @Test
    fun `글자 방식을 적은 곳이 망가져도 글이 다른 글자로 들어오지 않는다`() {
        val all = fill()
        keepAs(KEPT)
        val kept = File(folder, KEPT)
        kept.writeBytes(kept.readBytes().also { it[59] = 2 })
        salvage()
        assertSaved(all.map { it.salvaged() })
    }

    @Test
    fun `뒤가 잘린 파일에서는 남아 있는 페이지의 일기가 들어온다`() {
        val all = fill()
        val leaves = file.pagesOf("entries").filter { it.isLeaf }
        val end = file.readBytes().size / PAGE_SIZE * 2 / 3
        val left = leaves.filter { it.number <= end }
        assertTrue("${left.size} / ${leaves.size}", left.size in 1 until leaves.size)
        file.writeBytes(file.readBytes().copyOf(end * PAGE_SIZE))
        openDamaged()
        assertSaved(left.flatMap { it.ids }.sorted().map { all[it.toInt() - 1].salvaged() })
    }

    @Test
    fun `본체에 합쳐지지 않고 -wal에만 있던 일기도 들어온다`() {
        val all = fill()
        for (kind in listOf("일기 페이지", "첫 페이지", "본체 없음", "본체가 0바이트")) {
            startOver(null)
            insert(all.take(200))
            val late = all.drop(200)
            val run = AppRun(app, app.time)
            app.dieAfter(run) { insertInto(run.sql, late) }
            when (kind) {
                "일기 페이지" -> file.breakPage(pagesInMain().filter { it.isLeaf }[2].number)
                "첫 페이지" -> file.breakPage(1)
                "본체 없음" -> check(file.delete())
                else -> file.writeBytes(ByteArray(0))
            }
            check(File(file.path + "-wal").length() > 0)
            // 첫 페이지가 -wal에 있으면 SQLite가 되살려 손상이 아닐 수 있다. 옮겨 둔 파일로 바로 시험한다.
            keepAs(KEPT)
            salvage()
            val saved = saved().map { it.copy(trashDaysLeft = null) }.toSet()
            for (entry in late) assertTrue("$kind ${entry.uid}", entry.salvaged().copy(trashDaysLeft = null) in saved)
            if (kind == "첫 페이지") assertEquals(all.size, saved.size)
        }
    }

    @Test
    fun `여러 페이지에 걸친 긴 일기가 그대로이고 그 페이지가 망가지면 그 일기만 빠진다`() {
        val long = Saved(uid(900), "2027-01-10", "긴 글 😀\n\n\n끝 줄\t".repeat(10_000).take(99_998) + "끝.", 5, 6)
        val all = fill(listOf(long))
        val good = file.readBytes()
        startOver(good)
        file.breakPage(file.pagesOf("index_entries_uid").first().number)
        openDamaged()
        assertSaved(all.map { it.salvaged() })

        val own = (file.pagesOf("entries") + file.pagesOf("index_entries_uid")).map { it.number }.toSet()
        startOver(good)
        val text = long.content.toByteArray()
        val middle = text.copyOfRange(text.size / 2, text.size / 2 + 300)
        val page = (1..good.size / PAGE_SIZE).first { n ->
            val part = good.copyOfRange((n - 1) * PAGE_SIZE, n * PAGE_SIZE)
            n !in own && part.count { it == '\n'.code.toByte() } > 100 && String(part, Charsets.ISO_8859_1).contains(String(middle.copyOf(60), Charsets.ISO_8859_1))
        }
        for (byte in listOf('x'.code.toByte(), 0)) {
            startOver(good)
            file.breakPage(page, byte)
            assertEquals(true, openDamaged()?.isMissing)
            val saved = saved()
            val others = all.filter { it.uid != long.uid }.map { it.salvaged() }
            assertEquals(emptyList<String>(), others.filter { it !in saved }.map { it.uid })
            assertTrue("긴 일기의 원래 번호로 온전하지 않은 글이 들어오면 안 된다", saved.none { it.uid == long.uid })
            assertTrue(saved.size - others.size in 0..1)
        }
    }

    @Test
    fun `쓰레기뿐이거나 모두 0이면 하나도 꺼내지 않고 정상으로 열린다`() {
        fill()
        val size = file.length().toInt()
        for (bytes in listOf(ByteArray(size) { 'x'.code.toByte() }, ByteArray(size), ByteArray(size) { (it * 31 % 251).toByte() }, "짧다".toByteArray())) {
            startOver(bytes)
            val result = openDamaged()
            assertEquals(SalvageResult(isMissing = true), result)
            assertSaved(emptyList())
            open { write("새 일기"); assertEquals(listOf("새 일기"), contents()) }
        }
    }

    @Test
    fun `하다 만 쓰기가 -journal에 남아 있으면 되돌린 뒤 읽고 원본은 그대로다`() {
        val all = fill()
        // 앱은 -wal을 쓰지만 메모리가 적은 폰에서는 -journal을 쓴다.
        var left = emptyMap<String, ByteArray>()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
            db.rawQuery("PRAGMA cache_size = 1", null).use { it.moveToFirst() }
            db.beginTransaction()
            db.execSQL("UPDATE entries SET content = '하다 만 글' || hex(zeroblob(500))")
            left = app.databaseFiles()
            db.endTransaction()
        }
        assertTrue("${left.keys}", "diary.db-journal" in left)
        startOver(null)
        for ((name, bytes) in left) File(folder, name.replace("diary.db", KEPT)).writeBytes(bytes)
        check(record.edit().putBoolean("unread", true).commit())
        assertNotEquals("되돌릴 것이 있어야 이 시험이 뜻이 있다", 0, left.getValue("diary.db-journal").size)
        salvage()
        assertSaved(all.map { it.salvaged() })
    }

    // 8: 온전하지 않은 행

    @Test
    fun `온전하지 않은 행은 새 uid로 들어오고 빈 글과 글이 아닌 것은 들어오지 않는다`() {
        val written = millis("2026-03-04T23:30")
        fill(emptyList(), count = 0) { db ->
            fun put(vararg values: Any?) = db.execSQL("INSERT INTO entries VALUES (NULL, ?, ?, ?, ?, ?, ?, 1)", values)
            put("uid가 아님", "2026-01-01", "번호가 이상함", 1L, 2L, null)
            put(uid(2), "2026-02-30", "날짜가 없는 날", written, written + 1, null)
            put(uid(3), "3000-01-01", "범위 밖의 날짜", Long.MAX_VALUE, written, 7)
            put(uid(4), "", "날짜도 시각도 모름", Long.MAX_VALUE, Long.MIN_VALUE, null)
            put(uid(5), "2026-01-05", "깨진 글자 \uFFFD", 5L, 6L, null)
            put(uid(6), "2026-01-06", "시각 하나만 모름", 7L, "x", "모름")
            put(uid(7), "2026-01-07", " \n ", 1L, 1L, null)
            put(uid(8), "2026-01-08", ByteArray(5), 1L, 1L, null)
            put(uid(9), "2026-01-09", "가".repeat(MAX_RESTORED_LENGTH + 1), 1L, 1L, null)
            put(uid(10), "2026-01-10", "온전함", 1L, 2L, 3)
            db.execSQL("INSERT INTO entries VALUES (NULL, ?, '2026-01-11', CAST(x'61FF62' AS TEXT), 1, 2, NULL, 0)", arrayOf(uid(11)))
        }
        keepAs(KEPT)
        val changed = millis("2026-12-25T10:00")
        check(File(folder, KEPT).setLastModified(changed))
        // 앞서 옮긴 파일의 다른 부분이 더 나중에 바뀌었을 수 있다.
        for (part in listOf("-wal", "-shm")) File(folder, KEPT + part).let { if (it.exists()) check(it.setLastModified(changed)) }
        val expected = listOf(
            Saved(made(1), "2026-01-01", "번호가 이상함", 1, 2),
            Saved(made(2), "2026-03-04", "날짜가 없는 날", written, written + 1),
            Saved(made(3), "2026-03-04", "범위 밖의 날짜", written, written, 30),
            Saved(made(4), "2026-12-25", "날짜도 시각도 모름", changed, changed),
            Saved(made(5), "2026-01-05", "깨진 글자 \uFFFD", 5, 6),
            Saved(made(6), "2026-01-06", "시각 하나만 모름", 7, 7),
            Saved(uid(10), "2026-01-10", "온전함", 1, 2, 30),
            Saved(made(11), "2026-01-11", "a\uFFFDb", 1, 2),
        )
        assertEquals(SalvageResult(entries = 6, trashed = 2, known = 0, broken = 7, isMissing = true), salvage())
        assertSaved(expected)

        // 그 뒤 원래 번호의 온전한 일기가 든 백업을 복구하면 그것도 들어온다.
        open {
            val backup = (2..5).map { BackupEntry(uid(it), day, "온전한 글 $it", 1, 1, false) }
            assertEquals(MergeResult(added = 4), await { store.merge(backup) })
        }
    }

    @Test
    fun `온전하지 않아도 원래 일기가 같은 글로 이미 있으면 또 넣지 않는다`() {
        fill(emptyList(), count = 0) { it.execSQL("INSERT INTO entries VALUES (NULL, '${uid(1)}', '?', '같은 글', 1, 2, NULL, 0)") }
        keepAs(KEPT)
        open { await { store.merge(listOf(BackupEntry(uid(1), day, "같은 글", 1, 1, false))) } }
        assertEquals(SalvageResult(entries = 1, known = 1), salvage())
        assertEquals(listOf(uid(1)), saved().map { it.uid })
    }

    @Test
    fun `한 파일에 같은 일기가 둘이면 최근 것만 넣고 하나로 센다`() {
        fill(emptyList(), count = 0) { db ->
            db.execSQL("DROP INDEX index_entries_uid")
            for ((text, at) in listOf("둘째" to 5, "셋째" to 9, "첫째" to 1)) {
                db.execSQL("INSERT INTO entries VALUES (NULL, '${uid(1)}', '2027-01-01', '$text', 1, $at, NULL, 0)")
            }
        }
        keepAs(KEPT)
        assertEquals(1, salvage()?.entries)
        assertEquals(listOf("셋째"), saved().map { it.content })
    }

    // 9~12: 합치기

    @Test
    fun `새 파일에 있는 일기와 복구할 때와 같은 규칙으로 합치고 더 최신 글을 덮지 않는다`() {
        for (here in listOf(null, 1L, 2L, 3L)) for (hereTrashed in listOf(false, true)) for (fileTrashed in listOf(false, true)) {
            startOver(null)
            insert(listOf(Saved(uid(1), "2027-01-02", "파일의 글", 1, 2, 9.takeIf { fileTrashed }, backedUp = true)))
            keepAs(KEPT)
            if (here != null) insert(listOf(Saved(uid(1), "2027-01-03", "폰의 글", 1, here, 5.takeIf { hereTrashed }, backedUp = true)))
            val backup = listOf(BackupEntry(uid(1), LocalDate.of(2027, 1, 2), "파일의 글", 1, 2, fileTrashed))
            // 휴지통에 있는 더 최신의 백업.
            val other = listOf(BackupEntry(uid(1), LocalDate.of(2027, 1, 4), "백업의 글", 1, 4, true))
            val kind = "$here $hereTrashed $fileTrashed"

            // 백업에서 복구한 결과를 답으로 삼는다.
            val before = file.takeIf { it.exists() }?.readBytes()
            fun outcome(vararg steps: () -> Unit): Saved {
                steps.forEach { it() }
                return saved().single()
            }
            val salvaged = outcome({ salvage() })
            val isFileNewer = here == null || here < 2
            assertEquals(kind, if (isFileNewer) "파일의 글" to "2027-01-02" else "폰의 글" to "2027-01-03", salvaged.content to salvaged.date)
            val isTrashed = fileTrashed && (here == null || hereTrashed)
            assertEquals(kind, if (!isTrashed) null else if (here == null) 30 else 5, salvaged.trashDaysLeft)
            assertEquals("$kind: 백업한 것으로 표시", !isFileNewer, salvaged.backedUp)
            restart(before)
            assertEquals(kind, outcome({ open { await { store.merge(backup) } } }).copy(backedUp = false), salvaged.copy(backedUp = false))

            restart(before)
            val first = outcome({ open { await { store.merge(other) } } }, { salvage() })
            restart(before)
            val second = outcome({ salvage() }, { open { await { store.merge(other) } } })
            assertEquals("$kind: 순서", first.copy(trashDaysLeft = null), second.copy(trashDaysLeft = null))
            assertEquals("$kind: 순서", first.trashDaysLeft == null, second.trashDaysLeft == null)
            assertEquals("백업의 글", first.content)
        }
    }

    @Test
    fun `휴지통에 있던 일기는 30일 남음으로 들어오고 그날 켜 둔 채 날을 세도 줄지 않는다`() {
        open { await { store.ageTrash() } }
        insert(listOf(Saved(uid(1), "2027-01-15", "지운 일기", 1, 2, 3), Saved(uid(2), "2027-01-15", "산 일기", 1, 2)))
        keepAs(KEPT)
        app.clock.advance(Duration.ofDays(5))
        assertEquals(SalvageResult(entries = 1, trashed = 1), salvage())
        open {
            await { store.ageTrash() }
            assertEquals(listOf("산 일기"), contents())
            assertEquals(mapOf(day to 1), await { store.watchCounts(day, day).first() })
            assertEquals(1, await { store.watchMatches("일기").first() }.size)
            assertEquals(listOf<Int?>(30), await { store.watchTrash().first() }.map { it.trashDaysLeft })
        }
    }

    @Test
    fun `고치다 만 글이 있으면 고친 글이 남고 일기는 하나이며 폰 시계가 뒤로 가 있었어도 같다`() {
        for (back in listOf(0L, 400L)) for (kind in listOf("옮길 때 읽음", "첫 페이지", "일기 페이지")) {
            startOver(null)
            val all = fill(listOf(Saved(uid(500), "2027-01-15", "고치기 전", 10, millis("2027-01-14T09:00"))))
            app.clock.set("2027-01-15T09:00")
            app.clock.advance(Duration.ofDays(-back))
            open {
                check(await { store.putDraft(uid(500), day, "고친 글") })
                check(await { store.putDraft(uid(501), day, "새로 쓰다 만 글") })
                check(await { store.putDraft(uid(502), day, " ") })
            }
            when (kind) {
                "첫 페이지" -> file.breakPage(1)
                "옮길 때 읽음" -> file.breakPage(file.pagesOf("index_entries_uid").last().number)
                else -> file.breakPage(file.pagesOf("entries").single { all.size.toLong() in it.ids }.number)
            }
            openDamaged()
            val saved = saved()
            assertEquals("$kind $back", listOf("고친 글"), saved.filter { it.uid == uid(500) }.map { it.content })
            assertEquals("$kind $back", listOf("새로 쓰다 만 글"), saved.filter { it.uid == uid(501) }.map { it.content })
            assertTrue(saved.none { it.uid == uid(502) })
            if (kind != "일기 페이지") {
                assertEquals(all.size + 1, saved.size)
                assertEquals("$kind $back: 처음 쓴 시간", 10L, saved.single { it.uid == uid(500) }.createdAt)
                assertTrue(saved.single { it.uid == uid(500) }.updatedAt > millis("2027-01-14T09:00"))
            }
        }
    }

    @Test
    fun `폰 시계가 뒤로 가 있어도 꺼내기 전에 이어 고친 글을 나중에 꺼낸 글이 덮지 않는다`() {
        fill(listOf(Saved(uid(500), "2027-01-15", "고치기 전", 10, millis("2027-01-14T09:00"))))
        app.clock.advance(Duration.ofDays(-400))
        open { check(await { store.putDraft(uid(500), day, "쓰다 만 글") }) }
        file.breakPage(file.pagesOf("index_entries_uid").last().number)
        DamageGuard(app, app.time).report()
        open(onStep = { throw IOException() }) {
            salvageNow()
            val writing = await { store.startWriting(uid(500), null) {} }!!
            assertEquals("쓰다 만 글", writing.text)
            writing.edit("이어 고친 글")
            check(await { writing.save() } == SaveResult.SAVED)
        }
        salvage()
        assertEquals(listOf("이어 고친 글"), saved().filter { it.uid == uid(500) }.map { it.content })
    }

    // 꺼내는 사이에 쓰고 있는 일기. 새 파일에는 백업에서 복구한 옛 글이 있고 망가진 파일에는 더 최신 글이 있다.

    /** 쓰고 있는 1번 일기 대신 따로 넣은 일기의 번호. */
    private val apart = UUID.nameUUIDFromBytes("$KEPT:${uid(1)}".toByteArray()).toString()

    private fun keepNewer(trashed: Boolean = false) {
        insert(listOf(Saved(uid(1), "2027-01-10", "최신 글", 1, 20, 5.takeIf { trashed })))
        keepAs(KEPT)
        insert(listOf(Saved(uid(1), "2027-01-15", "옛 글", 1, 10, backedUp = true)))
    }

    private fun Run.openWriting(uid: String) = await { store.startWriting(uid, null) {} }!!

    private val separated get() = Saved(apart, "2027-01-10", "최신 글", 1, 20)

    @Test
    fun `쓰고 있는 일기의 더 최신 글은 따로 들어오고 고치지 않고 닫으면 아무것도 바뀌지 않는다`() {
        for (trashed in listOf(false, true)) {
            startOver(null)
            keepNewer(trashed)
            open {
                val writing = openWriting(uid(1))
                assertEquals(SalvageResult(entries = 1), salvageNow())
                val before = saved(this)
                assertEquals(listOf(Saved(uid(1), "2027-01-15", "옛 글", 1, 10, backedUp = true), separated), before)
                assertEquals(SaveResult.UNCHANGED, await { writing.save() })
                assertEquals(before, saved(this))
            }
        }
    }

    @Test
    fun `쓰고 있는 일기를 고치거나 날짜만 바꿔 저장해도 따로 들어온 최신 글이 남는다`() {
        val changes = listOf<Pair<(Writing) -> Unit, Pair<String, String>>>(
            { it: Writing -> it.edit("고친 글") } to ("2027-01-15" to "고친 글"),
            { it: Writing -> it.moveTo(LocalDate.of(2027, 1, 3)) } to ("2027-01-03" to "옛 글"),
        )
        for ((change, expected) in changes) for (changeFirst in listOf(true, false)) {
            startOver(null)
            keepNewer()
            open {
                val writing = openWriting(uid(1))
                if (changeFirst) {
                    change(writing)
                    writing.saveDraftNow()
                }
                assertEquals(SalvageResult(entries = 1), salvageNow())
                if (!changeFirst) change(writing)
                assertEquals(SaveResult.SAVED, await { writing.save() })
                assertEquals(setOf(expected, "2027-01-10" to "최신 글"), saved(this).map { it.date to it.content }.toSet())
                assertEquals(2, saved(this).size)
            }
        }
    }

    @Test
    fun `따로 넣은 직후 꺼졌다 다시 해도 같은 글이 둘이 되지 않고 옛 글도 남는다`() {
        for (kind in listOf("그대로", "따로 넣은 것을 고침", "따로 넣은 것을 완전히 삭제")) {
            startOver(null)
            keepNewer()
            var isMerged = false
            open(onStep = { if (it == SalvageStep.MERGED) { isMerged = true; awaitCancellation() } }) {
                openWriting(uid(1))
                salvage.start()
                waitUntil { isMerged }
                assertEquals(2, saved(this).size)
            }
            open {
                if (kind == "따로 넣은 것을 고침") openWriting(apart).let { it.edit("더 고친 글"); await { it.save() } }
                if (kind == "따로 넣은 것을 완전히 삭제") assertTrue(await { store.moveToTrash(apart) && store.deleteForever(apart) })
            }
            val before = saved()
            val isDeleted = before.size == 1
            val result = salvage()
            assertEquals(kind, if (isDeleted) SalvageResult() else SalvageResult(entries = 1, known = 1), result)
            assertEquals(kind, before, saved())
            assertEquals("옛 글", saved().first().content)
        }
    }

    @Test
    fun `쓰고 있어도 파일의 글이 더 최신이 아니거나 같으면 따로 넣지 않는다`() {
        for ((text, at) in listOf("다른 옛 글" to 10L, "옛 글" to 20L)) {
            startOver(null)
            insert(listOf(Saved(uid(1), "2027-01-15", text, 1, at)))
            keepAs(KEPT)
            insert(listOf(Saved(uid(1), "2027-01-15", "옛 글", 1, 10)))
            open {
                val writing = openWriting(uid(1))
                assertEquals(SalvageResult(entries = 1, known = 1), salvageNow())
                assertEquals(SaveResult.UNCHANGED, await { writing.save() })
                assertEquals(listOf("옛 글"), saved(this).map { it.content })
            }
        }
    }

    @Test
    fun `쓰기 화면이 글을 읽는 것과 합치기가 어떤 순서로 겹쳐도 최신 글이 남는다`() {
        for (writeFirst in listOf(true, false)) {
            startOver(null)
            keepNewer()
            open {
                contents()
                val found = listOf(SalvagedEntry(BackupEntry(uid(1), LocalDate.of(2027, 1, 10), "최신 글", 1, 20, false), isBroken = false, brokenUid = null))
                // 앞의 일이 차례를 잡고 있는 동안 둘 다 줄을 선다.
                val gate = CompletableDeferred<Unit>()
                store.inOrder { gate.await() }
                lateinit var writing: Deferred<Writing?>
                val open = { writing = store.scope.async { store.startWriting(uid(1), null) {} } }
                if (writeFirst) open()
                val merging = store.scope.async { store.mergeSalvaged(KEPT, found) }
                if (!writeFirst) open()
                gate.complete(Unit)
                val text = await { merging.await(); writing.await() }!!
                assertEquals(if (writeFirst) "옛 글" else "최신 글", text.text)
                assertEquals(SaveResult.UNCHANGED, await { text.save() })
                assertEquals(if (writeFirst) listOf("옛 글", "최신 글") else listOf("최신 글"), saved(this).map { it.content })
            }
        }
    }

    @Test
    fun `시스템이 되살린 쓰기 화면이 아직 글을 읽기 전에 합쳐도 쓰던 글과 최신 글이 모두 남는다`() {
        for (hasDraft in listOf(true, false)) {
            startOver(null)
            keepNewer()
            if (hasDraft) open { check(await { store.putDraft(uid(1), day, "고치던 글") }) }
            open {
                await { store.saveLeftovers(except = setOf(uid(1))) }
                await { salvage.start().join() }
                val writing = openWriting(uid(1))
                assertEquals(if (hasDraft) "고치던 글" else "최신 글", writing.text)
                assertEquals(hasDraft, writing.isChanged)
                await { writing.save() }
                assertEquals(if (hasDraft) listOf("고치던 글", "최신 글") else listOf("최신 글"), saved(this).map { it.content })
            }
        }
    }

    @Test
    fun `쓰고 있는 글은 메인 스레드에서만 확인한다`() {
        open {
            contents()
            val threads = mutableListOf<Thread>()
            val open = object : LinkedHashSet<Writing>() {
                override fun iterator(): MutableIterator<Writing> {
                    synchronized(threads) { threads += Thread.currentThread() }
                    return super.iterator()
                }
            }
            DiaryStore::class.java.getDeclaredField("open").apply { isAccessible = true }.set(store, open)
            val found = listOf(SalvagedEntry(BackupEntry(uid(1), day, "글", 1, 2, false), isBroken = false, brokenUid = null))
            // 백업과 꺼내기는 다른 스레드에서 부른다.
            await { withContext(Dispatchers.IO) { store.mergeSalvaged(KEPT, found) } }
            await { withContext(Dispatchers.IO) { store.exportEntries {} } }
            assertTrue(threads.size >= 3)
            assertEquals(setOf(Looper.getMainLooper().thread), threads.toSet())
        }
    }

    // 13~19: 다시 하기와 삭제

    @Test
    fun `끝났다고 기록한 직후 꺼지면서 남은 사본은 다음에 켤 때 지운다`() {
        insert(listOf(Saved(uid(1), "2027-01-15", "일기", 1, 2)))
        keepAs(KEPT)
        salvage()
        check(copies.mkdirs())
        File(copies, "copy.db").writeText("남은 사본")
        open(onStep = { error("다시 읽었다") }) { salvageNow() }
        assertFalse(copies.exists())
    }

    @Test
    fun `어느 때 꺼져도 다음에 켜면 끝까지 하고 두 번 들어가지 않으며 안내가 나온다`() {
        // 온전하지 않은 일기의 새 uid는 다시 읽어도 같아야 한다.
        val all = fill(listOf(Saved("깨진 번호", "2027-01-15", "번호를 잃은 일기", 1, 2)))
            .map { if (it.uid == "깨진 번호") it.copy(uid = made(251)) else it }
        file.breakPage(1)
        val good = file.readBytes()
        for (confirmed in listOf(false, true)) for (step in SalvageStep.entries) {
            startOver(good)
            if (confirmed) keepAs(KEPT, unread = false)
            var times = 0
            // 읽는 중에는 몇 개를 읽은 뒤에 꺼진다.
            open(onStep = { if (it == step && (step != SalvageStep.READING || ++times == 50)) awaitCancellation() }) {
                await { store.saveLeftovers(emptySet()) }
                salvage.start()
                waitUntil { if (step == SalvageStep.READING) times == 50 else copies.exists() && (step == SalvageStep.COPYING || saved(this).isNotEmpty()) }
                assertTrue(salvage.isWorking)
            }
            assertEquals("$step", step == SalvageStep.MERGED, saved().isNotEmpty())
            val result = salvage()
            assertSaved(all.map { it.salvaged() }, "$step")
            val known = if (step == SalvageStep.MERGED) all.size else 0
            assertEquals("$step", all.size to known, result!!.let { it.entries + it.trashed to it.known })
            assertEquals("$step", result, salvage())
        }
    }

    @Test
    fun `나눠 합치는 도중에 꺼져도 다음에 나머지가 들어온다`() {
        val all = fill()
        keepAs(KEPT, unread = false)
        var times = 0
        open(batch = 1_000, onStep = { if (it == SalvageStep.READING && ++times == 100) awaitCancellation() }) {
            salvage.start()
            waitUntil { times == 100 }
        }
        val some = saved()
        assertTrue("${some.size}", some.size in 1 until all.size)
        val result = open(batch = 1_000) { salvageNow() }
        assertSaved(all.map { it.salvaged() })
        assertEquals(all.size to some.size, result!!.let { it.entries + it.trashed to it.known })
    }

    @Test
    fun `끝난 파일은 다시 읽지 않고 그 뒤에 고치거나 완전히 삭제한 일기가 되돌아오지 않는다`() {
        insert((1..5).map { Saved(uid(it), "2027-01-15", "일기 $it", 1, 2) })
        keepAs(KEPT)
        salvage()
        open {
            assertTrue(await { store.moveToTrash(uid(1)) && store.deleteForever(uid(1)) })
            val writing = await { store.startWriting(uid(2), null) {} }!!
            writing.edit("고친 글")
            check(await { writing.save() } == SaveResult.SAVED)
            guard.markRead()
        }
        repeat(3) {
            open(onStep = { error("다시 읽었다") }) { assertNull(salvageNow()) }
            assertEquals(listOf("고친 글", "일기 3", "일기 4", "일기 5"), saved().map { it.content }.sorted())
        }
        assertEquals(setOf("salvaged.$KEPT"), record.all.keys)
    }

    @Test
    fun `꺼내지 못한 동안 완전히 삭제한 일기는 나중에 꺼내도 들어오지 않고 휴지통은 저절로 줄지 않는다`() {
        open { await { store.ageTrash() } }
        val inFile = (1..4).map { Saved(uid(it), "2027-01-15", "일기 $it", 1, 2) } +
            Saved("이상한 번호", "2027-01-15", "온전하지 않음", 1, 2)
        insert(inFile)
        keepAs(KEPT)
        insert((1..3).map { Saved(uid(it), "2027-01-15", "일기 $it", 1, 2, trashDaysLeft = 1) })
        open(onStep = { throw IOException() }) {
            salvageNow()
            assertEquals(DamageNotice.NotNow, salvage.notice.value)
            assertTrue(await { store.deleteForever(uid(1)) })
            app.breakSettingsWrites()
            assertFalse("적어 두지 못하면 지우지 않는다", await { store.deleteForever(uid(2)) })
            app.repairSettingsWrites()
            repeat(9) {
                app.clock.advance(Duration.ofDays(1))
                await { store.ageTrash() }
            }
            assertEquals(listOf<Int?>(1, 1), await { store.watchTrash().first() }.map { it.trashDaysLeft })
        }
        assertEquals(1, record.all.keys.count { it.startsWith("gone.") })
        assertEquals(4, salvage()?.entries)
        assertEquals(setOf("일기 2", "일기 3", "일기 4", "온전하지 않음"), saved().map { it.content }.toSet())
        assertEquals("모두 끝나면 삭제한 기록도 지운다", 0, record.all.keys.count { it.startsWith("gone.") })
        // 이제는 날을 센다.
        open {
            assertTrue(await { store.moveToTrash(uid(4)) })
            app.clock.advance(Duration.ofDays(1))
            await { store.ageTrash() }
            assertEquals(listOf<Int?>(29), await { store.watchTrash().first() }.map { it.trashDaysLeft })
        }
    }

    @Test
    fun `완전히 삭제한 뒤 백업에서 복구한 일기는 나중에 망가진 파일에서 꺼낼 수 있다`() {
        insert(listOf(Saved(uid(1), "2027-01-15", "일기", 1, 2)))
        keepAs(OLD)
        insert(listOf(Saved(uid(1), "2027-01-15", "일기", 1, 2, trashDaysLeft = 1)))
        // 앞의 파일은 읽다가 거듭 꺼져 그만두었다. 그래도 업데이트 뒤에 다시 꺼내므로 삭제한 것을 적는다.
        check(record.edit().putString("tries.$OLD", "4:1").commit())
        open {
            assertTrue(await { store.deleteForever(uid(1)) })
            assertEquals(MergeResult(added = 1), await { store.merge(listOf(BackupEntry(uid(1), day, "복구한 일기", 1, 2, false))) })
        }
        file.breakPage(1)
        openDamaged()
        assertEquals(listOf("복구한 일기"), saved().map { it.content })
        // 삭제한 일기를 적은 파일에서는 들어오지 않는다.
        open { assertTrue(await { store.moveToTrash(uid(1)) && store.deleteForever(uid(1)) }) }
        open(version = 2) { salvageNow() }
        assertEquals(emptyList<Saved>(), saved())
    }

    @Test
    fun `복사하거나 저장하지 못하면 새 파일은 그대로이고 일기를 쓸 수 있으며 다음에 켤 때 다시 한다`() {
        val all = fill()
        keepAs(KEPT)
        val failures = listOf<Pair<String, (Run) -> Unit>>(
            "복사" to { check(app.noBackupFilesDir.setWritable(false)) },
            "기록" to { app.breakSettingsWrites() },
            "저장" to { it.sql.execSQL("CREATE TRIGGER broken BEFORE INSERT ON entries WHEN NEW.uid = '${uid(150)}' BEGIN SELECT RAISE(ABORT, 'full'); END") },
        )
        // 횟수가 차서 그만두는 것과 헷갈리지 않는지도 본다.
        repeat(2) {
            for ((kind, breakIt) in failures) open {
                contents()
                val before = saved(this)
                breakIt(this)
                salvageNow()
                assertEquals(kind, DamageNotice.NotNow, salvage.notice.value)
                app.repairSettingsWrites()
                app.noBackupFilesDir.setWritable(true)
                sql.execSQL("DROP TRIGGER IF EXISTS broken")
                assertEquals(kind, before, saved(this))
                write("$kind $it")
                assertTrue(kind, "$kind $it" in contents())
                assertFalse(kind, copies.exists())
                salvage.dismiss(DamageNotice.NotNow)
                // 읽지 못했다고 바꿔 말하지 않는다.
                waitUntil { salvage.notice.value != DamageNotice.NotNow }
                assertNull(kind, salvage.notice.value)
            }
        }
        assertEquals(all.size, salvage()!!.let { it.entries + it.trashed })
        assertEquals(all.size + 6, saved().size)
    }

    @Test
    fun `손상이 아닌 오류로 읽지 못하면 읽을 수 없는 일기로 굳히지 않고 다음에 다시 한다`() {
        val all = fill()
        keepAs(KEPT)
        repeat(5) {
            var times = 0
            open(onStep = { if (it == SalvageStep.READING && ++times == 50) throw SQLiteDiskIOException() }) {
                salvageNow()
                assertEquals(DamageNotice.NotNow, salvage.notice.value)
            }
            assertEquals(emptyList<Saved>(), saved())
        }
        assertEquals(false, salvage()?.isMissing)
        assertSaved(all.map { it.salvaged() })
    }

    @Test
    fun `시작했다는 기록만 세 번 남으면 더 읽지 않고 업데이트하면 다시 한다`() {
        val all = fill()
        keepAs(KEPT, unread = false)
        repeat(3) {
            var isReading = false
            open(onStep = { if (it == SalvageStep.READING) { isReading = true; awaitCancellation() } }) {
                salvage.start()
                waitUntil { isReading }
            }
        }
        open(onStep = { error("읽었다") }) {
            assertEquals(SalvageResult(isMissing = true), salvageNow())
            guard.markRead()
            write("새 일기")
        }
        open(onStep = { error("읽었다") }) { assertNull("확인한 뒤에는 다시 알리지 않는다", salvageNow()) }
        assertFalse(copies.exists())
        open(version = 2) { assertEquals(all.size, salvageNow()!!.let { it.entries + it.trashed }) }
        assertEquals(all.size + 1, saved().size)
    }

    @Test
    fun `시작한다고 기록하지 못하면 읽지 않는다`() {
        fill()
        keepAs(KEPT)
        open(onStep = { check(it != SalvageStep.READING) }) {
            contents()
            app.breakSettingsWrites()
            salvageNow()
            assertEquals(DamageNotice.NotNow, salvage.notice.value)
        }
        assertEquals(emptyList<Saved>(), saved())
    }

    @Test
    fun `이미 확인한 여러 파일에서도 모두 꺼내 더해 알리고 새로 들어온 것이 없으면 알리지 않는다`() {
        insert((1..3).map { Saved(uid(it), "2026-11-0$it", "일기 $it", 1, 2) })
        keepAs(OLD, unread = false)
        insert((3..5).map { Saved(uid(it), "2026-11-0$it", "일기 $it", 1, 2, 4.takeIf { _ -> it == 5 }) })
        keepAs(KEPT, unread = false)
        insert(listOf(Saved(uid(1), "2026-11-01", "일기 1", 1, 2)))
        assertEquals("두 파일에 있는 일기도 하나로 센다", SalvageResult(entries = 4, trashed = 1, known = 1), salvage())
        assertEquals((1..5).map(::uid), saved().map { it.uid }.sorted())

        for (bytes in listOf(File(folder, OLD).readBytes(), "쓰레기".toByteArray())) {
            open { guard.markRead() }
            File(folder, "damaged-20270102-00000${bytes.size % 10}").writeBytes(bytes)
            open { assertNull(salvageNow()); assertFalse(guard.moved.value) }
        }
        assertEquals(4, record.all.keys.count { it.startsWith("salvaged.") })
    }

    @Test
    fun `꺼낸 안내를 확인하기 전에 새 파일까지 망가지면 지금 있는 일기만 센다`() {
        insert((1..3).map { Saved(uid(it), "2026-11-0$it", "일기 $it", 1, 2) })
        keepAs(KEPT)
        assertEquals(SalvageResult(entries = 3), salvage())
        file.breakPage(1)
        assertEquals(SalvageResult(entries = 3, isMissing = true), openDamaged())
    }

    @Test
    fun `망가진 파일이 없으면 복사도 검사도 기록도 하지 않는다`() {
        repeat(3) { n ->
            open(inspect = { error("검사했다") }, onStep = { error("꺼내기 시작했다") }) {
                assertNull(salvageNow())
                assertFalse(salvage.isWorking)
                val uid = write("일기 $n")
                assertTrue(await { store.moveToTrash(uid) && store.deleteForever(uid) })
                await { store.ageTrash() }
                write("남길 일기 $n")
            }
        }
        assertEquals(3, saved().size)
        assertFalse(copies.exists())
        assertFalse("기록 파일도 만들지 않는다", File(app.dataDir, "shared_prefs/${DamageGuard.RECORD_NAME}.xml").exists())
    }

    @Test
    fun `쓰는 중에 새 파일의 손상이 드러나면 합치지 않고 다음에 두 파일을 모두 꺼낸다`() {
        insert((1..3).map { Saved(uid(600 + it), "2026-11-0$it", "옛 일기 $it", 1, 2) })
        keepAs(OLD)
        fill(count = 200)
        open(onStep = { if (it == SalvageStep.READING) guard.report() }) {
            salvageNow()
            assertEquals(DamageNotice.NotNow, salvage.notice.value)
        }
        file.breakPage(file.pagesOf("index_entries_uid").first().number)
        assertEquals(203, openDamaged()!!.let { it.entries + it.trashed })
        assertEquals(203, saved().size)
    }

    @Test
    fun `시간이 다 되면 거기까지 읽은 것을 넣고 더 있을 수 있다고 알린다`() {
        fill()
        keepAs(KEPT)
        var now = 0L
        open(nanoTime = { now.also { now += Salvage.MAX_NANOS / 100 } }) {
            val result = salvageNow()!!
            assertTrue("$result", result.entries + result.trashed in 50..100)
            assertTrue(result.isMissing)
        }
        open(onStep = { error("다시 읽었다") }) { salvageNow() }
    }

    @Test
    fun `꺼내는 동안 시작한 백업은 꺼낸 일기를 모두 담는다`() {
        val all = fill()
        keepAs(KEPT)
        val gate = CompletableDeferred<Unit>()
        val files = TestBackupFiles()
        val to = Uri.parse("content://files/1")
        open(onStep = { if (it == SalvageStep.MERGED) gate.await() }) {
            write("그 사이에 쓴 일기")
            salvage.start()
            val backup = Backup(store, Settings(app), files, app.copies, app.time, store.scope, awaitSalvage = salvage::await)
            backup.backUp(to)
            waitUntil { saved(this).size > all.size }
            assertEquals(BackupState.Working(restoring = false), backup.state.value)
            assertEquals(emptySet<Uri>(), files.contents.keys)
            gate.complete(Unit)
            val done = await { backup.state.first { it !is BackupState.Working } } as BackupState.BackedUp
            assertEquals(all.size + 1, done.count.entries + done.count.trashed)
        }
        val inFile = mutableListOf<String>()
        readBackup(files.contents.getValue(to).inputStream()) { inFile += it.uid }
        assertTrue(inFile.containsAll(all.map { it.uid }))
    }

    @Test
    fun `일기 5천 개와 긴 일기 50개를 꺼내도 메인 스레드가 멈추지 않는다`() {
        insert((1..5_050).map { n ->
            val text = if (n <= 50) "$n" + "가나다라마바사아자\n".repeat(9_990) else "$n 번째 일기\n" + "오늘은 맑았다. ".repeat(30)
            Saved(uid(n), "${LocalDate.of(2010, 1, 1).plusDays(n / 2L)}", text, 1, 2)
        })
        keepAs(KEPT)
        open {
            await { store.saveLeftovers(emptySet()) }
            val began = System.nanoTime()
            var longest = 0L
            val job = salvage.start()
            while (!job.isCompleted) {
                check(System.nanoTime() - began < 60_000_000_000) { "60초 안에 끝나지 않았다" }
                val from = System.nanoTime()
                shadowOf(Looper.getMainLooper()).idle()
                longest = maxOf(longest, System.nanoTime() - from)
                Thread.sleep(1)
            }
            println("꺼내기: ${(System.nanoTime() - began) / 1_000_000}ms, 메인 스레드 최대 ${longest / 1_000_000}ms")
            assertTrue("${longest / 1_000_000}ms", longest < 500_000_000)
            assertEquals(DamageNotice.Done(SalvageResult(entries = 5_050)), salvage.notice.value)
        }
    }

    @Test
    fun `로그에 일기와 파일 이름을 남기지 않는다`() {
        ShadowLog.clear()
        insert((1..3).map { Saved(uid(it), "2001-02-03", "비밀 일기", 1, 2) })
        keepAs(KEPT)
        open(onStep = { throw IOException("$KEPT 비밀") }) { salvageNow() }
        open { sql.execSQL("CREATE TRIGGER broken BEFORE INSERT ON entries BEGIN SELECT RAISE(ABORT, 'full'); END"); salvageNow(); sql.execSQL("DROP TRIGGER broken") }
        salvage()
        val logs = ShadowLog.getLogsForTag("Diary").map { "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertTrue("${logs.size}", logs.size >= 2)
        for (log in logs) assertFalse(log, "비밀" in log || "20270115" in log || "2001" in log || uid(1) in log)
    }

    // 도구

    private class Run(val live: AppRun, val salvage: Salvage) {
        val store get() = live.store
        val guard get() = live.guard
        val sql get() = live.db.openHelper.writableDatabase
    }

    private val AppRun.sql get() = db.openHelper.writableDatabase

    private fun <T> open(
        version: Long = 1,
        batch: Int = 8 * 1024 * 1024,
        nanoTime: () -> Long = System::nanoTime,
        inspect: ((File) -> Boolean?)? = null,
        onStep: suspend Run.(SalvageStep) -> Unit = {},
        test: Run.() -> T,
    ): T {
        val guard = if (inspect == null) DamageGuard(app, app.time, version = { version }) else DamageGuard(app, app.time, inspect) { version }
        val appRun = AppRun(app, app.time, guard)
        lateinit var run: Run
        run = Run(appRun, Salvage(app, appRun.store, guard, app.time, { run.onStep(it) }, nanoTime, batch))
        try {
            return run.test()
        } finally {
            appRun.stop()
        }
    }

    /** 앱을 켤 때처럼 남은 글을 저장하고 꺼낸다. 안내할 결과를 돌려준다. 사본이 남지 않고 원본이 그대로인지도 본다. */
    private fun Run.salvageNow(): SalvageResult? {
        await { store.saveLeftovers(emptySet()) }
        val before = kept()
        await { salvage.start().join() }
        assertKept(before)
        if (app.noBackupFilesDir.canWrite()) assertFalse("사본이 남았다", copies.exists())
        return (salvage.notice.value as? DamageNotice.Done)?.result
    }

    private fun salvage(): SalvageResult? = open { salvageNow() }

    /** 망가진 `diary.db`로 켠다. 손상이 드러났던 것으로 표시해 반드시 검사하고 옮기게 한다. */
    private fun openDamaged(): SalvageResult? {
        DamageGuard(app, app.time).report()
        val bytes = file.readBytes()
        val before = kept().keys
        val result = salvage()
        val moved = kept().filterKeys { it !in before && PARTS.none { part -> part != "" && it.endsWith(part) } }
        assertEquals("옮기지 않았다", 1, moved.size)
        assertArrayEquals("원본이 달라졌다", bytes, moved.values.single())
        return result
    }

    private fun kept(): Map<String, ByteArray> = folder.listFiles().orEmpty().filter { it.name.startsWith("damaged-") }.associate { it.name to it.readBytes() }

    private fun assertKept(before: Map<String, ByteArray>) {
        val after = kept()
        assertEquals(before.keys, after.keys)
        for ((name, bytes) in before) assertArrayEquals(name, bytes, after[name])
    }

    /** 지금의 파일을 옮겨 둔 파일로 만든다. [unread]가 거짓이면 1.0에서 안내를 이미 확인했다. */
    private fun keepAs(name: String, unread: Boolean = true) {
        for (part in PARTS) File(file.path + part).let { if (it.exists()) check(it.renameTo(File(folder, name + part))) }
        check(record.edit().apply { if (unread) putBoolean("unread", true) else remove("unread") }.commit())
    }

    /** 폴더와 기록을 비우고 [main]만 둔다. */
    private fun startOver(main: ByteArray?) {
        folder.listFiles().orEmpty().forEach { check(it.delete()) }
        check(record.edit().clear().commit())
        folder.mkdirs()
        if (main != null) file.writeBytes(main)
    }

    /** 옮겨 둔 파일은 두고 새 파일과 기록만 처음으로 돌린다. */
    private fun restart(main: ByteArray?) {
        folder.listFiles().orEmpty().filter { it.name.startsWith("diary.db") }.forEach { check(it.delete()) }
        check(record.edit().clear().putBoolean("unread", true).commit())
        if (main != null) file.writeBytes(main)
    }

    private fun fill(more: List<Saved> = emptyList(), count: Int = 250, then: (SupportSQLiteDatabase) -> Unit = {}): List<Saved> {
        val all = (1..count).map { n ->
            val text = "$n 번째 일기\n\n  \"따옴표\" \\ 😀 가나다 ".repeat(n % 5 * 4 + 1)
            Saved(uid(n), "${LocalDate.of(2026, 1, 1).plusDays(n * 7L % 360)}", text, n * 1_000L, n * 2_000L, (n % 30 + 1).takeIf { n % 10 == 0 }, n % 3 == 0)
        } + more
        insert(all, then)
        return all
    }

    private fun insert(all: List<Saved>, then: (SupportSQLiteDatabase) -> Unit = {}) {
        val run = AppRun(app, app.time)
        insertInto(run.sql, all)
        then(run.sql)
        run.stop()
    }

    private fun insertInto(db: SupportSQLiteDatabase, all: List<Saved>) {
        db.beginTransaction()
        for (entry in all) with(entry) {
            db.execSQL("INSERT INTO entries VALUES (NULL, ?, ?, ?, ?, ?, ?, ?)", arrayOf<Any?>(uid, date, content, createdAt, updatedAt, trashDaysLeft, if (backedUp) 1 else 0))
        }
        db.setTransactionSuccessful()
        db.endTransaction()
    }

    /** -wal을 빼고 본체에 있는 표의 페이지. */
    private fun pagesInMain() = File(app.cacheDir, "main.db").let {
        it.writeBytes(file.readBytes())
        it.pagesOf("entries")
    }

    private fun Saved.salvaged() = copy(trashDaysLeft = trashDaysLeft?.let { TRASH_DAYS }, backedUp = false)

    private fun saved(): List<Saved> = AppRun(app, app.time).let { run -> read(run).also { run.stop() } }

    private fun saved(run: Run) = read(run.live)

    private fun read(run: AppRun): List<Saved> =
        run.sql.query("SELECT uid, date, content, createdAt, updatedAt, trashDaysLeft, backedUp FROM entries ORDER BY id").use {
            buildList {
                while (it.moveToNext()) {
                    add(Saved(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), if (it.isNull(5)) null else it.getInt(5), it.getInt(6) == 1))
                }
            }
        }

    private fun assertSaved(expected: List<Saved>, message: String = "") {
        val actual = saved()
        assertEquals("$message: 개수", expected.size, actual.size)
        assertEquals(message, expected.sortedBy { it.uid }, actual.sortedBy { it.uid })
    }

    private fun Run.write(text: String): String = await {
        val writing = store.startNew(day) {}
        writing.edit(text)
        check(writing.save() == SaveResult.SAVED)
        writing.uid
    }

    private fun Run.contents() = await { store.watchDate(day).first() }.map { it.content }

    private fun waitUntil(condition: () -> Boolean) = await {
        while (!condition()) yield().also { Thread.sleep(1) }
    }

    /** 망가진 파일의 [id]번 행이 온전하지 않을 때 받는 번호. */
    private fun made(id: Int) = UUID.nameUUIDFromBytes("$KEPT:$id".toByteArray()).toString()

    private fun uid(number: Int) = "00000000-0000-4000-8000-%012d".format(number)

    private fun millis(seoulTime: String): Long = LocalDateTime.parse(seoulTime).atZone(SEOUL).toInstant().let(Instant::toEpochMilli)
}
