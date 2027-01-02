package com.localdiary.app.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.localdiary.app.Row
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.addEntry
import com.localdiary.app.await
import com.localdiary.app.breakEntryWrites
import com.localdiary.app.breakReads
import com.localdiary.app.breakSettingsWrites
import com.localdiary.app.draftTexts
import com.localdiary.app.entryRows
import com.localdiary.app.repairEntryWrites
import com.localdiary.app.repairReads
import com.localdiary.app.repairSettingsWrites
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

private const val A = "aaaaaaaa-0000-4000-8000-000000000001"
private const val B = "bbbbbbbb-0000-4000-8000-000000000002"
private const val C = "cccccccc-0000-4000-8000-000000000003"

private val FAILED = BackupState.BackupFailed(BackupFailure.Unknown)

/** 백업과 복구가 DB와 파일을 바꾸는 방법(R2). 화면은 거치지 않는다. 시계는 2027년 1월 15일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class BackupTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val files get() = app.backupFiles
    private val file = Uri.parse("content://files/secret-name.json")

    @After
    fun makeWritable() = app.repairSettingsWrites()

    // 백업 → 복구

    @Test
    fun `여러 줄과 이모지와 10만 자 일기를 백업하고 빈 DB에 복구하면 모두 같다`() {
        add(A, "첫 줄\n\n  셋째 줄 \"따옴표\" \\역슬래시\\ 😀👨‍👩‍👧\n\n", date = "2027-01-15", createdAt = 5, updatedAt = 9)
        add(B, "가나다라\n".repeat(20_000), date = "1900-01-01", createdAt = -7, updatedAt = 8)
        add(C, "지운 일기 \u0000\u2028", date = "2100-12-31", trashDaysLeft = 3)
        val before = app.entryRows()
        assertEquals(backedUp(EntryCount(2, 1)), backUp())

        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = 3)), restore())
        assertEquals(before.map { it.identity() }.toSet(), app.entryRows().map { it.identity() }.toSet())
        assertEquals("휴지통은 30일부터 다시 센다", 30, row(C).trashDaysLeft)
        assertEquals(listOf(1), app.entryRows().map { it.backedUp }.distinct())
    }

    // 보이지 않는 표시와 짝 없는 서로게이트

    @Test
    fun `보이지 않는 표시만 든 글은 저장되지 않고 뒤의 백업도 막지 않는다`() {
        app.addEntry("2027-01-15", "일기")
        for (text in listOf("\uFEFF", "\uFFFE", "\uFEFF\n", "\uFEFF\uFFFE\uFEFF \n\u3000")) {
            val result = write(text)
            assertEquals(hex(text), backedUp(EntryCount(1, 0)), backUp())
            assertEquals(hex(text), SaveResult.EMPTY, result)
            assertEquals(hex(text), 1, app.entryRows().size)
        }
    }

    @Test
    fun `저장하면 맨 앞의 표시만 떼고 짝 없는 서로게이트는 뒤 글자를 깨뜨리지 않는다`() {
        for ((text, saved) in listOf(
            "\uFEFF글" to "글",
            "\uFEFF\uFEFF글" to "글",
            "\uFFFE글" to "글",
            "글\uFEFF 끝\uFEFF" to "글\uFEFF 끝\uFEFF",
            "앞\uD83D뒤" to "앞\uFFFD뒤",
            "앞\uDE00뒤" to "앞\uFFFD뒤",
            "\uD83D\uD83D\uDE00끝\uD83D" to "\uFFFD\uD83D\uDE00끝\uFFFD",
        )) {
            clearEntries()
            assertEquals(hex(text), SaveResult.SAVED, write(text))
            assertEquals(hex(text), hex(saved), hex(app.entryRows().single().content))
        }
    }

    @Test
    fun `특별한 글자가 든 파일을 복구하고 지웠다가 다시 복구해도 글이 그대로다`() {
        val texts = listOf("\uFEFF글", "\uFEFF\uFEFF글", "\uFFFE글", "앞\uD83D뒤", "\uFEFF첫 줄\r\n끝\uDE00")
        val saved = listOf("글", "글", "글", "앞\uFFFD뒤", "첫 줄\n끝\uFFFD")
        fun contents() = texts.indices.map { hex(row(id(it)).content) }
        putFile(*texts.mapIndexed { i, text -> entry(id(i), text) }.toTypedArray())
        assertEquals(BackupState.Restored(MergeResult(added = 5)), restore())
        assertEquals(saved.map(::hex), contents())
        // 되살리기만 하는 경우.
        for (i in texts.indices) assertTrue(await { app.store.moveToTrash(id(i)) })
        assertEquals(BackupState.Restored(MergeResult(revived = 5)), restore())
        assertEquals(saved.map(::hex), contents())
        // 백업 여부만 바뀌는 경우.
        app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET backedUp = 0")
        assertEquals(BackupState.Restored(MergeResult(unchanged = 5)), restore())
        assertEquals(saved.map(::hex), contents())
        assertEquals(listOf(1), app.entryRows().map { it.backedUp }.distinct())
    }

    @Test
    fun `전에 그대로 저장된 특별한 글은 되살리거나 백업 여부만 바꿀 때 건드리지 않는다`() {
        // 맨 앞에 하나를 더 붙이면 SQLite가 그것만 버린다.
        val texts = listOf("\uFEFF글", "\uFFFE글", "끝이 반쪽\uD83D")
        texts.forEachIndexed { i, text -> add(id(i), if (i < 2) "\uFEFF$text" else text, trashDaysLeft = 9) }
        fun contents() = texts.indices.map { hex(row(id(it)).content) }
        assertEquals(texts.map(::hex), contents())
        // 표시의 유무는 글의 차이가 아니다.
        putFile(*texts.mapIndexed { i, text -> entry(id(i), text) }.toTypedArray())
        assertEquals(BackupState.Restored(MergeResult(revived = 3)), restore())
        assertEquals(texts.map(::hex), contents())
        assertEquals(listOf(1, 1, 1), app.entryRows().map { it.backedUp })

        // 휴지통에 있는 채로 같은 글의 임시 글이 남았다가 되살아날 때.
        texts.indices.forEach { i ->
            await { app.store.moveToTrash(id(i)) }
            draft(id(i), texts[i].trimStart('\uFEFF', '\uFFFE'))
        }
        await { app.store.saveLeftovers(emptySet()) }
        assertEquals(texts.map(::hex), contents())
        assertEquals(listOf(null, null, null), app.entryRows().map { it.trashDaysLeft })
        assertEquals(listOf(1L, 1L, 1L), app.entryRows().map { it.updatedAt })
        assertEquals(backedUp(EntryCount(3, 0)), backUp())
    }

    @Test
    fun `앱에서 저장할 수 있는 글은 모두 백업하고 그대로 복구할 수 있다`() {
        val random = Random(20270115)
        val pieces = listOf(
            "가", "a", " ", "\n", "\r\n", "\r", "\t", "\"", "\\", "\u0000", "\u0001", "\u001F", "\u007F", "\u0085",
            "\uD83D", "\uDE00", "\uDBFF", "\uDC00", "\uD83D\uDE00", "\uDBFF\uDFFF", "\uFEFF", "\uFFFE", "\uFFFF", "\uFFFD",
            "\u200B", "\u200D", "\u200E", "\u202E", "\u2028", "\u2029", "\u2060", "\uFE0F", "\u00AD", "\u3000",
            "\u0301", "\u0323", "e\u0323\u0301", "\u1112\u1161\u11AB", "\u1161", "\uFB2C", "\u0958", "\uD834\uDD5E", "\uFDD0",
        )
        // 한 가지 글자로만 된 글, 섞은 글, 아주 긴 글.
        val texts = pieces + List(600) { List(random.nextInt(1, 12)) { pieces.random(random) }.joinToString("") } +
            List(3) { buildString { while (length < MAX_ENTRY_LENGTH - 5) append(pieces.random(random)) } }
        val expected = mutableMapOf<String, String>()
        texts.forEachIndexed { i, text ->
            // 바로 저장하거나, 임시 글로 남았다가 다음에 앱을 켤 때 저장된다.
            val content = normalizeDiaryText(text)
            val uid = id(i)
            val writing = await { app.store.startWriting(uid, LocalDate.of(2027, 1, 15)) {} }!!
            writing.edit(text)
            if (i % 2 == 0) {
                assertEquals(hex(text), if (content.isBlank()) SaveResult.EMPTY else SaveResult.SAVED, await { writing.save() })
            } else {
                writing.close()
                await { app.store.saveLeftovers(emptySet()) }
            }
            if (content.isNotBlank()) expected[uid] = content
        }
        assertEquals(emptyList<String>(), app.draftTexts())
        val before = app.entryRows()
        assertEquals(expected.keys, before.map { it.uid }.toSet())
        for (row in before) assertEquals(hex(expected.getValue(row.uid).take(50)), expected[row.uid], row.content)

        assertEquals(backedUp(EntryCount(before.size, 0)), backUp())
        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = before.size)), restore())
        assertEquals(before.associate { it.uid to it.identity() }, app.entryRows().associate { it.uid to it.identity() })
    }

    @Test
    fun `복구한 본문은 줄바꿈과 한글 조합을 정리해 저장하고 두 번 해도 그대로다`() {
        putFile(entry(A, "\u1112\u1161\u11AB\r\n줄\r끝"))
        assertEquals(BackupState.Restored(MergeResult(added = 1)), restore())
        assertEquals("한\n줄\n끝", row(A).content)
        assertEquals(BackupState.Restored(MergeResult(unchanged = 1)), restore())
    }

    @Test
    fun `같은 파일을 두 번 복구하면 두 번째는 아무것도 바뀌지 않는다`() {
        add(A, "가")
        add(B, "나", trashDaysLeft = 12)
        backUp()
        clearEntries()
        add(C, "폰의 일기")
        assertEquals(BackupState.Restored(MergeResult(added = 2)), restore())
        val once = app.entryRows()
        assertEquals(BackupState.Restored(MergeResult(unchanged = 2)), restore())
        assertEquals(once, app.entryRows())
    }

    @Test
    fun `폰의 일기와 파일의 일기를 합친다`() {
        add(A, "가")
        add(B, "나")
        putFile(entry(B, "나"), entry(C, "다"))
        assertEquals(BackupState.Restored(MergeResult(added = 1, unchanged = 1)), restore())
        assertEquals(mapOf(A to "가", B to "나", C to "다"), app.entryRows().associate { it.uid to it.content })
    }

    @Test
    fun `같은 일기는 더 최근에 고친 쪽이 통째로 남고 같으면 폰의 것이 남는다`() {
        for (uid in listOf(A, B, C)) add(uid, "폰", date = "2027-01-10", createdAt = 1, updatedAt = 100)
        putFile(
            entry(A, "파일", date = "2027-01-11", createdAt = 2, updatedAt = 101),
            entry(B, "파일", date = "2027-01-11", createdAt = 2, updatedAt = 100),
            entry(C, "파일", date = "2027-01-11", createdAt = 2, updatedAt = 99),
        )
        assertEquals(BackupState.Restored(MergeResult(updated = 1, unchanged = 2)), restore())
        assertEquals(Row(A, "2027-01-11", "파일", 2, 101, null, 1), row(A))
        // 파일에 든 것과 다른 글이므로 백업한 것으로 치지 않는다.
        assertEquals(Row(B, "2027-01-10", "폰", 1, 100, null, 0), row(B))
        assertEquals(Row(C, "2027-01-10", "폰", 1, 100, null, 0), row(C))
    }

    @Test
    fun `내용이 같으면 시각이 달라도 바뀐 것으로 세지 않는다`() {
        add(A, "가", updatedAt = 1)
        putFile(entry(A, "가", updatedAt = 5))
        assertEquals(BackupState.Restored(MergeResult(unchanged = 1)), restore())
        assertEquals(5, row(A).updatedAt)
    }

    @Test
    fun `날짜를 바꾼 뒤 그 전의 백업을 복구해도 바꾼 날짜가 남는다`() {
        app.addEntry("2027-01-10", "일기")
        backUp()
        val uid = app.entryRows().single().uid
        edit(uid) { it.moveTo(LocalDate.of(2027, 1, 12)) }
        assertEquals(BackupState.Restored(MergeResult(unchanged = 1)), restore())
        assertEquals("2027-01-12", row(uid).date)
    }

    // 휴지통

    @Test
    fun `휴지통의 표에 있는 모든 경우가 표와 같고 살아 있는 일기는 휴지통으로 가지 않는다`() {
        // 폰의 상태: 없음, 일기, 휴지통(12일 남음). 파일이 더 최신이거나 같거나 예전이거나 결과의 휴지통 여부는 같다.
        for (fileTime in listOf(99L, 100L, 101L)) {
            for (fileTrashed in listOf(false, true)) {
                clearEntries()
                add(B, "일기", updatedAt = 100)
                add(C, "일기", updatedAt = 100, trashDaysLeft = 12)
                putFile(*listOf(A, B, C).map { entry(it, "일기", updatedAt = fileTime, trashed = fileTrashed) }.toTypedArray())
                val expected = if (fileTrashed) MergeResult(added = 1, unchanged = 2) else MergeResult(added = 1, revived = 1, unchanged = 1)
                assertEquals("$fileTime $fileTrashed", BackupState.Restored(expected), restore())
                val left = app.entryRows().associate { it.uid to it.trashDaysLeft }
                val inTrash = if (fileTrashed) mapOf(A to 30, B to null, C to 12) else mapOf(A to null, B to null, C to null)
                assertEquals("$fileTime $fileTrashed", inTrash, left)
            }
        }
    }

    @Test
    fun `되살리면서 내용도 바뀌면 되살림으로만 센다`() {
        add(A, "옛 글", updatedAt = 1, trashDaysLeft = 2)
        putFile(entry(A, "새 글", updatedAt = 2))
        assertEquals(BackupState.Restored(MergeResult(revived = 1)), restore())
        assertEquals("새 글", row(A).content)
    }

    @Test
    fun `휴지통의 일기만 파일에 trashed로 적는다`() {
        add(A, "산 일기")
        add(B, "지운 일기", trashDaysLeft = 3)
        backUp()
        val entries = mutableListOf<BackupEntry>()
        readBackup(files.contents.getValue(file).inputStream()) { entries += it }
        assertEquals(mapOf(A to false, B to true), entries.associate { it.uid to it.trashed })
        assertFalse("backedUp" in String(files.contents.getValue(file)))
        assertFalse("trashDaysLeft" in String(files.contents.getValue(file)))
    }

    @Test
    fun `복구하기 직전에 지난 날을 세어 새로 들어온 휴지통의 일기는 30일을 다 받는다`() {
        await { app.store.ageTrash() }
        add(A, "지운 일기", trashDaysLeft = 12)
        app.clock.advance(Duration.ofDays(3))
        putFile(entry(B, "파일의 지운 일기", trashed = true))
        restore()
        await { app.store.ageTrash() }
        assertEquals(9, row(A).trashDaysLeft)
        assertEquals(30, row(B).trashDaysLeft)
    }

    @Test
    fun `휴지통의 날을 세지 못하면 아무것도 바꾸지 않고 실패로 알리며 나중에 다시 할 수 있다`() {
        add(A, "지운 일기", trashDaysLeft = 12)
        putFile(entry(A, "지운 일기"), entry(B, "나"))
        val before = app.entryRows()
        app.breakSettingsWrites()
        assertEquals(BackupState.RestoreFailed(RestoreFailure.NotSaved), restore())
        assertEquals(before, app.entryRows())
        app.repairSettingsWrites()
        assertEquals(BackupState.Restored(MergeResult(added = 1, revived = 1)), restore())
    }

    // 복구 실패

    @Test
    fun `넣는 도중 오류가 나면 앞에서 넣은 것까지 모두 되돌린다`() {
        add(A, "폰", updatedAt = 1)
        add(B, "지운 일기", trashDaysLeft = 5)
        val before = app.entryRows()
        putFile(entry(A, "파일", updatedAt = 2), entry(B, "지운 일기"), entry(C, "다"), entry(id(9), "실패할 글"))
        app.breakEntryWrites(only = "실패할 글")
        assertEquals(BackupState.RestoreFailed(RestoreFailure.NotSaved), restore())
        assertEquals(before, app.entryRows())
        app.repairEntryWrites()
        assertEquals(BackupState.Restored(MergeResult(added = 2, updated = 1, revived = 1)), restore())
    }

    @Test
    fun `문제가 있는 파일은 묻지도 않고 거부하며 DB는 그대로다`() {
        add(A, "가")
        val before = app.entryRows()
        for ((text, reason) in listOf(
            "그냥 글" to RestoreFailure.NotBackup,
            """{"formatVersion":99,"entries":[]}""" to RestoreFailure.NewerVersion,
            """{"formatVersion":1,"entries":[{"uid":"$B"}]}""" to RestoreFailure.BadEntry(1),
            """{"formatVersion":1,"entries":[""" to RestoreFailure.Damaged,
        )) {
            files.contents[file] = text.toByteArray()
            assertEquals(BackupState.RestoreFailed(reason), check())
            // 물어본 것이 없으므로 합치라고 해도 아무 일도 없다.
            app.backup.restore()
            assertEquals(BackupState.RestoreFailed(reason), finished())
            assertEquals(before, app.entryRows())
        }
    }

    @Test
    fun `파일을 열지 못하면 알린다`() {
        for (error in listOf(FileNotFoundException(), SecurityException(), IllegalStateException(), IOException())) {
            files.read = { throw error }
            assertEquals("$error", BackupState.RestoreFailed(RestoreFailure.CannotOpen), check())
        }
    }

    @Test
    fun `묻는 창을 닫으면 아무것도 바뀌지 않는다`() {
        putFile(entry(A, "가"))
        assertTrue(check() is BackupState.Confirm)
        app.backup.dismiss()
        app.backup.restore()
        assertEquals(BackupState.Idle, finished())
        assertEquals(emptyList<Row>(), app.entryRows())
    }

    @Test
    fun `묻는 사이에 파일이 바뀌거나 없어져도 검사한 내용으로 복구한다`() {
        putFile(entry(A, "검사한 글"))
        check()
        files.contents[file] = "깨진 파일".toByteArray()
        app.backup.restore()
        assertEquals(BackupState.Restored(MergeResult(added = 1)), finished())
        assertEquals("검사한 글", row(A).content)
    }

    // 백업 실패. 성공했을 때만 백업한 것으로 기록한다.

    @Test
    fun `확인까지 성공하면 마지막 백업 시각과 백업 여부를 기록한다`() {
        add(A, "가")
        add(B, "나", trashDaysLeft = 4)
        assertNull(app.settings.lastBackupAt())
        val at = app.time.now()
        backUp()
        assertEquals(at, app.settings.lastBackupAt())
        assertEquals(mapOf(A to 1, B to 1), app.entryRows().associate { it.uid to it.backedUp })
        val exportedAt = readBackup(files.contents.getValue(file).inputStream()) {}
        assertEquals(at, exportedAt)
    }

    @Test
    fun `저장소 앱이 어디에서 실패하든 실패로 알리고 백업한 것으로 기록하지 않는다`() {
        add(A, "가나다".repeat(5_000))
        val failures = mapOf<String, () -> Unit>(
            "열지 못함" to { files.write = { throw FileNotFoundException() } },
            "권한 없음" to { files.write = { throw SecurityException() } },
            "쓰는 중 오류" to { files.write = { output(it, limit = 100) { throw IOException() } } },
            "말없이 일부만 씀" to { files.write = { output(it, limit = 100) {} } },
            "닫을 때 오류" to { files.write = { failOnClose(it) } },
            "닫을 때 다른 오류" to { files.write = { failOnClose(it, IllegalStateException()) } },
            "예전 내용이 뒤에 남음" to { files.write = { keepTail(it) } },
            "다시 읽지 못함" to { files.read = { throw FileNotFoundException() } },
            "다시 읽으면 비어 있음" to { files.read = { ByteArray(0).inputStream() } },
            "다시 읽는 중 오류" to { files.read = { brokenInput(files.contents.getValue(it)) } },
            "한 바이트가 다름" to { files.read = { uri -> files.contents.getValue(uri).copyOf().also { it[it.size / 2]++ }.inputStream() } },
            "마지막 바이트가 없음" to { files.read = { files.contents.getValue(it).let { all -> all.copyOf(all.size - 1) }.inputStream() } },
        )
        for ((name, fail) in failures) {
            files.reset()
            files.contents[file] = "예전 파일의 내용".repeat(5_000).toByteArray()
            fail()
            assertEquals(name, FAILED, backUp())
            assertNull(name, app.settings.lastBackupAt())
            assertEquals(name, 0, row(A).backedUp)
            assertTrue("$name: 고른 파일을 지우지 않는다", file in files.contents)
        }
        files.reset()
        assertEquals(backedUp(EntryCount(1, 0)), backUp())
    }

    @Test
    fun `일기를 읽지 못하거나 비어 있으면 고른 파일을 건드리지 않는다`() {
        val old = "좋은 백업".toByteArray()
        files.contents[file] = old
        assertEquals(FAILED, backUp())
        assertArrayEquals(old, files.contents[file])

        add(A, "가")
        app.breakReads("entries")
        assertEquals(FAILED, backUp())
        app.repairReads("entries")
        assertArrayEquals(old, files.contents[file])
        assertNull(app.settings.lastBackupAt())
    }

    @Test
    fun `복구할 수 없는 일기가 있으면 어느 날짜인지 알리고 고른 파일을 건드리지 않는다`() {
        add(A, "가", date = "2027-01-10")
        add("잘못된 uid", "나", date = "2027-01-12", trashDaysLeft = 3)
        add(B, "다", date = "2027-01-14")
        files.contents[file] = "좋은 백업".toByteArray()
        val trashed = BackupFailure.BadEntry(LocalDate.of(2027, 1, 12), trashed = true)
        assertEquals(BackupState.BackupFailed(trashed), backUp())
        await { app.store.restore("잘못된 uid") }
        assertEquals(BackupState.BackupFailed(trashed.copy(trashed = false)), backUp())
        assertEquals("좋은 백업", String(files.contents.getValue(file)))
        assertNull(app.settings.lastBackupAt())
        assertEquals(listOf(0, 0, 0), app.entryRows().map { it.backedUp })
    }

    @Test
    fun `한도를 넘는 백업은 고른 파일을 열지 않고 그만두며 한도에 꼭 맞으면 만든다`() {
        add(A, "가".repeat(1_000))
        backUp()
        val size = files.contents.getValue(file).size
        val limited = { limit: Int ->
            val scope = CoroutineScope(Dispatchers.Main.immediate)
            val backup = Backup(app.store, app.settings, files, app.copies, app.time, scope, maxBytes = limit.toLong())
            backup.backUp(file)
            await { backup.state.first { it !is BackupState.Working } }.withoutCopy()
        }
        files.write = { error("열면 안 된다") }
        val last = app.settings.lastBackupAt()
        app.clock.advance(Duration.ofDays(1))
        for (limit in listOf(size - 1, 100)) {
            assertEquals(BackupState.BackupFailed(BackupFailure.TooLarge), limited(limit))
        }
        assertEquals(size, files.contents.getValue(file).size)
        assertEquals(last, app.settings.lastBackupAt())
        files.reset()
        assertEquals(backedUp(EntryCount(1, 0)), limited(size))
    }

    @Test
    fun `이미 저장된 빈 일기는 개수와 백업에서 빼고 지우지는 않는다`() {
        val blanks = listOf("", " \n\t", "\u3000\u00A0\u2028", "\uFEFF\uFEFF", "\uFEFF\uFEFF \n")
        blanks.forEachIndexed { i, text -> add(id(i), text, trashDaysLeft = if (i % 2 == 1) 9 else null) }
        // 비어 보여도 글자가 있는 것은 뺄 수 없다.
        add(A, " \uFEFF")
        add(B, "\u0000", trashDaysLeft = 3)
        add(C, "일기")
        val before = app.entryRows()
        assertEquals(EntryCount(2, 1), await { app.store.watchCount().first() })
        assertEquals(backedUp(EntryCount(2, 1)), backUp())
        assertEquals(before.map { it.identity() }, app.entryRows().map { it.identity() })
        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = 3)), restore())
        assertEquals(setOf(" \uFEFF", "\u0000", "일기"), app.entryRows().map { it.content }.toSet())
    }

    @Test
    fun `빈 일기만 있으면 백업하지 않고 고른 파일을 건드리지 않는다`() {
        add(A, "")
        files.contents[file] = "좋은 백업".toByteArray()
        assertEquals(EntryCount(0, 0), await { app.store.watchCount().first() })
        assertEquals(FAILED, backUp())
        assertEquals("좋은 백업", String(files.contents.getValue(file)))
    }

    @Test
    fun `전에 저장된 특별한 글을 고치지 않고 나가면 바뀌지 않고 임시 글도 남지 않는다`() {
        for ((i, text) in listOf("\uFEFF\uFEFF글", "\uFEFF\uFFFE글", "글\uD83D").withIndex()) {
            add(id(i), text)
            val before = row(id(i))
            val writing = await { app.store.startWriting(id(i), null) {} }!!
            assertFalse(writing.isChanged)
            writing.edit(writing.text + "!")
            writing.edit(writing.text.dropLast(1))
            writing.saveDraftNow()
            assertFalse(writing.isChanged)
            assertEquals(SaveResult.UNCHANGED, await { writing.save() })
            assertEquals(before, row(id(i)))
            assertEquals(emptyList<String>(), app.draftTexts())
        }
    }

    @Test
    fun `임시 글도 뒤 글자가 깨지지 않고 이어 쓰면 같은 글이며 그대로면 입력 시각도 그대로다`() {
        val typed = "\uFEFF앞\uD83D뒤\r\n\u1100\u1161"
        val writing = app.store.startNew(LocalDate.of(2027, 1, 15)) {}
        writing.edit(typed)
        writing.saveDraftNow()
        await { app.store.inOrder {}.await() }
        assertEquals(listOf("앞\uFFFD뒤\r\n\u1100\u1161"), app.draftTexts())
        val typedAt = app.time.now()
        assertTrue(await { writing.handOver() })
        app.clock.advance(Duration.ofMinutes(5))
        val next = await { app.store.startWriting(writing.uid, LocalDate.of(2027, 1, 15)) {} }!!
        next.edit(typed)
        assertEquals(SaveResult.SAVED, await { next.save() })
        assertEquals("앞\uFFFD뒤\n가", row(writing.uid).content)
        assertEquals(typedAt, row(writing.uid).updatedAt)
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `마지막 백업 시각을 기록하지 못해도 백업은 성공이다`() {
        add(A, "가")
        app.breakSettingsWrites()
        assertEquals(backedUp(EntryCount(1, 0)), backUp())
        assertEquals(1, row(A).backedUp)
    }

    @Test
    fun `백업하는 사이에 고치거나 쓴 일기는 백업하지 않은 것으로 남는다`() {
        app.addEntry("2027-01-15", "그대로 둘 일기")
        app.addEntry("2027-01-15", "고칠 일기")
        val (kept, edited) = app.entryRows().map { it.uid }
        val opened = CountDownLatch(1)
        val resume = CountDownLatch(1)
        files.write = { uri ->
            opened.countDown()
            check(resume.await(20, TimeUnit.SECONDS))
            files.defaultWrite(uri)
        }
        app.backup.backUp(file)
        waitFor { opened.count == 0L }
        // 파일을 쓰는 동안에도 일기를 쓸 수 있다.
        edit(edited) { it.edit("고친 글") }
        app.addEntry("2027-01-15", "새 일기")
        resume.countDown()
        assertEquals(backedUp(EntryCount(2, 0)), finished())
        assertEquals(
            mapOf("그대로 둘 일기" to 1, "고친 글" to 0, "새 일기" to 0),
            app.entryRows().associate { it.content to it.backedUp },
        )
        assertEquals(1, row(kept).backedUp)
    }

    @Test
    fun `복구는 마지막 백업 날짜를 바꾸지 않고 파일에 든 일기만 백업한 것으로 표시한다`() {
        add(A, "파일과 같은 일기", updatedAt = 3)
        add(B, "폰에만 있는 일기")
        putFile(entry(A, "파일과 같은 일기", updatedAt = 3), entry(C, "새 일기"))
        restore()
        assertEquals(mapOf(A to 1, B to 0, C to 1), app.entryRows().associate { it.uid to it.backedUp })
        assertNull(app.settings.lastBackupAt())
    }

    // 쓰다 만 글

    @Test
    fun `앞에서 저장하지 못한 글은 백업할 때 다시 저장되어 함께 들어간다`() {
        draft(A, "쓰다 만 글")
        assertEquals(backedUp(EntryCount(1, 0)), backUp())
        assertEquals("쓰다 만 글", row(A).content)
        assertEquals(1, row(A).backedUp)
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `끝내 저장하지 못한 글도 백업 파일에는 들어가고 폰에서는 백업하지 않은 것으로 남는다`() {
        add(A, "원래 글", updatedAt = 50)
        add(B, "지운 일기", updatedAt = 50, trashDaysLeft = 3)
        add(id(4), "그대로인 일기", updatedAt = 50)
        draft(A, "고치다 만 글\r\n둘째 줄")
        draft(B, "지운 일기에 남은 글")
        draft(C, "새로 쓰다 만 글")
        draft(id(5), " \n ")
        app.breakEntryWrites()
        assertEquals(backedUp(EntryCount(4, 0)), backUp())
        app.repairEntryWrites()
        assertEquals("원래 글", row(A).content)
        assertEquals(setOf("고치다 만 글\r\n둘째 줄", "지운 일기에 남은 글", "새로 쓰다 만 글"), app.draftTexts().toSet())
        assertEquals(0, row(A).backedUp)

        // 다음에 저장되면 백업에 든 것과 똑같다.
        await { app.store.saveLeftovers(emptySet()) }
        val saved = app.entryRows().map { it.identity() }.toSet()
        assertEquals(BackupState.Restored(MergeResult(unchanged = 4)), restore())
        assertEquals(saved, app.entryRows().map { it.identity() }.toSet())
        clearEntries()
        restore()
        assertEquals(saved, app.entryRows().map { it.identity() }.toSet())
    }

    @Test
    fun `지금 쓰고 있는 글은 끝낸 것이 아니므로 백업하지 않고 그대로 둔다`() {
        add(A, "원래 글")
        val writing = await { app.store.startWriting(A, null) {} }!!
        writing.edit("고치는 중")
        writing.saveDraftNow()
        assertEquals(backedUp(EntryCount(1, 0)), backUp())
        assertTrue("원래 글" in String(files.contents.getValue(file)))
        assertEquals(listOf("고치는 중"), app.draftTexts())
        await { writing.discard() }
    }

    @Test
    fun `복구할 일기에 쓰다 만 글이 남아 있으면 먼저 일기로 만들어 최신인 쪽을 남긴다`() {
        // 쓰다 만 글은 지금(2027년) 쓴 것이다.
        add(A, "원래 글")
        add(B, "원래 글")
        draft(A, "폰의 옛 글")
        draft(B, "폰의 최신 글")
        draft(C, "새로 쓰다 만 글")
        val now = app.time.now()
        putFile(entry(A, "파일의 최신 글", updatedAt = now + 1), entry(B, "파일의 옛 글", updatedAt = now - 1))
        assertEquals(BackupState.Restored(MergeResult(updated = 1, unchanged = 1)), restore())
        val expected = mapOf(A to "파일의 최신 글", B to "폰의 최신 글", C to "새로 쓰다 만 글")
        assertEquals(expected, app.entryRows().associate { it.uid to it.content })
        // 다음에 앱을 켜도 옛 글이 덮어쓰지 않는다.
        await { app.store.saveLeftovers(emptySet()) }
        assertEquals(expected, app.entryRows().associate { it.uid to it.content })
        assertEquals(0, row(B).backedUp)
    }

    @Test
    fun `복구가 실패하면 쓰다 만 글도 그대로 남는다`() {
        draft(A, "쓰다 만 글")
        putFile(entry(B, "실패할 글"))
        app.breakEntryWrites(only = "실패할 글")
        assertEquals(BackupState.RestoreFailed(RestoreFailure.NotSaved), restore())
        assertEquals(emptyList<Row>(), app.entryRows())
        assertEquals(listOf("쓰다 만 글"), app.draftTexts())
    }

    // 겹치지 않기

    @Test
    fun `하는 일이 끝나기 전에는 다른 일을 시작하거나 지울 수 없다`() {
        add(A, "가")
        val other = Uri.parse("content://files/other")
        val gate = CompletableDeferred<Unit>()
        app.store.inOrder { gate.await() }
        app.backup.backUp(file)
        app.backup.check(file)
        app.backup.backUp(other)
        app.backup.restore()
        app.backup.dismiss()
        assertEquals(BackupState.Working(restoring = false), app.backup.state.value)
        gate.complete(Unit)
        assertEquals(backedUp(EntryCount(1, 0)), finished())
        assertEquals(setOf(file), files.contents.keys)
    }

    @Test
    fun `합치기를 두 번 눌러도 한 번만 합친다`() {
        putFile(entry(A, "가"))
        check()
        app.backup.restore()
        app.backup.restore()
        assertEquals(BackupState.Restored(MergeResult(added = 1)), finished())
    }

    // 실제 저장소

    @Test
    fun `긴 파일에 짧은 백업을 덮어쓰면 예전 내용이 남지 않고 그 파일로 복구할 수 있다`() {
        val real = File(app.cacheDir, "backup.json").apply { writeText("예전 백업 ".repeat(10_000)) }
        val provider = Robolectric.buildContentProvider(FileProvider::class.java).create("files").get()
        provider.target = real
        val device = DeviceBackupFiles(app.contentResolver)
        files.write = device::openWrite
        files.read = device::openRead
        add(A, "짧은 일기")
        assertEquals(backedUp(EntryCount(1, 0)), backUp())
        assertEquals("wt", provider.modes.first())
        assertTrue(real.readText().endsWith("}"))
        assertTrue("${real.length()}", real.length() < 1_000)
        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = 1)), restore())
        assertEquals("짧은 일기", row(A).content)

        // 비우라는 요청을 무시하는 저장소 앱.
        real.writeText("예전 백업 ".repeat(10_000))
        provider.ignoreTruncate = true
        assertEquals(FAILED, backUp())
    }

    @Test
    fun `로그에 일기와 파일 이름을 남기지 않는다`() {
        ShadowLog.clear()
        add(A, "비밀 일기")
        files.write = { throw FileNotFoundException("/storage/$it 비밀 일기") }
        backUp()
        files.read = { throw SecurityException("$it") }
        check()
        files.reset()
        files.contents[file] = """{"formatVersion":1,"entries":[{"content":"비밀 일기"}]}""".toByteArray()
        check()
        putFile(entry(B, "비밀 일기"))
        app.breakEntryWrites()
        restore()
        app.repairEntryWrites()
        add("잘못된 uid", "비밀 일기", date = "2001-02-03")
        backUp()
        val logs = ShadowLog.getLogsForTag("Diary").map { "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertEquals(5, logs.size)
        for (log in logs) assertFalse(log, "비밀" in log || "secret-name" in log || "storage" in log || "2001" in log || A in log || B in log)
    }

    // 많은 일기

    @Test
    fun `일기 5천 개와 10만 자 일기 50개를 백업하고 복구해도 메인 스레드가 멈추지 않는다`() {
        val long = "가나다라마바사아자\n".repeat(MAX_ENTRY_LENGTH / 10)
        await {
            app.database.openHelper.writableDatabase.run {
                beginTransaction()
                for (i in 0 until 5_050) {
                    val text = if (i < 50) "$i$long".take(MAX_ENTRY_LENGTH) else "$i 번째 일기\n" + "오늘은 맑았다. ".repeat(30)
                    val date = LocalDate.of(2010, 1, 1).plusDays(i.toLong() / 2)
                    execSQL("INSERT INTO entries VALUES (NULL, ?, ?, ?, ?, ?, NULL, 0)", arrayOf<Any>(id(i), "$date", text, i, i))
                }
                setTransactionSuccessful()
                endTransaction()
            }
        }
        val before = app.entryRows()
        val backup = measure("백업") { app.backup.backUp(file) }
        assertEquals(backedUp(EntryCount(5_050, 0)), backup)
        clearEntries()
        assertTrue(measure("검사") { app.backup.check(file) } is BackupState.Confirm)
        assertEquals(BackupState.Restored(MergeResult(added = 5_050)), measure("합치기") { app.backup.restore() })
        assertEquals(before.map { it.identity() }, app.entryRows().map { it.identity() })
        check()
        assertEquals(BackupState.Restored(MergeResult(unchanged = 5_050)), measure("다시 합치기") { app.backup.restore() })
    }

    /** 걸린 시간을 적고, 메인 스레드가 한 번에 0.5초 넘게 붙잡히지 않는지 본다. */
    private fun measure(name: String, start: () -> Unit): BackupState {
        val began = System.nanoTime()
        var longest = 0L
        fun timed(block: () -> Unit) {
            val from = System.nanoTime()
            block()
            longest = maxOf(longest, System.nanoTime() - from)
        }
        timed(start)
        while (app.backup.state.value is BackupState.Working) {
            check(System.nanoTime() - began < 60_000_000_000) { "60초 안에 끝나지 않았다" }
            timed { shadowOf(Looper.getMainLooper()).idle() }
            Thread.sleep(1)
        }
        println("$name: ${(System.nanoTime() - began) / 1_000_000}ms, 메인 스레드 최대 ${longest / 1_000_000}ms, 파일 ${files.contents[file]?.size}바이트")
        assertTrue("$name ${longest / 1_000_000}ms", longest < 500_000_000)
        return app.backup.state.value.withoutCopy()
    }

    // 도구

    private fun backUp(): BackupState {
        app.backup.backUp(file)
        return finished()
    }

    private fun check(): BackupState {
        app.backup.check(file)
        return finished()
    }

    private fun restore(): BackupState {
        val checked = check()
        assertTrue("$checked", checked is BackupState.Confirm)
        app.backup.restore()
        return finished().also { if (it is BackupState.Restored) assertCounts(checked as BackupState.Confirm, it.result) }
    }

    /** 네 수를 더하면 언제나 파일에 든 일기의 수다. */
    private fun assertCounts(checked: BackupState.Confirm, result: MergeResult) = with(result) {
        assertEquals(checked.count.entries + checked.count.trashed, added + updated + revived + unchanged)
    }

    private fun finished(): BackupState = await { app.backup.state.first { it !is BackupState.Working } }.withoutCopy()

    /** 보낼 사본은 [ShareCopiesTest]에서 본다. */
    private fun BackupState.withoutCopy() = if (this is BackupState.BackedUp) copy(toShare = null) else this

    private fun backedUp(count: EntryCount) = BackupState.BackedUp(count, toShare = null)

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "10초 안에 되지 않았다" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(1)
        }
    }

    private fun id(number: Int) = "00000000-0000-4000-8000-%012d".format(number)

    private fun entry(
        uid: String,
        content: String,
        date: String = "2027-01-15",
        createdAt: Long = 1,
        updatedAt: Long = 1,
        trashed: Boolean = false,
    ) = BackupEntry(uid, LocalDate.parse(date), content, createdAt, updatedAt, trashed)

    private fun putFile(vararg entries: BackupEntry) {
        val out = ByteArrayOutputStream()
        BackupWriter(out, 1).apply { entries.forEach(::add) }.finish()
        files.contents[file] = out.toByteArray()
    }

    private fun add(
        uid: String,
        content: String,
        date: String = "2027-01-15",
        createdAt: Long = 1,
        updatedAt: Long = 1,
        trashDaysLeft: Int? = null,
    ) = await {
        app.database.entries().insert(
            Entry(
                uid = uid, date = LocalDate.parse(date), content = content,
                createdAt = createdAt, updatedAt = updatedAt, trashDaysLeft = trashDaysLeft,
            ),
        )
    }

    /** 앱이 꺼지면서 남은 임시 글. */
    private fun draft(uid: String, text: String) = await {
        app.database.drafts().put(Draft(uid, LocalDate.of(2027, 1, 15), text, app.time.now(), app.time.now()))
    }

    /** 화면과 같은 저장 함수로 새 일기를 쓴다. */
    private fun write(text: String): SaveResult = await {
        val writing = app.store.startNew(LocalDate.of(2027, 1, 15)) {}
        writing.edit(text)
        writing.save()
    }

    /** 보이지 않는 글자도 견줄 수 있게 적는다. */
    private fun hex(text: String) = text.map { "%04x".format(it.code) }.joinToString(" ")

    private fun edit(uid: String, change: (Writing) -> Unit) = await {
        val writing = app.store.startWriting(uid, null) {}!!
        change(writing)
        assertEquals(SaveResult.SAVED, writing.save())
    }

    private fun clearEntries() = app.database.openHelper.writableDatabase.execSQL("DELETE FROM entries")

    private fun row(uid: String) = app.entryRows().single { it.uid == uid }

    /** 백업으로 옮겨져야 하는 값. */
    private fun Row.identity() = listOf(uid, date, content, createdAt, updatedAt, trashDaysLeft != null)

    private fun output(file: Uri, limit: Int, whenFull: () -> Unit) = object : OutputStream() {
        private val out = ByteArrayOutputStream()
        override fun write(byte: Int) = if (out.size() < limit) out.write(byte) else whenFull()
        override fun close() {
            files.contents[file] = out.toByteArray()
        }
    }

    private fun failOnClose(file: Uri, error: Exception = IOException()) = object : ByteArrayOutputStream() {
        override fun close() {
            files.contents[file] = toByteArray()
            throw error
        }
    }

    private fun keepTail(file: Uri) = object : ByteArrayOutputStream() {
        override fun close() {
            val old = files.contents.getValue(file)
            files.contents[file] = toByteArray() + old.drop(size()).toByteArray()
            assertNotEquals(size(), files.contents.getValue(file).size)
        }
    }

    private fun brokenInput(bytes: ByteArray) = object : InputStream() {
        private val start = bytes.inputStream(0, bytes.size / 2)
        override fun read(): Int = start.read().also { if (it < 0) throw IOException() }
    }

    class FileProvider : ContentProvider() {
        lateinit var target: File
        var ignoreTruncate = false
        val modes = mutableListOf<String>()

        override fun onCreate() = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            val used = if (ignoreTruncate) mode.replace("t", "") else mode
            return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(used))
        }

        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
    }
}
