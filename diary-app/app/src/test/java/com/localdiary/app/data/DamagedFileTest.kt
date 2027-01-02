package com.localdiary.app.data

import android.content.Context
import android.database.sqlite.SQLiteAccessPermException
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.localdiary.app.AppRun
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.await
import com.localdiary.app.breakSettingsWrites
import com.localdiary.app.damagePageOf
import com.localdiary.app.damagePageFullOf
import com.localdiary.app.damagedNames
import com.localdiary.app.databaseFiles
import com.localdiary.app.diaryFile
import com.localdiary.app.dieAfter
import com.localdiary.app.passTime
import com.localdiary.app.repairSettingsWrites
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

private const val FIRST = "damaged-20270115-090000"

/** 손상된 일기 파일 보호(F11). 화면은 거치지 않는다. 가장 낮은 지원 버전과 시험할 수 있는 가장 높은 버전에서 돌린다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class, sdk = [26, 35])
class DamagedFileTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val file = app.diaryFile
    private val folder = file.parentFile!!
    private val day = LocalDate.of(2027, 1, 15)
    private val record get() = app.getSharedPreferences(DamageGuard.RECORD_NAME, Context.MODE_PRIVATE)

    @After
    fun makeWritable() {
        app.repairSettingsWrites()
        folder.setWritable(true)
    }

    // 여는 중에 드러나는 손상

    @Test
    fun `열 수 없게 손상된 파일은 내용 그대로 옮기고 새 파일로 일기를 쓸 수 있다`() {
        val kinds = mapOf<String, (ByteArray) -> ByteArray>(
            "전부 쓰레기" to { ByteArray(8_192) { 'x'.code.toByte() } },
            "전부 0" to { ByteArray(8_192) },
            "아주 짧은 쓰레기" to { "쓰레기".toByteArray() },
            "머리글만 깨짐" to { it.copyOf().also { bytes -> bytes.fill(7, 0, 16) } },
            "뒷부분이 잘림" to { it.copyOf(it.size / 2) },
        )
        for ((kind, damage) in kinds) {
            run { write("옛 일기 $kind") }
            val damaged = damage(file.readBytes())
            file.writeBytes(damaged)
            val before = app.damagedNames()
            app.clock.advance(Duration.ofMinutes(1))

            run {
                assertEquals(kind, emptyList<String>(), contents())
                assertTrue(kind, guard.moved.value)
                assertFalse(kind, guard.found.value)
                write("새 일기")
                assertEquals(kind, listOf("새 일기"), contents())
            }
            val kept = (app.damagedNames() - before.toSet()).single { !it.endsWith("-wal") && !it.endsWith("-shm") }
            assertArrayEquals(kind, damaged, File(folder, kept).readBytes())
            run { assertEquals("$kind: 다음에 켜도 그대로다", listOf("새 일기"), contents()) }
            assertEquals(kind, kept, app.damagedNames().last { !it.endsWith("-wal") && !it.endsWith("-shm") })
        }
    }

    @Test
    fun `Room이 여는 중에 읽는 표가 손상되어도 옮기고 연다`() {
        run { write("옛 일기") }
        app.damagePageOf("room_master_table")
        val damaged = file.readBytes()
        run {
            assertEquals(emptyList<String>(), contents())
            assertFalse(guard.found.value)
        }
        assertArrayEquals(damaged, File(folder, FIRST).readBytes())
    }

    @Test
    fun `합쳐지지 않은 -wal도 내용 그대로 함께 옮기고 새 파일에 붙지 않는다`() {
        // 한 번 닫아 본체에 합친 뒤에 쓴다. 처음부터 -wal에만 있으면 본체가 깨져도 SQLite가 모두 되살린다.
        run { write("옛 일기") }
        val old = AppRun(app, app.time)
        app.dieAfter(old) { old.write("-wal에만 있는 일기") }
        file.writeBytes(ByteArray(file.length().toInt()) { 'x'.code.toByte() })
        val before = app.databaseFiles()
        assertTrue("${before.keys}", "diary.db-wal" in before)

        run { assertEquals(emptyList<String>(), contents()) }
        val after = app.databaseFiles()
        for (part in listOf("", "-wal")) assertArrayEquals(part, before["diary.db$part"], after[FIRST + part])
        run { write("새 일기") }
        run { assertEquals(listOf("새 일기"), contents()) }
    }

    @Test
    fun `본체가 깨져도 -wal에서 모두 되살아나면 옮기지 않는다`() {
        val old = AppRun(app, app.time)
        app.dieAfter(old) { old.write("옛 일기") }
        file.writeBytes(ByteArray(file.length().toInt()) { 'x'.code.toByte() })
        run { assertEquals(listOf("옛 일기"), contents()) }
        run { assertEquals(listOf("옛 일기"), contents()) }
        assertEquals(emptyList<String>(), app.damagedNames())
    }

    @Test
    fun `두 번 손상되어도 같은 시각이어도 먼저 보관한 파일을 덮어쓰지 않는다`() {
        val damaged = (1..3).map { n -> ByteArray(5_000) { n.toByte() } }
        for (bytes in damaged) {
            run { write("일기") }
            file.writeBytes(bytes)
            run { assertEquals(emptyList<String>(), contents()) }
        }
        assertEquals(listOf(FIRST, "$FIRST-2", "$FIRST-3"), app.damagedNames())
        for ((i, name) in app.damagedNames().withIndex()) assertArrayEquals(damaged[i], File(folder, name).readBytes())
    }

    @Test
    fun `-wal만 같은 이름으로 남아 있어도 그 이름을 쓰지 않는다`() {
        run { write("일기") }
        File(folder, "$FIRST-wal").writeText("먼저 보관한 것")
        file.writeText("쓰레기")
        run { contents() }
        assertEquals("먼저 보관한 것", File(folder, "$FIRST-wal").readText())
        assertEquals("쓰레기", File(folder, "$FIRST-2").readText())
    }

    // 손상이 아닌 것

    @Test
    fun `정상인 파일은 옮기지 않고 안내도 없다`() {
        repeat(3) { n ->
            run {
                assertEquals(n, contents().size)
                write("일기 $n")
                assertFalse(guard.moved.value)
            }
        }
        // 도중에 꺼져 -wal이 남은 파일도 정상이다.
        val last = AppRun(app, app.time)
        app.dieAfter(last) { last.write("꺼지기 직전") }
        run { assertEquals(4, contents().size) }
        assertEquals(emptyList<String>(), app.damagedNames())
        assertEquals(emptySet<String>(), record.all.keys)
    }

    @Test
    fun `앱보다 높은 버전의 파일은 그대로 두고 오류를 낸다`() {
        run { write("일기") }
        execRaw("PRAGMA user_version = 2")
        refusesAndKeeps()
        execRaw("PRAGMA user_version = 1")
        run { assertEquals(listOf("일기"), contents()) }
    }

    @Test
    fun `표의 구조가 다른 파일은 그대로 두고 오류를 낸다`() {
        run { write("일기") }
        execRaw("UPDATE room_master_table SET identity_hash = 'x'")
        refusesAndKeeps()
    }

    @Test
    fun `읽을 권한이 없는 파일은 그대로 두고 오류를 내며 되면 이어서 쓴다`() {
        run { write("일기") }
        val before = file.readBytes()
        val run = AppRun(app, app.time)
        check(file.setReadable(false) && file.setWritable(false))
        assertNotNull(run.failure())
        check(file.setReadable(true) && file.setWritable(true))
        assertArrayEquals(before, file.readBytes())
        assertEquals("같은 앱에서 다시 읽힌다", listOf("일기"), run.contents())
        run.stop()
        assertEquals(emptyList<String>(), app.damagedNames())
    }

    @Test
    fun `여는 중에 난 다른 오류로는 옮기지 않고 손상이라고 해도 검사에서 멀쩡하면 옮기지 않는다`() {
        run { write("일기") }
        val errors = listOf(
            SQLiteFullException(), SQLiteDiskIOException(), SQLiteDatabaseLockedException(), SQLiteCantOpenDatabaseException(),
            SQLiteAccessPermException(), SQLiteReadOnlyDatabaseException(), SQLiteException("마이그레이션 실패"),
            IllegalStateException(), SQLiteDatabaseCorruptException(),
        )
        for (error in errors) for (upgrading in listOf(false, true)) {
            val before = file.readBytes()
            val guard = DamageGuard(app, app.time)
            val callback = object : SupportSQLiteOpenHelper.Callback(if (upgrading) 2 else 1) {
                override fun onCreate(db: SupportSQLiteDatabase) = error("있던 파일을 열어야 한다")
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = throw error
                override fun onOpen(db: SupportSQLiteDatabase) = throw error
            }
            val helper = KeepDamagedFileFactory(guard).create(
                SupportSQLiteOpenHelper.Configuration.builder(app).name(DiaryDatabase.FILE_NAME).callback(callback).build(),
            )
            helper.setWriteAheadLoggingEnabled(true)
            val thrown = runCatching { helper.writableDatabase }.exceptionOrNull()
            helper.close()
            assertEquals(error.javaClass, thrown?.javaClass)
            assertArrayEquals("$error", before, file.readBytes())
            assertEquals("$error", emptyList<String>(), app.damagedNames())
        }
        run { assertEquals(listOf("일기"), contents()) }
    }

    @Test
    fun `손상된 것 같다는 표시가 있어도 검사해서 멀쩡하면 옮기지 않고 표시를 지운다`() {
        run { write("일기") }
        DamageGuard(app, app.time).report()
        run {
            assertEquals(listOf("일기"), contents())
            assertFalse(guard.moved.value)
        }
        assertEquals(emptyList<String>(), app.damagedNames())
        assertEquals(emptySet<String>(), record.all.keys)
    }

    // 도중에 꺼지거나 실패

    @Test
    fun `옮기는 어느 시점에 꺼져도 다음에 켤 때 이어서 옮기고 내용이 모두 남는다`() {
        val parts = listOf("-wal", "-shm", "-journal", "")
        for (moved in 0..parts.size) {
            for (created in if (moved == parts.size) listOf(false, true) else listOf(false)) {
                val name = "damaged-2027-$moved-$created"
                val bytes = parts.associateWith { "$moved$it 내용".repeat(300).toByteArray() }
                folder.listFiles()!!.filter { it.name.startsWith("diary.db") }.forEach { check(it.delete()) }
                for ((i, part) in parts.withIndex()) {
                    File(folder, (if (i < moved) name else "diary.db") + part).writeBytes(bytes.getValue(part))
                }
                if (created) run { write("옮긴 뒤에 쓴 일기") }
                check(record.edit().putString("moving_to", name).putBoolean("unread", true).commit())

                run {
                    assertEquals(if (created) listOf("옮긴 뒤에 쓴 일기") else emptyList(), contents())
                    assertTrue("$moved", guard.moved.value)
                    write("새 일기")
                }
                for (part in parts) assertArrayEquals("$moved$part", bytes[part], File(folder, name + part).readBytes())
                assertFalse("moving_to" in record)
                run { assertTrue("새 일기" in contents()) }
            }
        }
    }

    @Test
    fun `본체 없이 -wal만 남았으면 지우지 않고 옮긴다`() {
        for (empty in listOf(false, true)) {
            val old = AppRun(app, app.time)
            app.dieAfter(old) { old.write("합쳐지지 않은 일기") }
            val wal = File(file.path + "-wal").readBytes()
            check(file.delete())
            if (empty) check(file.createNewFile())
            run {
                assertEquals(emptyList<String>(), contents())
                assertTrue(guard.moved.value)
            }
            assertArrayEquals(wal, File(folder, (if (empty) "$FIRST-2" else FIRST) + "-wal").readBytes())
        }
    }

    @Test
    fun `이름을 바꾸지 못하면 빈 일기장을 열지 않고 되면 옮긴다`() {
        run { write("일기") }
        file.writeText("쓰레기")
        val run = AppRun(app, app.time)
        check(folder.setWritable(false))
        assertNotNull(run.failure())
        assertEquals("쓰레기", file.readText())
        assertFalse("옮기지 않았는데 보관했다고 하지 않는다", run.guard.moved.value)
        check(folder.setWritable(true))
        assertEquals(emptyList<String>(), run.contents())
        assertTrue(run.guard.moved.value)
        run.stop()
        assertEquals("쓰레기", File(folder, FIRST).readText())
    }

    @Test
    fun `옮긴다고 기록하지 못하면 옮기지 않는다`() {
        run { write("일기") }
        file.writeText("쓰레기")
        val run = AppRun(app, app.time)
        app.breakSettingsWrites()
        repeat(2) { assertNotNull(run.failure()) }
        assertEquals("쓰레기", file.readText())
        assertEquals(emptyList<String>(), app.damagedNames())
        assertFalse(run.guard.moved.value)
        app.repairSettingsWrites()
        assertEquals(emptyList<String>(), run.contents())
        run.stop()
        assertEquals(listOf(FIRST), app.damagedNames())
    }

    @Test
    fun `안내는 확인할 때까지 켤 때마다 남는다`() {
        run { write("일기") }
        file.writeText("쓰레기")
        repeat(3) { run { contents(); assertTrue(guard.moved.value) } }
        run { contents(); guard.markRead(); assertFalse(guard.moved.value) }
        run { contents(); assertFalse(guard.moved.value) }
    }

    // 쓰는 중에 드러나는 손상

    @Test
    fun `조회하다 드러난 손상은 표시만 하고 다음에 켤 때 옮긴다`() {
        run { write("옛 일기") }
        app.damagePageOf("entries")
        val damaged = file.readBytes()
        run {
            assertNotNull("빈 목록을 돌려주면 안 된다", failure())
            assertTrue(guard.found.value)
            assertFalse(guard.moved.value)
            assertEquals(emptyList<String>(), app.damagedNames())
        }
        assertArrayEquals(damaged, file.readBytes())
        run {
            assertEquals(emptyList<String>(), contents())
            assertTrue(guard.moved.value)
            assertFalse(guard.found.value)
        }
        assertArrayEquals(damaged, File(folder, FIRST).readBytes())
    }

    @Test
    fun `쓰는 중에 드러나면 쓰던 글과 임시 글을 보관했다가 새 파일의 일기로 만든다`() {
        run {
            write("옛 일기")
            check(await { store.putDraft("left", day, "전에 저장하지 못한 글") })
        }
        app.damagePageOf("entries")
        val typed = "쓰던 글 😀\n\n\"따옴표\" \\ \u0001\u2028 끝".repeat(200)
        run {
            val writing = store.startNew(day) {}
            writing.edit(typed)
            assertEquals(SaveResult.FAILED, await { writing.save() })
            assertTrue(guard.found.value)
            assertTrue(guard.textsSafe)
            await { store.inOrder {}.await() }
            // 저장에 실패한 뒤에 더 쓴 글도 보관한다.
            writing.edit("$typed 더")
            passTime(Writing.DRAFT_IDLE_MILLIS)
            await { store.inOrder {}.await() }
            assertEquals(listOf("$typed 더"), guard.rescued().map { it.content })
        }
        run {
            val result = await { store.saveLeftovers(emptySet()) }
            assertTrue(result.savedAny)
            assertFalse(result.failedAny)
            assertEquals(setOf("전에 저장하지 못한 글", "$typed 더"), contents().toSet())
            assertEquals(emptyList<Draft>(), guard.rescued())
            assertTrue(guard.moved.value)
        }
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals("두 번 저장되지 않는다", 2, contents().size)
        }
    }

    @Test
    fun `여는 중에 드러나도 읽을 수 있는 임시 글은 새 파일로 가져온다`() {
        run {
            write("옛 일기")
            check(await { store.putDraft("left", day, "쓰다 만 글") })
        }
        app.damagePageOf("room_master_table")
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals(listOf("쓰다 만 글"), contents())
        }
    }

    @Test
    fun `손상이 드러난 뒤에는 저장했다고도 복구했다고도 하지 않는다`() {
        val uid = run { write("옛 일기") }
        app.damagePageOf("drafts")
        run {
            assertTrue(await { store.saveLeftovers(emptySet()) }.failedAny)
            assertTrue(guard.found.value)
            val before = entriesOf()
            assertFalse(await { store.moveToTrash(uid) })
            assertFalse(await { store.deleteForever(uid) })
            assertEquals(RestoreResult.FAILED, await { store.restore(uid) })
            assertNull(await { store.merge(listOf(BackupEntry(UUID.randomUUID().toString(), day, "복구한 글", 1, 1, false))) })
            val fresh = store.startNew(day) {}
            fresh.edit("새 글")
            assertEquals(SaveResult.FAILED, await { fresh.save() })
            assertEquals(before, entriesOf())
        }
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals(listOf("새 글"), contents())
        }
    }

    @Test
    fun `저장하는 도중에 손상이 드러나도 저장했다고 하지 않고 글을 보관한다`() {
        lateinit var run: AppRun
        var damaged = false
        // 저장하는 트랜잭션 안에서 시각을 물을 때 다른 조회가 손상을 발견한다.
        val clock = object : Clock() {
            override fun instant(): Instant = app.clock.instant().also { if (damaged) run.guard.report() }
            override fun getZone(): ZoneId = error("쓰지 않는다")
            override fun withZone(zone: ZoneId): Clock = error("쓰지 않는다")
        }
        run = AppRun(app, DiaryTime(clock) { app.zone })
        run.contents()
        val writing = run.store.startNew(day) {}
        writing.edit("저장하던 글")
        damaged = true
        assertEquals(SaveResult.FAILED, await { writing.save() })
        assertEquals(listOf("저장하던 글"), run.guard.rescued().map { it.content })
        damaged = false
        run.stop()
        repeat(2) {
            run {
                await { store.saveLeftovers(emptySet()) }
                assertEquals("이미 저장된 글이어도 하나다", listOf("저장하던 글"), contents())
            }
        }
    }

    @Test
    fun `손상이 드러난 뒤 버린 글은 되살아나지 않고 고치지 않은 글은 그냥 닫힌다`() {
        run { write("옛 일기") }
        app.damagePageOf("entries")
        run {
            val thrown = store.startNew(day) {}
            val blank = store.startNew(day) {}
            thrown.edit("버릴 글")
            blank.edit("지울 글")
            failure()
            await { store.inOrder {}.await() }
            assertEquals(2, guard.rescued().size)
            assertTrue(await { thrown.discard() })
            blank.edit(" ")
            assertEquals(SaveResult.UNCHANGED, await { blank.save() })
            assertEquals(emptySet<String>(), store.openUids)
        }
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals(emptyList<String>(), contents())
        }
    }

    @Test
    fun `보관한 글은 쓰기 화면이 이어 쓸 수 있다`() {
        run { write("옛 일기") }
        app.damagePageOf("entries")
        run {
            val writing = store.startNew(day) {}
            writing.edit("넘길 글")
            failure()
            assertTrue(await { writing.handOver() })
            val next = await { store.startWriting(writing.uid, day) {} }
            assertEquals("넘길 글", next?.text)
        }
    }

    @Test
    fun `따로 보관하지도 못하면 보관했다고 하지 않는다`() {
        run { write("옛 일기") }
        app.damagePageOf("entries")
        run {
            failure()
            await { store.inOrder {}.await() }
            app.breakSettingsWrites()
            var told = 0
            val writing = store.startNew(day) { told++ }
            writing.edit("보관하지 못한 글")
            writing.saveDraftNow()
            await { store.inOrder {}.await() }
            assertFalse(guard.textsSafe)
            assertEquals(1, told)
            assertEquals("보관하지 못한 글", writing.text)
            app.repairSettingsWrites()
            passTime(Writing.DRAFT_RETRY_MILLIS)
            await { store.inOrder {}.await() }
            assertTrue(guard.textsSafe)
            assertEquals(listOf("보관하지 못한 글"), guard.rescued().map { it.content })
        }
    }

    @Test
    fun `정상인 폰에서는 따로 보관하지도 기록하지도 않는다`() {
        run {
            val uid = write("일기")
            val writing = store.startNew(day) {}
            writing.edit("쓰는 중")
            writing.saveDraftNow()
            await { store.inOrder {}.await() }
            // 손상이 아닌 까닭으로 저장하지 못해도 마찬가지다.
            exec("CREATE TRIGGER broken BEFORE INSERT ON entries BEGIN SELECT RAISE(ABORT, 'full'); END")
            assertEquals(SaveResult.FAILED, await { writing.save() })
            exec("DROP TRIGGER broken")
            assertEquals(SaveResult.SAVED, await { writing.save() })
            await { store.moveToTrash(uid); store.restore(uid); store.exportEntries {} }
            assertFalse(guard.found.value)
        }
        run { await { store.saveLeftovers(emptySet()) } }
        assertEquals(emptySet<String>(), record.all.keys)
        assertFalse("기록 파일도 만들지 않는다", File(app.dataDir, "shared_prefs/${DamageGuard.RECORD_NAME}.xml").exists())
    }

    @Test
    fun `파일이 멀쩡했던 것으로 밝혀지면 일기는 그대로이고 그동안 쓴 글도 반영된다`() {
        val edited = run {
            write("그대로인 일기")
            check(await { store.putDraft("left", day, "전에 쓰다 만 글") })
            write("고칠 일기")
        }
        // 폰 시계가 뒤로 가 있어도 나중에 고친 글이 남는다.
        app.clock.advance(Duration.ofDays(-3))
        run {
            contents()
            guard.report()
            val writing = await { store.startWriting(edited, null) {} }!!
            writing.edit("고친 글")
            assertEquals(SaveResult.FAILED, await { writing.save() })
            val fresh = store.startNew(day) {}
            fresh.edit("새 글")
            assertEquals(SaveResult.FAILED, await { fresh.save() })
            val left = await { store.startWriting("left", day) {} }!!
            left.edit("이어 쓴 글")
            assertEquals(SaveResult.FAILED, await { left.save() })
            assertEquals(setOf("고칠 일기", "그대로인 일기"), contents().toSet())
        }
        repeat(2) {
            run {
                await { store.saveLeftovers(emptySet()) }
                assertEquals(setOf("고친 글", "그대로인 일기", "새 글", "이어 쓴 글"), contents().toSet())
                assertEquals("두 번 생기지 않는다", 4, contents().size)
                assertEquals(edited, entriesOf().single { it.content == "고친 글" }.uid)
                assertFalse(guard.moved.value)
            }
        }
        assertEquals(emptyList<String>(), app.damagedNames())
        assertEquals(emptySet<String>(), record.all.keys)
    }

    @Test
    fun `보관한 기록을 지우지 못해도 그 뒤에 고치거나 지운 일기를 되돌리지 않는다`() {
        run { write("일기") }
        for (uid in listOf("r1", "r2")) {
            check(DamageGuard(app, app.time).rescue(Draft(uid, day, "보관한 글 $uid", 1, app.time.now())))
        }
        run {
            contents()
            app.breakSettingsWrites()
            await { store.saveLeftovers(emptySet()) }
            assertEquals(3, contents().size)
            app.repairSettingsWrites()
            assertEquals("기록이 남아 있어야 이 시험이 뜻이 있다", 2, guard.rescued().size)
            val writing = await { store.startWriting("r1", null) {} }!!
            writing.edit("고친 글")
            assertEquals(SaveResult.SAVED, await { writing.save() })
            assertTrue(await { store.moveToTrash("r2") })
        }
        repeat(2) {
            run {
                await { store.saveLeftovers(emptySet()) }
                assertEquals(setOf("일기", "고친 글"), contents().toSet())
                assertEquals(listOf(30), trashDays())
                assertEquals(emptyList<Draft>(), guard.rescued())
            }
        }
    }

    @Test
    fun `보관한 글을 가져오지 못하면 지우지 않고 그 사이에 고친 일기를 나중에 덮어쓰지 않는다`() {
        val uid = run { write("일기") }
        app.clock.advance(Duration.ofMinutes(1))
        val guard = DamageGuard(app, app.time)
        check(guard.rescue(Draft(uid, day, "보관한 글", 1, app.time.now())) && guard.rescue(Draft("new", day, "새 글", 1, 1)))
        app.clock.advance(Duration.ofMinutes(1))
        run {
            contents()
            exec("CREATE TRIGGER broken BEFORE INSERT ON drafts BEGIN SELECT RAISE(ABORT, 'full'); END")
            assertTrue(await { store.saveLeftovers(emptySet()) }.failedAny)
            assertEquals(2, guard.rescued().size)
            exec("DROP TRIGGER broken")
            val writing = await { store.startWriting(uid, null) {} }!!
            writing.edit("더 나중에 고친 글")
            assertEquals(SaveResult.SAVED, await { writing.save() })
        }
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals(setOf("더 나중에 고친 글", "새 글"), contents().toSet())
            assertEquals(emptyList<Draft>(), this.guard.rescued())
        }
    }

    // 보관한 글을 손상된 파일에 넣지 않는다

    @Test
    fun `손상 표시를 남기지 못했어도 보관한 글은 새 파일의 일기가 된다`() {
        writeThenDamageOldEntry()
        run {
            app.breakSettingsWrites()
            assertNotNull(failure())
            assertTrue(guard.found.value)
            app.repairSettingsWrites()
            rescueText()
        }
        assertFalse("표시가 없어야 이 시험이 뜻이 있다", "suspected" in record)
        reopensWithText()
    }

    @Test
    fun `파일을 검사하지 못했으면 보관한 글을 그대로 두고 검사한 뒤에 새 파일의 일기로 만든다`() {
        writeThenDamageOldEntry()
        run { assertNotNull(failure()); rescueText() }
        repeat(2) {
            run(inspect = { null }) {
                assertTrue(await { store.saveLeftovers(emptySet()) }.failedAny)
                assertEquals(listOf("보관한 글"), guard.rescued().map { it.content })
                failure()
            }
        }
        reopensWithText()
    }

    @Test
    fun `멀쩡한 파일을 검사하지 못했을 때도 보관한 글은 나중에 한 번만 들어간다`() {
        run { write("일기") }
        check(DamageGuard(app, app.time).rescue(Draft("r", day, "보관한 글", 1, 1)))
        run(inspect = { null }) {
            assertTrue(await { store.saveLeftovers(emptySet()) }.failedAny)
            assertEquals(listOf("일기"), contents())
            write("그 사이에 쓴 일기")
        }
        repeat(2) {
            run {
                assertFalse(await { store.saveLeftovers(emptySet()) }.failedAny)
                assertEquals(listOf("보관한 글", "일기", "그 사이에 쓴 일기").sorted(), contents().sorted())
                assertEquals(emptyList<Draft>(), guard.rescued())
            }
        }
        assertEquals(emptyList<String>(), app.damagedNames())
    }

    @Test
    fun `지난 이동의 기록이 남았어도 새 파일의 손상 표시를 지우지 않는다`() {
        for (writing in listOf(false, true)) {
            run { write("일기") }
            file.writeText("쓰레기")
            run { contents() }
            val before = app.damagedNames().filter { "-wal" !in it && "-shm" !in it }
            writeThenDamageOldEntry()
            run {
                assertNotNull(failure())
                if (writing) rescueText()
            }
            // 지난 이동을 마쳤다는 기록에 내내 실패했다.
            check(record.edit().putString("moving_to", before.last()).commit())
            assertTrue("suspected" in record)
            run {
                await { store.saveLeftovers(emptySet()) }
                assertEquals(if (writing) listOf("보관한 글") else emptyList(), runCatching { contents() }.getOrNull())
            }
            assertEquals(before.size + 1, app.damagedNames().count { "-wal" !in it && "-shm" !in it })
            run { assertEquals(if (writing) listOf("보관한 글") else emptyList(), contents()) }
        }
    }

    @Test
    fun `정상인 폰에서는 켤 때 파일을 검사하지 않는다`() {
        repeat(3) {
            run(inspect = { error("검사했다") }) {
                await { store.saveLeftovers(emptySet()) }
                check(await { store.putDraft("left", day, "쓰다 만 글 $it") })
            }
        }
    }

    @Test
    fun `손상된 뒤 고친 일기와 가져온 임시 글도 처음 쓴 시간을 지킨다`() {
        for (whileUsing in listOf(true, false)) {
            val (uid, createdAt) = run { write("고칠 일기").let { uid -> uid to entriesOf().single { it.uid == uid }.createdAt } }
            app.clock.advance(Duration.ofDays(5))
            if (whileUsing) {
                run {
                    contents()
                    guard.report()
                    val writing = await { store.startWriting(uid, null) {} }!!
                    writing.edit("고친 글")
                    await { writing.save() }
                }
                file.writeText("쓰레기")
            } else {
                run { check(await { store.putDraft(uid, day, "고친 글") }) }
                app.damagePageOf("room_master_table")
            }
            run {
                await { store.saveLeftovers(emptySet()) }
                val entry = entriesOf().single()
                assertEquals("고친 글", entry.content)
                assertEquals("$whileUsing", createdAt, entry.createdAt)
                assertTrue(entry.updatedAt > createdAt)
                await { store.moveToTrash(uid); store.deleteForever(uid) }
            }
        }
    }

    @Test
    fun `보관한 기록을 지우지 못한 일기를 완전히 삭제하면 되살아나지 않는다`() {
        check(DamageGuard(app, app.time).rescue(Draft("r", day, "보관한 글", 1, 1)))
        run {
            contents()
            app.breakSettingsWrites()
            await { store.saveLeftovers(emptySet()) }
            app.repairSettingsWrites()
            assertEquals(1, guard.rescued().size)
            assertTrue(await { store.moveToTrash("r") && store.deleteForever("r") })
        }
        run {
            await { store.saveLeftovers(emptySet()) }
            assertEquals(emptyList<String>(), contents())
        }
    }

    @Test
    fun `완전히 삭제해도 일기가 남아 있거나 쓰고 있는 글이면 보관한 글을 지우지 않는다`() {
        run {
            val alive = write("산 일기")
            check(guard.rescue(Draft(alive, day, "산 일기의 보관한 글", 1, 1)))
            await { store.deleteForever(alive) }
            val writing = store.startNew(day) {}
            check(guard.rescue(Draft(writing.uid, day, "쓰는 중인 보관한 글", 2, 2)))
            await { store.deleteForever(writing.uid) }
            assertEquals(listOf("산 일기의 보관한 글", "쓰는 중인 보관한 글"), guard.rescued().map { it.content })
        }
    }

    @Test
    fun `글 하나라도 보관하지 못했으면 다른 글을 보관해도 모두 보관했다고 하지 않는다`() {
        val guard = DamageGuard(app, app.time)
        val (first, second) = listOf("a", "b").map { Draft(it, day, it, 1, 1) }
        app.breakSettingsWrites()
        assertFalse(guard.rescue(first))
        app.repairSettingsWrites()
        assertTrue(guard.rescue(second))
        assertFalse(guard.textsSafe)
        assertTrue(guard.rescue(first))
        assertTrue(guard.textsSafe)
        app.breakSettingsWrites()
        assertFalse(guard.rescue(first.copy(content = "더 쓴 글")))
        app.repairSettingsWrites()
        assertTrue("버린 글은 보관할 것이 없다", guard.forget("a"))
        assertTrue(guard.textsSafe)
    }

    private fun writeThenDamageOldEntry() {
        run { repeat(20) { write("Z".repeat(1_500)) } }
        app.damagePageFullOf('Z')
    }

    private fun AppRun.rescueText() {
        val writing = store.startNew(day) {}
        writing.edit("보관한 글")
        assertEquals(SaveResult.FAILED, await { writing.save() })
        assertEquals(listOf("보관한 글"), guard.rescued().map { it.content })
        assertTrue(guard.textsSafe)
    }

    /** 여러 번 다시 켠다. 메인이 하는 것처럼 남은 글을 저장한 뒤 일기를 읽는다. */
    private fun reopensWithText() {
        repeat(3) { n ->
            val read = run { await { store.saveLeftovers(emptySet()) }; runCatching { contents() }.getOrNull() }
            assertEquals("${n + 1}번째", listOf("보관한 글"), read)
        }
        assertEquals(1, app.damagedNames().count { "-wal" !in it && "-shm" !in it })
    }

    // 그 뒤

    @Test
    fun `옮긴 뒤 복구와 휴지통 날짜 세기가 정상이다`() {
        run { write("옛 일기"); await { store.ageTrash() } }
        file.writeText("쓰레기")
        app.clock.advance(Duration.ofDays(3))
        val restored = UUID.randomUUID().toString()
        run {
            // 옮긴 파일에서 일기를 다 꺼내기 전에는 날을 세지 않는다(F14).
            await { store.saveLeftovers(emptySet()); Salvage(app, store, guard, app.time).start().join(); store.ageTrash() }
            val backup = listOf(BackupEntry(restored, day, "복구한 일기", 1, 1, false))
            assertEquals(MergeResult(added = 1), await { store.merge(backup) })
            val uid = write("지울 일기")
            assertTrue(await { store.moveToTrash(uid) })
            assertEquals(listOf(30), trashDays())
            repeat(29) { app.clock.advance(Duration.ofDays(1)); await { store.ageTrash() } }
            assertEquals(listOf(1), trashDays())
            app.clock.advance(Duration.ofDays(1))
            await { store.ageTrash() }
            assertEquals(emptyList<Int>(), trashDays())
            assertEquals(listOf("복구한 일기"), contents())
        }
    }

    private fun <T> run(inspect: ((File) -> Boolean?)? = null, test: AppRun.() -> T): T {
        val run = if (inspect == null) AppRun(app, app.time) else AppRun(app, app.time, DamageGuard(app, app.time, inspect))
        try {
            return run.test()
        } finally {
            run.stop()
        }
    }

    private fun AppRun.write(text: String): String = await {
        val writing = store.startWriting(UUID.randomUUID().toString(), day) {}!!
        writing.edit(text)
        check(writing.save() == SaveResult.SAVED)
        writing.uid
    }

    private fun AppRun.exec(sql: String) = db.openHelper.writableDatabase.execSQL(sql)

    private fun AppRun.entriesOf(): List<Entry> = await { store.watchDate(day).first() }

    private fun AppRun.contents() = entriesOf().map { it.content }

    private fun AppRun.trashDays() = await { store.watchTrash().first() }.map { it.trashDaysLeft }

    private fun AppRun.failure(): Throwable? = runCatching { entriesOf() }.exceptionOrNull()

    private fun refusesAndKeeps() {
        val before = file.readBytes()
        run {
            assertNotNull(failure())
            assertFalse(guard.found.value)
            assertFalse(guard.moved.value)
        }
        assertArrayEquals(before, file.readBytes())
        assertEquals(emptyList<String>(), app.damagedNames())
    }

    private fun execRaw(sql: String) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { it.execSQL(sql) }
}
