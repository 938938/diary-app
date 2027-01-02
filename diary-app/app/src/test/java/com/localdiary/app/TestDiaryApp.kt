package com.localdiary.app

import android.net.Uri
import android.os.Looper
import androidx.core.content.FileProvider
import com.localdiary.app.data.BackupFiles
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Salvage
import com.localdiary.app.data.SalvageStep
import com.localdiary.app.data.SaveResult
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ShareCopies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")

/** 시계와 시간대만 바꾼 앱. DB는 실제와 같은 파일을 쓰고, Robolectric이 테스트마다 새 폴더를 준다. */
class TestDiaryApp : DiaryApp() {
    val clock = TestClock()
    var zone: ZoneId = SEOUL
    override val time = DiaryTime(clock) { zone }
    override val backupFiles = TestBackupFiles()

    /** 망가진 파일에서 일기를 꺼내는 일의 단계마다 부른다. */
    var onSalvage: suspend (SalvageStep) -> Unit = {}
    override val salvage by lazy { Salvage(this, store, damage, time, onStep = { onSalvage(it) }) }

    /** 다른 앱으로 보낼 사본을 쓴다. 바꾸면 쓰다가 실패하는 폰을 흉내 낸다. */
    var writeCopy: (File, ByteArray) -> Unit = File::writeBytes
    override val copies by lazy { ShareCopies(this, time, ::backupFileName) { file, bytes -> writeCopy(file, bytes) } }

    /** 실제 폰과 달리 모든 테스트가 한 프로세스에서 돌아, 앞선 테스트의 폴더를 기억한 것을 지운다. 그대로 두면 주소를 만들지 못한다. */
    override fun onCreate() {
        super.onCreate()
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    override fun onTerminate() {
        database.close()
        super.onTerminate()
    }
}

/** 메모리에 있는 백업 파일. [write]와 [read]를 바꿔 중간에 실패하는 저장소 앱을 흉내 낸다. */
class TestBackupFiles : BackupFiles {
    val contents = mutableMapOf<Uri, ByteArray>()

    var write: (Uri) -> OutputStream = ::defaultWrite
    var read: (Uri) -> InputStream = ::defaultRead

    fun defaultWrite(file: Uri): OutputStream = object : ByteArrayOutputStream() {
        override fun close() {
            contents[file] = toByteArray()
        }
    }

    fun defaultRead(file: Uri): InputStream = contents[file]?.inputStream() ?: throw FileNotFoundException()

    fun reset() {
        write = ::defaultWrite
        read = ::defaultRead
    }

    override fun openWrite(file: Uri): OutputStream = write(file)

    override fun openRead(file: Uri): InputStream = read(file)
}

/** 시작은 서울 시각으로 2027년 1월 15일 오전 9시. */
class TestClock : Clock() {
    private var now = at("2027-01-15T09:00")

    fun set(seoulTime: String) {
        now = at(seoulTime)
    }

    fun advance(by: Duration) {
        now += by
    }

    override fun instant(): Instant = now
    override fun getZone(): ZoneId = error("시간대는 DiaryTime에 따로 넣는다")
    override fun withZone(zone: ZoneId): Clock = error("시간대는 DiaryTime에 따로 넣는다")

    private fun at(seoulTime: String) = LocalDateTime.parse(seoulTime).atZone(SEOUL).toInstant()
}

/** DB에 실제로 저장된 행. 앱의 조회 함수를 거치지 않고 읽어 그 함수의 실수도 잡는다. */
data class Row(
    val uid: String,
    val date: String,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    val trashDaysLeft: Int?,
    val backedUp: Int,
)

fun DiaryApp.entryRows(): List<Row> = database.openHelper.readableDatabase
    .query("SELECT uid, date, content, createdAt, updatedAt, trashDaysLeft, backedUp FROM entries ORDER BY id")
    .use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                add(
                    Row(
                        uid = cursor.getString(0),
                        date = cursor.getString(1),
                        content = cursor.getString(2),
                        createdAt = cursor.getLong(3),
                        updatedAt = cursor.getLong(4),
                        trashDaysLeft = if (cursor.isNull(5)) null else cursor.getInt(5),
                        backedUp = cursor.getInt(6),
                    ),
                )
            }
        }
    }

