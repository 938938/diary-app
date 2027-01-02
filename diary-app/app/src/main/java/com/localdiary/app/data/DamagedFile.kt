package com.localdiary.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/**
 * 망가진 파일에서 꺼낸 일기의 수(설계 4.8). 모두 꺼냈는지는 알 수 없다.
 * [known]은 이미 있던 것, [broken]은 날짜나 글이 온전하지 않은 것이며 둘 다 앞의 두 수에 들어 있다.
 */
data class SalvageResult(
    val entries: Int = 0,
    val trashed: Int = 0,
    val known: Int = 0,
    val broken: Int = 0,
    /** 읽지 못한 부분이 있다. */
    val isMissing: Boolean = false,
) {
    val isEmpty: Boolean get() = entries + trashed == 0

    internal fun toJson(): String = JSONObject().put("entries", entries).put("trashed", trashed).put("known", known)
        .put("broken", broken).put("missing", isMissing).toString()
}

/** 본체를 맨 뒤에 둔다. 본체가 옮겨졌으면 나머지도 옮겨진 것이다. */
internal val PARTS = listOf("-wal", "-shm", "-journal", "")

/**
 * 손상된 일기 파일을 지우지 않고 `damaged-<시각>` 이름으로 옮겨 둔다(설계 4.2). 여기서는 어떤 파일도 지우지 않는다.
 *
 * - **열다가 드러난 손상**: 아직 아무도 쓰지 않는 파일이므로 그 자리에서 옮기고 새 파일을 연다.
 * - **쓰는 중에 드러난 손상**: 표시만 남기고 다음에 켤 때 옮긴다. 열린 파일의 이름을 바꾸면 늦게 닫힌 연결이 새 파일의
 *   `-wal`을 지울 수 있다. 그때까지 쓰는 글은 여기에 따로 보관했다가([rescue]) 새 파일로 가져간다.
 *
 * 옮기기 전에 SQLite의 검사로 손상을 한 번 더 확인한다. 확인하지 못하면 옮기지 않는다.
 * 기록은 일기 DB와 따로 둔다. 파일을 읽고 쓰므로 [found], [moved], [textsSafe]를 뺀 나머지는 메인 스레드에서 부르지 않는다.
 */
