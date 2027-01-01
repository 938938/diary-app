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

private const val A = "aaaaaaaa-0000-4000-8000-000000000001"
private const val B = "bbbbbbbb-0000-4000-8000-000000000002"
private const val C = "cccccccc-0000-4000-8000-000000000003"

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
        add(id(4), "끝이 반쪽 \uD83D")
        add(id(5), "\uFEFF앞의 표시")
        // 직접 넣을 때도 SQLite가 바꾸는 글자가 있으므로 실제로 저장된 글과 견준다.
        val before = app.entryRows()
        assertEquals(BackupState.BackedUp(EntryCount(4, 1)), backUp())

        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = 5)), restore())
        assertEquals(before.map { it.identity() }.toSet(), app.entryRows().map { it.identity() }.toSet())
        assertEquals("휴지통은 30일부터 다시 센다", 30, row(C).trashDaysLeft)
        assertEquals(listOf(1), app.entryRows().map { it.backedUp }.distinct())
    }

    @Test
    fun `맨 앞의 특별한 글자도 복구한 뒤 그대로다`() {
        val texts = listOf("\uFEFF글", "\uFEFF\uFEFF글", "\uFFFE글")
        putFile(*texts.mapIndexed { i, text -> entry(id(i), text) }.toTypedArray())
        restore()
        assertEquals(texts, texts.indices.map { row(id(it)).content })
        // 고칠 때도 같다.
        putFile(entry(id(0), "\uFFFE고친 글", updatedAt = 2))
        restore()
        assertEquals("\uFFFE고친 글", row(id(0)).content)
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
            assertEquals(name, BackupState.BackupFailed, backUp())
            assertNull(name, app.settings.lastBackupAt())
            assertEquals(name, 0, row(A).backedUp)
            assertTrue("$name: 고른 파일을 지우지 않는다", file in files.contents)
        }
        files.reset()
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), backUp())
    }

    @Test
    fun `일기를 읽지 못하거나 비어 있으면 고른 파일을 건드리지 않는다`() {
        val old = "좋은 백업".toByteArray()
        files.contents[file] = old
        assertEquals(BackupState.BackupFailed, backUp())
        assertArrayEquals(old, files.contents[file])

        add(A, "가")
        app.breakReads("entries")
        assertEquals(BackupState.BackupFailed, backUp())
        app.repairReads("entries")
        assertArrayEquals(old, files.contents[file])
        assertNull(app.settings.lastBackupAt())
    }

    @Test
    fun `복구할 수 없는 일기가 있으면 조용히 성공하지 않고 고른 파일도 건드리지 않는다`() {
        add(A, "가")
        add("잘못된 uid", "나")
        files.contents[file] = "좋은 백업".toByteArray()
        assertEquals(BackupState.BackupFailed, backUp())
        assertEquals("좋은 백업", String(files.contents.getValue(file)))
    }

    @Test
    fun `마지막 백업 시각을 기록하지 못해도 백업은 성공이다`() {
        add(A, "가")
        app.breakSettingsWrites()
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), backUp())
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
        assertEquals(BackupState.BackedUp(EntryCount(2, 0)), finished())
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
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), backUp())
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
        assertEquals(BackupState.BackedUp(EntryCount(4, 0)), backUp())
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
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), backUp())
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
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), finished())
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
        assertEquals(BackupState.BackedUp(EntryCount(1, 0)), backUp())
        assertEquals("wt", provider.modes.first())
        assertTrue(real.readText().endsWith("}"))
        assertTrue("${real.length()}", real.length() < 1_000)
        clearEntries()
        assertEquals(BackupState.Restored(MergeResult(added = 1)), restore())
        assertEquals("짧은 일기", row(A).content)

        // 비우라는 요청을 무시하는 저장소 앱.
        real.writeText("예전 백업 ".repeat(10_000))
        provider.ignoreTruncate = true
        assertEquals(BackupState.BackupFailed, backUp())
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
        val logs = ShadowLog.getLogsForTag("Diary").map { "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertEquals(4, logs.size)
        for (log in logs) assertFalse(log, "비밀" in log || "secret-name" in log || "storage" in log || A in log || B in log)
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
        assertEquals(BackupState.BackedUp(EntryCount(5_050, 0)), backup)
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
        return app.backup.state.value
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

    private fun finished(): BackupState = await { app.backup.state.first { it !is BackupState.Working } }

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