fun DiaryApp.draftTexts(): List<String> = database.openHelper.readableDatabase
    .query("SELECT content FROM drafts ORDER BY createdAt")
    .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

/** 임시 글의 날짜와 본문. */
fun DiaryApp.draftRows(): List<Pair<String, String>> = database.openHelper.readableDatabase
    .query("SELECT date, content FROM drafts ORDER BY createdAt")
    .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) } }

/** 저장 공간이 부족할 때처럼 일기를 쓰는 명령이 실패하게 한다. [only]를 주면 그 본문만 실패한다. */
fun DiaryApp.breakEntryWrites(only: String? = null) = breakWrites("entries", only)

fun DiaryApp.repairEntryWrites() = repairWrites("entries")

/** 임시 저장이 실패하게 한다. */
fun DiaryApp.breakDraftWrites() = breakWrites("drafts")

fun DiaryApp.repairDraftWrites() = repairWrites("drafts")

/** 일기를 지우는 명령이 실패하게 한다. */
fun DiaryApp.breakEntryDeletes() =
    execSql("CREATE TRIGGER broken_entries_DELETE BEFORE DELETE ON entries BEGIN SELECT RAISE(ABORT, 'full'); END")

fun DiaryApp.repairEntryDeletes() = execSql("DROP TRIGGER broken_entries_DELETE")

/** 설정 파일에 쓰지 못하게 한다. 저장 공간이 부족할 때와 같다. */
fun DiaryApp.breakSettingsWrites() = check(settingsFolder().setWritable(false))

fun DiaryApp.repairSettingsWrites() = check(settingsFolder().setWritable(true))

private fun DiaryApp.settingsFolder() = File(dataDir, "shared_prefs").apply { mkdirs() }

/** 휴지통을 마지막으로 센 날짜. 메모리에 있는 값이 아니라 파일에 실제로 쓴 값을 읽는다. */
fun DiaryApp.trashCheckedOnDisk(): String? = File(settingsFolder(), "${Settings.FILE_NAME}.xml")
    .takeIf { it.exists() }
    ?.let { Regex("""name="${Settings.TRASH_CHECKED_DATE}">([^<]*)<""").find(it.readText())?.groupValues?.get(1) }

private fun DiaryApp.breakWrites(table: String, only: String? = null) {
    val condition = only?.let { "WHEN NEW.content = '$it'" }.orEmpty()
    for (action in listOf("INSERT", "UPDATE")) {
        execSql(
            "CREATE TRIGGER broken_${table}_$action BEFORE $action ON $table $condition " +
                "BEGIN SELECT RAISE(ABORT, 'full'); END",
        )
    }
}

private fun DiaryApp.repairWrites(table: String) {
    for (action in listOf("INSERT", "UPDATE")) execSql("DROP TRIGGER broken_${table}_$action")
}

/** [table]을 읽는 명령이 실패하게 한다. 들어 있는 내용은 그대로다. */
fun DiaryApp.breakReads(table: String) = execSql("ALTER TABLE $table RENAME TO hidden_$table")

fun DiaryApp.repairReads(table: String) = execSql("ALTER TABLE hidden_$table RENAME TO $table")

private fun DiaryApp.execSql(sql: String) = database.openHelper.writableDatabase.execSQL(sql)

/** 메인 스레드의 일을 처리하면서 [block]이 끝나기를 기다린다. 예약된 일의 시간은 흐르지 않는다. */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T> await(block: suspend () -> T): T {
    val result = CoroutineScope(Dispatchers.Main.immediate).async { block() }
    val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
    while (!result.isCompleted) {
        check(System.nanoTime() < deadline) { "20초 안에 끝나지 않았다" }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(1)
    }
    return result.getCompleted()
}

/** 예약된 일의 시간을 흘려보낸다. */
fun passTime(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

/** 화면을 거치지 않고 일기를 넣는다. 화면과 같은 저장 함수를 쓰고, 1분 뒤로 시계를 옮겨 쓴 순서를 남긴다. */
fun TestDiaryApp.addEntry(date: String, text: String) {
    await {
        val writing = store.startWriting(UUID.randomUUID().toString(), LocalDate.parse(date)) {}!!
        writing.edit(text)
        check(writing.save() == SaveResult.SAVED)
    }
    clock.advance(Duration.ofMinutes(1))
}