class DamageGuard(
    context: Context,
    private val time: DiaryTime,
    /** 테스트는 검사를 끝내지 못하는 경우를 흉내 낸다. */
    private val inspect: (File) -> Boolean? = ::inspectDiaryFile,
    /** 지금 앱의 `versionCode`. 꺼낼 파일이 있을 때만 묻는다. */
    version: () -> Long = { PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0)) },
) {
    private val main: File = context.getDatabasePath(DiaryDatabase.FILE_NAME)
    private val version by lazy(version)
    private val prefs by lazy { context.getSharedPreferences(RECORD_NAME, Context.MODE_PRIVATE) }

    private val _found = MutableStateFlow(false)

    /** 앱을 쓰는 중에 손상을 발견했다. 다음에 켤 때 파일을 옮기므로 그때까지 DB를 바꾸지 않는다. */
    val found: StateFlow<Boolean> = _found.asStateFlow()

    private val _moved = MutableStateFlow(false)

    /** 손상된 파일을 옮겼고 사용자가 아직 안내를 확인하지 않았다. 앱을 껐다 켜도 남는다. */
    val moved: StateFlow<Boolean> = _moved.asStateFlow()

    /** 따로 보관하지 못한 글. */
    private val unsafe: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 따로 보관하려던 글을 모두 보관했는지. */
    val textsSafe: Boolean get() = unsafe.isEmpty()

    /**
     * 연 파일에 보관한 글을 넣어도 되는지. 보관한 글이 있으면 [prepare]가 파일을 검사하고, 검사를 끝내지 못했으면 `false`다.
     * 손상된 파일에 넣고 보관한 것을 없애면, 다음에 켤 때 글이 그 파일과 함께 치워진다.
     */
    @Volatile
    var canTakeRescued = false
        private set

    // 아래 세 개는 DB를 처음 열 때 차례를 잡고 부른다.

    /** DB를 열기 전에 부른다. 하다 만 이동을 마치고, 지난번에 손상이 드러난 파일이면 확인해서 옮긴다. 못 하면 오류를 던진다. */
    fun prepare() {
        var checked = true
        canTakeRescued = false
        prefs.getString(MOVING_TO, null)?.let(::finishMove)
        if (isMainLost()) {
            // 이대로 열면 SQLite가 남은 -wal을 지운다. 읽어 보지도 않는다.
            move(emptyList())
        } else if (main.exists() && (prefs.getBoolean(SUSPECTED, false) || hasRescued() || isHeaderBroken())) {
            // 보관한 글이 있으면 손상이 드러났던 것이다. 표시를 남기지 못했을 수 있어 글만 보고도 검사한다.
            when (isDamaged()) {
                true -> moveAway()
                false -> record(SUSPECTED to null)
                null -> checked = false
            }
        }
        canTakeRescued = checked
        _moved.value = prefs.getBoolean(UNREAD, false)
    }

    /** 손상인지 알 수 없으면 `null`이다. */
    fun isDamaged(): Boolean? = inspect(main)

    /** 일기로 저장하지 못한 임시 글을 읽을 수 있으면 먼저 보관하고 파일을 옮긴다. */
    fun moveAway() = move(readDrafts())

    /** 쓰는 중에 손상이 드러났다. 어느 스레드에서든 부를 수 있다. */
    fun report() {
        if (_found.value) return
        record(SUSPECTED to true)
        _found.value = true
    }

    /** 안내를 읽었다. */
    fun markRead() {
        _moved.value = false
        record(UNREAD to null, RESULT to null)
    }

    // 옮겨 둔 파일에서 일기 꺼내기(설계 4.8). 파일마다 어디까지 했는지 적는다.

    /** 일기를 다 꺼내지 않은 파일. 없으면 폴더 목록만 보고 끝난다. */
    private fun unsalvaged(): List<String> {
        val names = main.parentFile?.list().orEmpty().filter { it.startsWith(KEPT) }
            .mapTo(sortedSetOf()) { name -> PARTS.first(name::endsWith).let(name::removeSuffix) }
        return if (names.isEmpty()) emptyList() else names.filter { SALVAGED + it !in prefs && it != prefs.getString(MOVING_TO, null) }
    }

    /** 이 버전의 앱이 [name]을 시작했지만 끝내지 못하고 꺼진 횟수. 업데이트하면 다시 센다. */
    private fun tries(name: String): Int = prefs.getString(TRIES + name, null)?.split(':')
        ?.takeIf { it.size == 2 && it[1] == "$version" }?.get(0)?.toIntOrNull() ?: 0

    /** 이번에 꺼낼 파일을 오래된 것부터. 읽다가 거듭 꺼져 그만둔 파일은 뺀다. */
    fun toSalvage(): List<File> = unsalvaged().filter { tries(it) < MAX_TRIES }.map { File(main.parentFile, it) }

    /** 그만두기로 했지만 아직 알리지 않은 파일이 있으면 알리도록 적는다. */
    fun giveUpOverTried() {
        val names = unsalvaged().filter { tries(it) == MAX_TRIES }
        for (name in names) {
            val result = (result() ?: SalvageResult()).copy(isMissing = true)
            // 횟수를 하나 더 올려 두면 다음에는 다시 알리지 않는다.
            if (record(TRIES + name to "${MAX_TRIES + 1}:$version", UNREAD to true, RESULT to result.toJson())) _moved.value = true
        }
    }

    /** [name]을 읽기 시작한다고 적는다. 적지 못했으면 읽지 않는다. 읽다가 앱이 죽는 파일이면 켤 때마다 죽게 된다. */
    fun startSalvage(name: String): Boolean = record(TRIES + name to "${tries(name) + 1}:$version")

    /** 앱이 죽은 것이 아니라 이번에 하지 못한 것이다. 횟수에 넣지 않는다. */
    fun stopSalvage(name: String) {
        if (TRIES + name in prefs) record(TRIES + name to null)
    }

    /** 일기를 넣기 직전에 부른다. 넣자마자 꺼져도 다음에 안내가 나온다. 적지 못했으면 넣지 않는다. */
    fun promiseNotice(): Boolean = prefs.getBoolean(UNREAD, false) || record(UNREAD to true)

    /** [name]은 끝났다. 알릴 것이 있으면 [result]를 함께 적는다. */
    fun finishSalvage(name: String, result: SalvageResult?): Boolean {
        val changes = mutableListOf<Pair<String, Any?>>(SALVAGED + name to true, TRIES + name to null)
        if (result != null) changes += listOf(UNREAD to true, RESULT to result.toJson())
        if (unsalvaged() == listOf(name)) changes += prefs.all.keys.filter { it.startsWith(GONE) }.map { it to null }
        return record(*changes.toTypedArray()).also { if (it && result != null) _moved.value = true }
    }

    /** 아직 확인하지 않은 안내의 개수. 하나도 꺼내지 못했거나 1.0이 남긴 안내면 `null`일 수 있다. */
    fun result(): SalvageResult? = if (!prefs.getBoolean(UNREAD, false)) null else prefs.getString(RESULT, null)?.let { saved ->
        try {
            val json = JSONObject(saved)
            SalvageResult(json.getInt("entries"), json.getInt("trashed"), json.getInt("known"), json.getInt("broken"), json.getBoolean("missing"))
        } catch (e: JSONException) {
            null
        }
    }

    /** 꺼낼 파일이 남아 있는지. 그동안 휴지통의 날을 세면, 저절로 지워진 일기가 그 파일에서 다시 들어온다. */
    fun isSalvageLeft(): Boolean = unsalvaged().any { tries(it) < MAX_TRIES }

    /**
     * 완전히 삭제할 일기를 적는다. 남은 파일에서 다시 들어오지 않게 한다. 그만둔 파일도 업데이트하면 다시 꺼내므로 함께 적는다.
     * 그때 있던 파일의 이름을 적는다. 그 뒤에 백업에서 복구한 같은 일기가 나중에 망가진 파일에 들어 있으면 꺼내야 한다.
     */
    fun markGone(uid: String): Boolean {
        val names = unsalvaged()
        return names.isEmpty() || record(GONE + uid to names.joinToString("/"))
    }

    /** [name]이 남아 있는 동안 완전히 삭제한 일기. */
    fun goneFrom(name: String): Set<String> = prefs.all.filter { (key, value) -> key.startsWith(GONE) && name in "$value".split('/') }
        .keys.mapTo(mutableSetOf()) { it.removePrefix(GONE) }

    // 따로 보관한 글

    private fun hasRescued() = prefs.all.keys.any { it.startsWith(DRAFT) }

    fun rescued(): List<Draft> = prefs.all.keys.filter { it.startsWith(DRAFT) }
        .mapNotNull { rescued(it.removePrefix(DRAFT)) }
        .sortedBy { it.createdAt }

    fun rescued(uid: String): Draft? = prefs.getString(DRAFT + uid, null)?.let { saved ->
        try {
            val json = JSONObject(saved)
            val date = LocalDate.parse(json.getString("date"))
            Draft(uid, date, json.getString("content"), json.getLong("createdAt"), json.getLong("updatedAt"))
        } catch (e: Exception) {
            Log.e(TAG, "보관한 글을 읽지 못함: ${e.javaClass.name}")
            null
        }
    }

    fun rescue(draft: Draft): Boolean =
        record(DRAFT + draft.uid to draft.toJson()).also { if (it) unsafe -= draft.uid else unsafe += draft.uid }

    fun forget(uid: String): Boolean =
        (DRAFT + uid !in prefs || record(DRAFT + uid to null)).also { if (it) unsafe -= uid }

    // 옮기기

    /** 본체 없이 `-wal`이나 `-journal`만 남았는지. 정상으로 쓰는 중에는 이럴 수 없다. */
    private fun isMainLost(): Boolean {
        fun hasText(part: String) = File(main.path + part).length() > 0
        return if (main.exists()) main.length() == 0L && hasText("-wal") else hasText("-wal") || hasText("-journal")
    }

    /**
     * 파일의 맨 앞이 SQLite의 것이 아닌지. 그대로 쓰기용으로 열면 닫을 때 `-wal`이 본체에 합쳐져 원본이 달라지므로 먼저 본다.
     * `-wal`에서 되살아날 수도 있어 손상인지는 [isDamaged]가 정한다.
     */
    private fun isHeaderBroken(): Boolean = try {
        main.length() > 0 && !main.inputStream().use { input -> HEADER.all { input.read() == it.code } }
    } catch (e: IOException) {
        false
    }

    private fun move(drafts: List<Draft>) {
        // 무엇을 하는 중인지 먼저 남겨야 도중에 꺼져도 이어서 한다. 남기지 못하면 옮기지 않는다.
        val name = freeName()
        val changes = drafts.filter { rescued(it.uid) == null }.map { DRAFT + it.uid to it.toJson() }
        // 앞의 안내에 적은 일기는 지금 옮기는 파일에 들어 있다. 거기서 다시 꺼내 센다.
        if (!record(MOVING_TO to name, UNREAD to true, RESULT to null, *changes.toTypedArray())) throw IOException("손상된 파일을 옮긴다고 기록하지 못함")
        finishMove(name)
    }

    private fun finishMove(name: String) {
        val kept = File(main.parentFile, name)
        // 둘 다 있으면 이동은 지난번에 끝났고 지금 본체는 그 뒤에 만든 새 파일이다.
        if (!(kept.exists() && main.exists())) {
            if (!kept.exists() && !main.exists()) Files.createFile(main.toPath())
            for (part in PARTS) {
                val from = File(main.path + part)
                // 같은 이름이 있으면 덮어쓰지 않고 오류를 낸다.
                if (from.exists()) Files.move(from.toPath(), File(kept.path + part).toPath())
            }
            syncFolder()
            Log.w(TAG, "손상된 일기 파일을 옮김")
            // 기록하지 못해도 다음에 켤 때 위에서 이미 끝난 이동인 것을 안다.
            record(MOVING_TO to null, SUSPECTED to null)
        } else {
            // 손상 표시가 있으면 새 파일의 것일 수 있다. 지우지 않고 검사하게 둔다.
            record(MOVING_TO to null)
        }
    }

    /** 먼저 보관한 파일과 겹치지 않는 이름. */
    private fun freeName(): String {
        val first = KEPT + NAME_TIME.withZone(time.zone()).format(Instant.ofEpochMilli(time.now()))
        return generateSequence(1) { it + 1 }.map { if (it == 1) first else "$first-$it" }
            .first { name -> PARTS.none { File(main.parentFile, name + it).exists() } }
    }

    /** 전원이 갑자기 꺼져도 바뀐 이름이 남게 한다. 못 해도 이름은 이미 바뀌었다. */
    private fun syncFolder() {
        try {
            val folder = Os.open(checkNotNull(main.parent), OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(folder)
            } finally {
                Os.close(folder)
            }
        } catch (e: Exception) {
            Log.w(TAG, "폴더를 디스크에 맞추지 못함", e)
        }
    }

    private fun readDrafts(): List<Draft> {
        val drafts = mutableListOf<Draft>()
        try {
            readOnly(main) { db ->
                db.rawQuery("SELECT uid, date, content, createdAt, updatedAt FROM drafts", null).use {
                    while (it.moveToNext()) {
                        val uid = it.getString(0)
                        val (createdAt, editedAt) = entryTimes(db, uid) ?: (it.getLong(3) to Long.MIN_VALUE)
                        // 폰 시계가 뒤로 갔었어도, 나중에 이 파일에서 꺼낸 옛 글이 쓰던 글을 덮어쓰지 않게 한다.
                        val updatedAt = maxOf(it.getLong(4), editedAt + 1)
                        drafts += Draft(uid, LocalDate.parse(it.getString(1)), it.getString(2), createdAt, updatedAt)
                    }
                }
            }
        } catch (e: RuntimeException) {
            // 깨진 곳 앞까지 읽은 것은 쓴다.
            Log.w(TAG, "손상된 파일의 임시 글을 다 읽지 못함: ${e.javaClass.name}")
        }
        return drafts
    }

    /** 고치던 일기를 처음 쓴 시각과 마지막으로 고친 시각. 새 파일에는 그 일기가 없으므로 글과 함께 가져간다. 새 일기이거나 읽지 못하면 `null`이다. */
    private fun entryTimes(db: SQLiteDatabase, uid: String): Pair<Long, Long>? =
        // 인덱스가 망가졌으면 인덱스 없이 찾는다. 예전 SQLite는 NOT INDEXED를 써도 이 인덱스를 쓴다.
        listOf("uid", "+uid").firstNotNullOfOrNull { key ->
            try {
                db.rawQuery("SELECT createdAt, updatedAt FROM entries WHERE $key = ?", arrayOf(uid))
                    .use { if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else null }
                    // 망가진 시각을 물려주면 그 일기를 백업하거나 고칠 수 없게 된다.
                    ?.takeIf { (createdAt, updatedAt) -> createdAt in TIMES && updatedAt in TIMES }
            } catch (e: SQLiteException) {
                null
            }
        }

    /** 한꺼번에 기록하고 파일에 다 쓸 때까지 기다린다. `null`은 기록을 없앤다. 실패하면 메모리의 값도 되돌려 파일과 어긋나지 않게 한다. */
    @Synchronized
    private fun record(vararg changes: Pair<String, Any?>): Boolean {
        val before = prefs.all
        if (write(changes.asList())) return true
        write(changes.map { (key, _) -> key to before[key] })
        return false
    }

    private fun write(changes: List<Pair<String, Any?>>): Boolean {
        val edit = prefs.edit()
        for ((key, value) in changes) {
            when (value) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                else -> edit.putString(key, value as String)
            }
        }
        return edit.commit()
    }

    companion object {
        const val RECORD_NAME = "damage"
        private const val TAG = "Diary"
        private const val MOVING_TO = "moving_to"
        private const val SUSPECTED = "suspected"
        private const val UNREAD = "unread"
        private const val DRAFT = "draft."
        private const val RESULT = "result"
        private const val SALVAGED = "salvaged."
        private const val TRIES = "tries."
        private const val GONE = "gone."
        private const val KEPT = "damaged-"

        /** 시작한 기록만 이만큼 남으면 그 파일을 읽다가 앱이 죽는 것으로 본다. */
        private const val MAX_TRIES = 3
        private const val HEADER = "SQLite format 3\u0000"
        private val NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        /** 기록 파일의 형식이 어떤 글자도 바꾸지 못하도록 ASCII만 남긴다. */
        private fun Draft.toJson(): String {
            val json = JSONObject()
                .put("date", date.toString())
                .put("content", content)
                .put("createdAt", createdAt)
                .put("updatedAt", updatedAt)
                .toString()
            return buildString(json.length) {
                for (char in json) if (char in ' '..'~') append(char) else append("\\u%04x".format(char.code))
            }
        }
    }
}

