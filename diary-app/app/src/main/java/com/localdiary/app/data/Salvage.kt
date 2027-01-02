package com.localdiary.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** 망가진 일기 파일에 대한 안내(설계 1.10). */
sealed interface DamageNotice {
    /** 아직 꺼내는 중이다. 끝나면 결과를 다시 알린다. */
    data object Working : DamageNotice

    /** 저장 공간 부족 등으로 이번에는 하지 못했다. 다음에 켤 때 다시 한다. */
    data object NotNow : DamageNotice

    data class Done(val result: SalvageResult) : DamageNotice
}

/** 꺼내는 일의 단계. 테스트가 그 자리에서 꺼지거나 실패하는 것을 흉내 낸다. */
enum class SalvageStep { COPYING, READING, MERGED }

/**
 * 옮겨 둔 망가진 파일에서 읽을 수 있는 일기를 꺼내 새 파일에 합친다(R28, 설계 4.8).
 * 원본은 복사할 때 읽기만 하고, 읽기는 모두 사본으로 한다. SQLite는 읽기 전용으로 열어도 옆에 파일을 만들거나 바꿀 수 있다.
 * 앱 범위에 하나만 두고 메인 스레드에서만 부른다. 화면이 닫혀도 끝까지 간다.
 */
class Salvage(
    private val context: Context,
    private val store: DiaryStore,
    private val damage: DamageGuard,
    private val time: DiaryTime,
    private val onStep: suspend (SalvageStep) -> Unit = {},
    private val nanoTime: () -> Long = System::nanoTime,
    private val batchLength: Int = BATCH_LENGTH,
) {
    private val folder get() = File(context.noBackupFilesDir, FOLDER)

    @Volatile
    private var job: Job? = null

    /** 꺼낼 파일이 있어 일하는 중이다. */
    var isWorking = false
        private set

    private var isWorkingRead = false
    private var hasFailed = false

    private val telling = Mutex()
    private val _notice = MutableStateFlow<DamageNotice?>(null)

    /** 사용자가 아직 확인하지 않은 안내. */
    val notice: StateFlow<DamageNotice?> = _notice.asStateFlow()

    init {
        // 일기 파일을 처음에 열지 못했다가 나중에 열면서 옮겼으면, 꺼내는 일도 그때 한다.
        store.scope.launch { damage.moved.collect { moved -> if (moved && job?.isActive == false) start() else tell() } }
    }

    /** 새 일기 파일을 열고 남은 글을 저장한 뒤에 부른다. 꺼낼 파일이 없으면 폴더 목록만 보고 끝난다. 하고 있으면 그 일을 돌려준다. */
    fun start(): Job = job?.takeIf { it.isActive } ?: store.scope.launch { work() }.also { job = it }

    /** 하고 있으면 끝나기를 기다린다. */
    suspend fun await() {
        job?.join()
    }

    /** [read]를 읽고 닫았다. 그 사이에 안내가 바뀌었으면 바뀐 것은 아직 읽지 않은 것이다. */
    fun dismiss(read: DamageNotice) {
        if (read != notice.value) return
        when (read) {
            DamageNotice.Working -> isWorkingRead = true
            DamageNotice.NotNow -> hasFailed = false
            is DamageNotice.Done -> {
                _notice.value = null
                store.scope.launch { withContext(Dispatchers.IO) { damage.markRead() } }
                return
            }
        }
        store.scope.launch { tell() }
    }

    /** 안내를 지금에 맞춘다. 차례대로 해야 먼저 읽은 옛 기록이 나중 것을 덮지 않는다. */
    private suspend fun tell() = telling.withLock {
        val moved = damage.moved.value
        val (result, isLeft) = if (moved) withContext(Dispatchers.IO) { damage.result() to damage.isSalvageLeft() } else null to false
        _notice.value = when {
            isWorking -> DamageNotice.Working.takeIf { moved && !isWorkingRead }
            hasFailed -> DamageNotice.NotNow
            // 결과 없이 파일이 남아 있으면 아직 읽어 보지 않은 것이다. 읽지 못했다고 알리지 않는다.
            !damage.moved.value || result == null && isLeft -> null
            else -> DamageNotice.Done(result ?: SalvageResult())
        }
    }

    private suspend fun work() {
        val files = withContext(Dispatchers.IO) {
            damage.giveUpOverTried()
            // 할 일이 없는데 사본이 있으면 읽다가, 또는 끝났다고 기록한 직후에 꺼지면서 남은 것이다.
            damage.toSalvage().also { if (it.isEmpty()) clear() }
        }
        hasFailed = false
        if (files.isNotEmpty()) {
            isWorking = true
            isWorkingRead = false
            tell()
            hasFailed = !withContext(Dispatchers.IO) { salvageAll(files) }
            isWorking = false
        }
        tell()
    }

    /** 하나라도 이번에 하지 못했으면 `false`다. */
    private suspend fun salvageAll(files: List<File>): Boolean {
        val before = damage.result() ?: SalvageResult()
        // 여러 파일에 같은 일기가 있어도 한 번만 센다.
        var told = emptyMap<String, Found>()
        var isMissing = false
        var isAllDone = true
        for (file in files) {
            val isDone = try {
                val (found, hasMissing) = salvage(file)
                // 이미 확인한 1.0의 파일에서 새로 들어온 것이 없으면 알리지 않는다.
                if (damage.moved.value || found.values.any { it.isNew }) {
                    val all = told + found.mapValues { (uid, one) -> told[uid]?.and(one) ?: one }
                    damage.finishSalvage(file.name, before + all.values.count(isMissing || hasMissing)).also { isFinished ->
                        if (isFinished) {
                            told = all
                            isMissing = isMissing || hasMissing
                        }
                    }
                } else {
                    damage.finishSalvage(file.name, null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } catch (e: OutOfMemoryError) {
                failed(e)
            }
            // 사본을 먼저 지워야 공간이 모자랄 때도 기록할 수 있다.
            clear()
            if (!isDone) {
                damage.stopSalvage(file.name)
                isAllDone = false
            }
        }
        return isAllDone
    }

    private fun failed(e: Throwable): Boolean {
        // 파일 오류의 메시지에는 파일 이름이 들어 있다.
        Log.e("Diary", "망가진 파일에서 일기를 꺼내지 못함: ${e.javaClass.name}")
        return false
    }

    /** 일기 하나의 결과. */
    private class Found(val wasHere: Boolean, val isTrashed: Boolean, val isBroken: Boolean, val isNew: Boolean) {
        /** 뒤에 같은 일기를 또 만났다. 지금 상태는 뒤의 것이고, 처음 넣은 것이 이번이면 이미 있던 일기가 아니다. */
        fun and(next: Found) = Found(wasHere, next.isTrashed, isBroken || next.isBroken, isNew || next.isNew)
    }

    private fun Collection<Found>.count(isMissing: Boolean) = SalvageResult(
        entries = count { !it.isTrashed },
        trashed = count { it.isTrashed },
        known = count { it.wasHere },
        broken = count { it.isBroken },
        isMissing = isMissing,
    )

    private operator fun SalvageResult.plus(more: SalvageResult) = SalvageResult(
        entries + more.entries, trashed + more.trashed, known + more.known, broken + more.broken, isMissing || more.isMissing,
    )

    private suspend fun salvage(file: File): Pair<Map<String, Found>, Boolean> {
        val found = LinkedHashMap<String, Found>()
        val until = nanoTime() + MAX_NANOS
        val reader = DamagedReader(
            name = file.name,
            modifiedAt = PARTS.maxOf { File(file.path + it).lastModified() },
            zone = time.zone(),
            isTimeUp = { nanoTime() > until },
            batchLength = batchLength,
            beforeRow = { onStep(SalvageStep.READING) },
        ) { entries ->
            val merged = store.mergeSalvaged(file.name, entries) ?: throw IOException("합치지 못함")
            val broken = entries.filter { it.isBroken }.mapTo(mutableSetOf()) { it.entry.uid }
            for ((uid, one) in merged) {
                val next = Found(one.wasHere, one.isTrashed, uid in broken, one.change != Change.NONE)
                found[uid] = found[uid]?.and(next) ?: next
            }
        }
        // 복사하다가는 앱이 죽지 않으므로 그 뒤부터 횟수를 센다. 공간이 없어 거듭 실패한 것이 그만둘 까닭이 되지 않는다.
        val copy = copy(file)
        if (!damage.startSalvage(file.name)) throw IOException("시작한다고 기록하지 못함")
        // 본체가 비었는데 그대로 열면 SQLite가 사본의 -wal을 지운다.
        if (copy.length() > 0) read(copy, reader)
        if (!reader.hasEntries) {
            reader.expectMissing()
            copy(file)
            replaceFirstPage(copy)
            read(copy, reader)
        }
        reader.finish()
        onStep(SalvageStep.MERGED)
        return found to reader.isMissing
    }

    private suspend fun read(copy: File, reader: DamagedReader) {
        try {
            readOnly(copy) { reader.read(it) }
        } catch (e: SQLiteException) {
            // 열 수 없게 망가졌다. 읽는 중에 난 손상은 reader가 처리한다.
            if (!e.isUnreadable()) throw e
        }
    }

    /** 사본을 새로 만든다. 꺼지면서 남은 사본이 있으면 지운다. */
    private suspend fun copy(file: File): File {
        clear()
        if (!folder.mkdirs()) throw IOException("작업 폴더를 만들지 못함")
        onStep(SalvageStep.COPYING)
        val copy = File(folder, "copy.db")
        // -shm은 SQLite가 다시 만든다.
        for (part in listOf("", "-wal", "-journal")) {
            val from = File(file.path + part)
            if (from.exists()) from.inputStream().use { input -> File(copy.path + part).outputStream().use(input::copyTo) }
        }
        rollBack(copy)
        return copy
    }

    /** 하다 만 쓰기가 `-journal`에 남았으면 되돌린다. 쓰기용으로 열어야 한다. 되돌리지 못해도 있는 그대로 읽는다. */
    private fun rollBack(copy: File) {
        val journal = File(copy.path + "-journal")
        if (!journal.exists()) return
        try {
            val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
            SQLiteDatabase.openDatabase(copy.path, null, flags) { }.use { db ->
                db.rawQuery("SELECT COUNT(*) FROM sqlite_master", null).use { it.moveToFirst() }
            }
        } catch (e: SQLiteException) {
            Log.w("Diary", "하다 만 쓰기를 되돌리지 못함: ${e.javaClass.name}")
        }
        journal.delete()
    }

    /**
     * 첫 페이지에는 머리글과 표의 위치가 있어 여기만 망가져도 열리지 않는다. 같은 방법으로 만든 빈 DB의 것으로 바꾼다.
     * 표의 위치가 달랐더라도 행 검사에서 걸러진다.
     */
    private fun replaceFirstPage(copy: File) {
        val blank = File(folder, "blank.db")
        DiaryDatabase.createBlank(context, blank)
        val page = blank.inputStream().use { input ->
            val start = ByteArray(HEADER_SIZE).also { if (input.read(it) != it.size) throw IOException("빈 DB가 너무 짧음") }
            // 65,536은 두 바이트에 적을 수 없어 1로 적는다.
            val size = ((start[16].toInt() and 0xFF) shl 8 or (start[17].toInt() and 0xFF)).let { if (it == 1) 65_536 else it }
            val rest = ByteArray(size - start.size)
            var read = 0
            while (read < rest.size) read += input.read(rest, read, rest.size - read).also { if (it < 0) throw IOException("빈 DB가 너무 짧음") }
            start + rest
        }
        // -wal이 있으면 읽게 한다.
        page.fill(2, 18, 20)
        // 파일의 크기를 0으로 두면 실제 크기를 쓰므로 뒤가 잘린 파일도 열린다. 그 뒤는 빈 페이지의 정보다.
        page.fill(0, 28, 40)
        RandomAccessFile(copy, "rw").use { it.write(page) }
    }

    private fun clear() {
        if (folder.exists() && !folder.deleteRecursively()) Log.w("Diary", "사본을 지우지 못함")
    }

    companion object {
        const val FOLDER = "salvage"

        /** 시작 화면이 기다리는 시간(D35). */
        const val WAIT_MILLIS = 10_000L

        /** 이보다 오래 걸리면 빈 화면 대신 꺼내는 중이라고 알린다. */
        const val QUIET_MILLIS = 500L

        /** 파일 하나를 읽는 시간. */
        const val MAX_NANOS = 5 * 60 * 1_000_000_000L

        private const val HEADER_SIZE = 100

        /** 메모리에서 16MB인 글자 수. */
        private const val BATCH_LENGTH = 8 * 1024 * 1024
    }
}
