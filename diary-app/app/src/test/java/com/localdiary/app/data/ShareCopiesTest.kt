package com.localdiary.app.data

import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.localdiary.app.R
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.addEntry
import com.localdiary.app.await
import com.localdiary.app.entryRows
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.time.Duration

/** 다른 앱으로 보내는 사본(R32, F16). 화면은 거치지 않는다. 시계는 2027년 1월 15일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class ShareCopiesTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val authority = "${app.packageName}.share"
    private val root = File(app.cacheDir, "share")
    private val file = Uri.parse("content://files/1")

    @After
    fun makeWritable() {
        app.cacheDir.setWritable(true)
        root.setWritable(true)
    }

    // 2, 3: 내용과 이름

    @Test
    fun `사본은 저장한 파일과 바이트까지 같고 이름은 백업을 만든 시각이며 빈 DB에 복구된다`() {
        app.addEntry("2027-01-15", "여러 줄\n\n\"따옴표\" 😀")
        app.addEntry("2027-01-14", "지운 일기")
        check(await { app.store.moveToTrash(app.entryRows().last().uid) })
        app.clock.set("2027-01-15T21:30")
        fun entries() = app.entryRows().map { listOf(it.uid, it.date, it.content, it.createdAt, it.updatedAt, it.trashDaysLeft != null) }.toSet()
        val before = entries()
        val uri = uriOf(backUp()!!)
        assertArrayEquals(app.backupFiles.contents.getValue(file), read(uri))
        app.contentResolver.query(uri, null, null, null, null)!!.use {
            it.moveToFirst()
            assertEquals("일기백업-20270115-2130.json", it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)))
        }

        val received = Uri.parse("content://files/received")
        app.backupFiles.contents[received] = read(uri)
        app.database.openHelper.writableDatabase.execSQL("DELETE FROM entries")
        app.backup.check(received)
        await { app.backup.state.first { it is BackupState.Confirm } }
        app.backup.restore()
        val result = await { app.backup.state.first { it !is BackupState.Working } }
        assertEquals(BackupState.Restored(MergeResult(added = 2)), result)
        assertEquals(before, entries())
    }

    // 5: 다른 파일에는 닿지 않음

    @Test
    fun `제공자는 내보내지 않고 사본 폴더 하나만 가리킨다`() {
        val providers = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS).providers!!
        assertEquals(emptyList<String>(), providers.filter { it.exported }.map { it.name })
        val own = providers.single { it.authority == authority }
        assertEquals(FileProvider::class.java.name, own.name)
        assertTrue(own.grantUriPermissions)

        val paths = mutableListOf<Triple<String, String?, String?>>()
        app.resources.getXml(R.xml.share_paths).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name != "paths") {
                    paths += Triple(xml.name, xml.getAttributeValue(null, "name"), xml.getAttributeValue(null, "path"))
                }
            }
        }
        assertEquals(listOf(Triple("cache-path", "share", "share/")), paths)
    }

    @Test
    fun `일기 DB와 설정과 망가진 파일로는 주소를 만들 수 없고 주소를 고쳐도 읽히지 않는다`() {
        val copy = app.copies.make("사본".toByteArray(), app.time.now())!!
        val database = app.getDatabasePath(DiaryDatabase.FILE_NAME)
        val secrets = listOf(
            database,
            File(database.path + "-wal"),
            File(database.parentFile, "damaged-1.db"),
            File(app.dataDir, "shared_prefs/${Settings.FILE_NAME}.xml"),
            File(app.noBackupFilesDir, "salvage/copy.db"),
            File(app.filesDir, "secret"),
            File(app.cacheDir, "secret"),
            File(app.cacheDir, "share-secret"),
        )
        for (secret in secrets) {
            secret.parentFile!!.mkdirs()
            secret.writeText("비밀")
            assertThrows("$secret", IllegalArgumentException::class.java) { FileProvider.getUriForFile(app, authority, secret) }
            val relative = secret.relativeTo(root).path
            val encoded = relative.replace("/", "%2F")
            val fromCopy = secret.relativeTo(copy.parentFile!!).path
            for (path in listOf(
                "share/$relative",
                "share/$encoded",
                "share/${relative.replace("..", "%2E%2E")}",
                "share/${copy.parentFile!!.name}/$fromCopy",
                "share/%2F${secret.path.replace("/", "%2F")}",
                "$relative",
                "/${secret.path}",
                "root${secret.path}",
            )) assertUnreadable("content://$authority/$path")
        }
        assertEquals("정상 주소는 읽힌다", "사본", String(read(uriOf(copy))))
    }

    private fun assertUnreadable(uri: String) {
        val error = runCatching { read(Uri.parse(uri)) }.exceptionOrNull()
        assertTrue("$uri 가 읽혔거나 다른 오류다: $error", error is SecurityException || error is IOException || error is IllegalArgumentException)
    }

    @Test
    fun `받는 앱이 프로세스만 깨워 주소를 읽어도 일기 DB를 열지 않는다`() {
        val folder = File(root, "1-${app.time.now()}").apply { mkdirs() }
        val copy = File(folder, "일기백업-20270115-0900.json").apply { writeText("앞서 만든 사본") }
        val uri = FileProvider.getUriForFile(app, authority, copy)
        assertEquals("앞서 만든 사본", String(read(uri)))
        assertFalse(app.getDatabasePath(DiaryDatabase.FILE_NAME).exists())
    }

    // 6: 실패

    @Test
    fun `사본을 만들지 못하거나 다르게 써지면 백업은 성공이고 쓰다 만 것이 남지 않는다`() {
        app.addEntry("2027-01-15", "비밀 일기")
        val failures = mapOf<String, (File, ByteArray) -> Unit>(
            "쓰지 못함" to { _, _ -> throw IOException("비밀 /일기백업") },
            "쓰다가 실패" to { to, bytes -> to.writeBytes(bytes.copyOf(10)); throw IOException("비밀 일기백업") },
            "메모리 부족" to { to, bytes -> to.writeBytes(bytes.copyOf(10)); throw OutOfMemoryError("비밀 일기백업") },
            "다른 오류" to { _, _ -> throw SecurityException("비밀 일기백업") },
            "말없이 일부만 씀" to { to, bytes -> to.writeBytes(bytes.copyOf(bytes.size - 1)) },
            "한 바이트가 다름" to { to, bytes -> to.writeBytes(bytes.copyOf().also { it[it.size / 2]++ }) },
            "뒤에 더 있음" to { to, bytes -> to.writeBytes(bytes + 0) },
            "쓴 척만 함" to { _, _ -> },
        )
        ShadowLog.clear()
        for ((name, write) in failures) {
            app.clock.advance(Duration.ofMinutes(1))
            app.database.openHelper.writableDatabase.execSQL("UPDATE entries SET backedUp = 0")
            app.writeCopy = write
            assertNull(name, backUp())
            assertRecorded(name)
            assertEquals(name, emptyList<File>(), folders())
        }
        val logs = ShadowLog.getLogsForTag("Diary").map { "${it.msg} ${it.throwable}" }
        assertEquals(failures.size, logs.size)
        for (log in logs) assertFalse(log, "비밀" in log || "일기백업" in log || "share" in log)
    }

    @Test
    fun `폴더를 만들 수 없어도 백업은 성공이고 앞서 넘긴 사본은 그대로다`() {
        app.addEntry("2027-01-15", "일기")
        val uri = uriOf(backUp()!!)
        val bytes = read(uri)
        check(root.setWritable(false))
        app.clock.advance(Duration.ofMinutes(1))
        assertNull(backUp())
        assertRecorded("폴더")
        assertArrayEquals(bytes, read(uri))
    }

    private fun assertRecorded(name: String) {
        assertEquals(name, app.time.now(), app.settings.lastBackupAt())
        assertEquals(name, listOf(1), app.entryRows().map { it.backedUp })
        assertTrue(name, file in app.backupFiles.contents)
    }

    @Test
    fun `백업에 실패하면 사본을 만들지 않는다`() {
        app.addEntry("2027-01-15", "일기")
        app.backupFiles.read = { "다른 내용".toByteArray().inputStream() }
        app.backup.backUp(file)
        assertEquals(BackupState.BackupFailed(BackupFailure.Unknown), await { app.backup.state.first { it !is BackupState.Working } })
        assertFalse(root.exists())
    }

    // 9, 10: 지우는 때

    @Test
    fun `같은 분에 다시 백업해도 앞서 넘긴 주소의 내용이 그대로이고 사본은 많아야 둘이다`() {
        app.addEntry("2027-01-15", "첫 일기")
        app.clock.set("2027-01-15T21:30")
        val first = backUp()!!
        val firstUri = uriOf(first)
        val bytes = read(firstUri)
        app.addEntry("2027-01-15", "둘째 일기")
        app.clock.set("2027-01-15T21:30")
        val second = backUp()!!
        assertEquals(first.name, second.name)
        assertNotEquals(firstUri, uriOf(second))
        assertArrayEquals(bytes, read(firstUri))
        assertTrue("둘째 일기" in String(read(uriOf(second))))

        // 시계가 멈췄거나 뒤로 가도 가장 최근에 만든 것이 남는다.
        var last = second
        for (time in listOf("2027-01-15T21:30", "2027-01-15T20:00", "2027-01-15T20:30")) {
            app.clock.set(time)
            val next = backUp()!!
            assertEquals(time, setOf(last.parentFile, next.parentFile), folders().toSet())
            last = next
        }
        repeat(10) { last = backUp()!! }
        assertEquals(2, folders().size)
        assertTrue(last.isFile)
    }

    @Test
    fun `24시간이 되기 직전까지 읽히고 24시간이 지나면 지워진다`() {
        val copy = app.copies.make("사본".toByteArray(), app.time.now())!!
        app.clock.advance(Duration.ofHours(24).minusMillis(1))
        app.copies.removeOld()
        assertEquals("사본", String(read(uriOf(copy))))
        app.clock.advance(Duration.ofMillis(1))
        app.copies.removeOld()
        assertEquals(emptyList<File>(), folders())
        assertNull(app.copies.uriOf(copy))
    }

    @Test
    fun `새로 만들 때도 오래된 것은 모두 지운다`() {
        repeat(2) { app.copies.make("사본".toByteArray(), app.time.now()) }
        app.clock.advance(Duration.ofHours(25))
        val copy = app.copies.make("새 사본".toByteArray(), app.time.now())!!
        assertEquals(listOf(copy.parentFile), folders())
    }

    @Test
    fun `폰 시계가 크게 바뀌어도 사본이 계속 남지 않는다`() {
        // 시계가 앞서 있을 때 만들고 바로잡았다.
        for ((ahead, stays) in listOf(Duration.ofDays(1000) to false, Duration.ofHours(24).plusMillis(1) to false, Duration.ofHours(24) to true)) {
            app.clock.advance(ahead)
            app.copies.make("사본".toByteArray(), app.time.now())
            app.clock.advance(ahead.negated())
            app.copies.removeOld()
            assertEquals("$ahead", stays, folders().isNotEmpty())
        }
        // 조금 앞서 있어 남은 것도 그 시각에서 하루가 지나면 지운다.
        app.clock.advance(Duration.ofHours(48))
        app.copies.removeOld()
        assertEquals(emptyList<File>(), folders())
        // 이름을 알아볼 수 없는 것.
        File(root, "모르는 것").mkdirs()
        File(root, "1-").writeText("")
        app.copies.removeOld()
        assertEquals(emptyList<File>(), folders())
    }

    @Test
    fun `지우지 못해도 던지지 않고 새 사본은 만들어진다`() {
        val old = app.copies.make("옛 사본".toByteArray(), app.time.now())!!
        check(old.parentFile!!.setWritable(false))
        app.clock.advance(Duration.ofHours(25))
        try {
            app.copies.removeOld()
            val copy = app.copies.make("새 사본".toByteArray(), app.time.now())!!
            assertEquals("새 사본", String(read(uriOf(copy))))
        } finally {
            old.parentFile!!.setWritable(true)
        }
    }

    // 4: 문구

    @Test
    fun `어떤 문구도 보냈다고 하지 않는다`() {
        val texts = R.string::class.java.fields.filter { it.name.startsWith("share") || it.name.startsWith("backup") }
            .map { app.getString(it.getInt(null)) }
        assertTrue(texts.size >= 15)
        for (text in texts) assertFalse(text, "보냈" in text || "전송" in text)
    }

    // 도구

    /** 백업하고 보낼 사본을 돌려준다. */
    private fun backUp(): File? {
        app.backup.backUp(file)
        return (await { app.backup.state.first { it !is BackupState.Working } } as BackupState.BackedUp).toShare
    }

    private fun uriOf(copy: File): Uri = app.copies.uriOf(copy)!!

    private fun read(uri: Uri): ByteArray = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun folders(): List<File> = root.listFiles().orEmpty().toList()
}