/** SQLite가 파일 전체를 검사한다. 파일을 읽지 못하는 등 손상인지 알 수 없으면 `null`이다. */
private fun inspectDiaryFile(file: File): Boolean? = try {
    readOnly(file) { db -> db.rawQuery("PRAGMA integrity_check(1)", null).use { !it.moveToFirst() || it.getString(0) != "ok" } }
} catch (e: SQLiteDatabaseCorruptException) {
    true
} catch (e: SQLiteException) {
    Log.e("Diary", "일기 파일을 검사하지 못함", e)
    null
}

/** 읽기 전용으로 열어 본체와 `-wal`의 내용이 바뀌지 않게 한다. 기본 손상 처리는 파일을 지우므로 꼭 바꿔 넣는다. */
internal inline fun <T> readOnly(file: File, block: (SQLiteDatabase) -> T): T =
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) { }.use(block)

/** 저장 공간 부족, 잠김, 입출력 오류, 권한, 높은 DB 버전, 마이그레이션 실패는 여기에 들지 않는다. */
fun Throwable.isDamage(): Boolean = generateSequence(this) { it.cause }.take(20).any { it is SQLiteDatabaseCorruptException }

/**
 * 기본 설정은 DB 파일이 손상되면 파일을 지우고 오류 없이 빈 DB를 연다. 일기가 모두 사라지는 것과 같다.
 * androidx.sqlite 2.6.2에서 파일을 지우는 길은 아래의 두 가지다. 둘 다 막고 [DamageGuard]가 옮긴다.
 * - 손상을 알리는 콜백의 기본 동작: [OpenHelper.Watch]에서 알리기만 한다.
 * - 열기가 거듭 실패하면 지우고 새로 만들기: `allowDataLossOnRecovery(false)`. 기본값도 `false`지만 바뀌지 않게 적는다.
 */
internal class KeepDamagedFileFactory(private val guard: DamageGuard) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        OpenHelper(configuration, guard)
}

private class OpenHelper(
    private val configuration: SupportSQLiteOpenHelper.Configuration,
    private val guard: DamageGuard,
) : SupportSQLiteOpenHelper {
    /** 한 번 열린 뒤에는 바꾸지 않는다. */
    @Volatile
    private var opened: SupportSQLiteOpenHelper? = null
    private var writeAhead = false

    override val databaseName: String? get() = configuration.name

    override val writableDatabase: SupportSQLiteDatabase get() = open { it.writableDatabase }

    override val readableDatabase: SupportSQLiteDatabase get() = open { it.readableDatabase }

    @Synchronized
    override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
        writeAhead = enabled
        opened?.setWriteAheadLoggingEnabled(enabled)
    }

    @Synchronized
    override fun close() {
        opened?.close()
    }

    private fun open(get: (SupportSQLiteOpenHelper) -> SupportSQLiteDatabase): SupportSQLiteDatabase =
        opened?.let(get) ?: synchronized(this) { opened?.let(get) ?: openFirst(get) }

    private fun openFirst(get: (SupportSQLiteOpenHelper) -> SupportSQLiteDatabase): SupportSQLiteDatabase {
        try {
            guard.prepare()
        } catch (e: IOException) {
            throw SQLiteException("손상된 일기 파일을 옮기지 못함", e)
        }
        try {
            return tryOpen(get)
        } catch (e: Exception) {
            if (!e.isDamage() || guard.isDamaged() != true) throw e
            Log.e("Diary", "일기 파일이 손상됨", e)
        }
        try {
            guard.moveAway()
            guard.prepare()
        } catch (e: IOException) {
            throw SQLiteException("손상된 일기 파일을 옮기지 못함", e)
        }
        return tryOpen(get)
    }

    /** 열지 못하면 연결을 모두 닫고 오류를 던진다. */
    private fun tryOpen(get: (SupportSQLiteOpenHelper) -> SupportSQLiteDatabase): SupportSQLiteDatabase {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(Watch(configuration.callback))
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build(),
        )
        helper.setWriteAheadLoggingEnabled(writeAhead)
        try {
            return get(helper).also { opened = helper }
        } catch (e: Exception) {
            helper.close()
            throw e
        }
    }

    private inner class Watch(private val room: SupportSQLiteOpenHelper.Callback) :
        SupportSQLiteOpenHelper.Callback(room.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

        override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            room.onUpgrade(db, oldVersion, newVersion)

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            room.onDowngrade(db, oldVersion, newVersion)

        override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

        override fun onCorruption(db: SupportSQLiteDatabase) {
            // 여는 중이면 [openFirst]가 오류를 받아 처리한다.
            if (opened != null) guard.report()
        }
    }
}
