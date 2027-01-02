package com.localdiary.app.data

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate

/** 사용자가 고른 파일을 여닫는다. 테스트는 중간에 실패하는 저장소 앱을 흉내 낸다. */
interface BackupFiles {
    /** 있던 내용을 비우고 연다. */
    fun openWrite(file: Uri): OutputStream

    fun openRead(file: Uri): InputStream
}

class DeviceBackupFiles(private val resolver: ContentResolver) : BackupFiles {
    // "w"만 쓰면 짧은 백업으로 긴 파일을 덮어쓸 때 뒤에 예전 내용이 남는다.
    override fun openWrite(file: Uri): OutputStream = resolver.openOutputStream(file, "wt") ?: throw FileNotFoundException()

    override fun openRead(file: Uri): InputStream = resolver.openInputStream(file) ?: throw FileNotFoundException()
}

/** 휴지통에 없는 일기와 휴지통에 있는 일기의 수. */
data class EntryCount(val entries: Int, val trashed: Int) {
    val isEmpty: Boolean get() = entries + trashed == 0
}

/** 복구한 결과(설계 5장). 네 수를 더하면 파일에 든 일기의 수다. */
data class MergeResult(val added: Int = 0, val updated: Int = 0, val revived: Int = 0, val unchanged: Int = 0)

/** 백업하지 못한 이유. */
sealed interface BackupFailure {
    /** 쓰거나 확인하지 못했다. 다시 하면 될 수 있다. */
    data object Unknown : BackupFailure

    /** 이 날짜의 일기를 되돌릴 수 있게 적지 못했다. 그 일기를 고치기 전에는 다시 해도 안 된다. */
    data class BadEntry(val date: LocalDate, val trashed: Boolean) : BackupFailure

    /** 일기 파일이 손상되어 일기를 읽지 못했다. 고른 파일은 건드리지 않았다. */
    data object DiaryDamaged : BackupFailure

    /** 파일 하나의 한도를 넘었다. */
    data object TooLarge : BackupFailure
}

private class BackupBlocked(val reason: BackupFailure) : Exception()

sealed interface BackupState {
    data object Idle : BackupState

    data class Working(val restoring: Boolean) : BackupState

    /** [toShare]는 다른 앱으로 보낼 사본이다(R32). 만들지 못했으면 `null`이고, 그래도 백업은 성공이다. */
    data class BackedUp(val count: EntryCount, val toShare: File?) : BackupState

    data class BackupFailed(val reason: BackupFailure) : BackupState

    /** 파일 검사를 마치고 합쳐도 되는지 묻는 중. 아직 아무것도 바꾸지 않았다. */
    class Confirm(val exportedAt: Long?, val count: EntryCount, internal val entries: List<BackupEntry>) : BackupState

    data class Restored(val result: MergeResult) : BackupState

    data class RestoreFailed(val reason: RestoreFailure) : BackupState
}

/**
 * 백업과 복구(R2). 화면이 닫혀도 끝까지 가고 결과가 남도록 앱 범위에 하나만 둔다. 메인 스레드에서만 부른다.
 * 저장소 앱의 오류에는 파일 이름이 들어 있어, 로그에는 오류의 종류만 남긴다.
 */
class Backup(
    private val store: DiaryStore,
    private val settings: Settings,
    private val files: BackupFiles,
    private val copies: ShareCopies,
    private val time: DiaryTime,
    private val scope: CoroutineScope,
    /** 만드는 파일의 가장 큰 크기. 복구가 받는 [MAX_BACKUP_BYTES]를 넘으면 안 된다. */
    private val maxBytes: Long = MAX_BACKUP_BYTES,
    /** 망가진 파일에서 일기를 꺼내는 일이 끝나기를 기다린다. 거의 빈 백업으로 예전 백업을 덮어쓰지 않게 한다. */
    private val awaitSalvage: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    fun backUp(to: Uri) = work(
        restoring = false,
        onFailure = { e ->
            BackupState.BackupFailed(
                when (e) {
                    is BackupBlocked -> e.reason
                    is OutOfMemoryError -> BackupFailure.TooLarge
                    else -> if (e.isDamage()) BackupFailure.DiaryDamaged else BackupFailure.Unknown
                },
            )
        },
    ) { makeBackup(to) }

    /** 파일을 끝까지 검사하고 합쳐도 되는지 묻는다. */
    fun check(from: Uri) = work(
        restoring = true,
        onFailure = { e ->
            BackupState.RestoreFailed(
                when (e) {
                    is BackupRejected -> e.reason
                    is OutOfMemoryError -> RestoreFailure.TooLarge
                    else -> RestoreFailure.CannotOpen
                },
            )
        },
    ) {
        val entries = mutableListOf<BackupEntry>()
        val exportedAt = files.openRead(from).use { input -> readBackup(input) { entries += it } }
        val trashed = entries.count { it.trashed }
        BackupState.Confirm(exportedAt, EntryCount(entries.size - trashed, trashed), entries)
    }

    /** 묻는 창에서 합치기로 했다. */
    fun restore() {
        val checked = _state.value as? BackupState.Confirm ?: return
        // 누른 순간에 차례를 잡는다. 그 전에 다른 화면으로 가서 연 일기는 합치기 전의 글이라, 저장하면 복구한 더 최신 글을 덮어쓴다.
        val merging = scope.async(start = CoroutineStart.UNDISPATCHED) { store.merge(checked.entries) }
        work(restoring = true, onFailure = { BackupState.RestoreFailed(RestoreFailure.NotSaved) }) {
            val result = merging.await()
            when {
                result != null -> BackupState.Restored(result)
                store.isDamaged -> BackupState.RestoreFailed(RestoreFailure.DiaryDamaged)
                else -> BackupState.RestoreFailed(RestoreFailure.NotSaved)
            }
        }
    }

    /** 묻는 창을 닫았거나 결과를 보고 화면을 나갔다. 하고 있는 일은 멈추지 않는다. */
    fun dismiss() {
        if (_state.value !is BackupState.Working) _state.value = BackupState.Idle
    }

    /** 백업한 결과와 보낼 사본만 잊는다. 그 뒤에 쓴 일기가 빠진 사본을 새 백업인 줄 알고 보내지 않게 한다. 실패는 아직 못 봤을 수 있어 남긴다. */
    fun forgetBackedUp() {
        if (_state.value is BackupState.BackedUp) _state.value = BackupState.Idle
    }

    /** 두 일이 겹치지 않게 한다. */
    private fun work(restoring: Boolean, onFailure: (Throwable) -> BackupState, block: suspend () -> BackupState) {
        if (_state.value is BackupState.Working) return
        _state.value = BackupState.Working(restoring)
        scope.launch {
            _state.value = try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) {
                failed(e, onFailure)
            } catch (e: OutOfMemoryError) {
                failed(e, onFailure)
            }
        }
    }

    private fun failed(e: Throwable, onFailure: (Throwable) -> BackupState): BackupState {
        Log.e("Diary", "백업이나 복구 실패: ${e.javaClass.name}")
        return onFailure(e)
    }

    private suspend fun makeBackup(to: Uri): BackupState {
        awaitSalvage()
        val exportedAt = time.now()
        val out = LimitedBytes(maxBytes)
        val writer = BackupWriter(out, exportedAt)
        val written = mutableListOf<Written>()
        store.exportEntries { entry ->
            val saved = with(entry) { BackupEntry(uid, date, content, createdAt, updatedAt, trashDaysLeft != null) }
            writer.add(saved)
            written += Written(saved.uid, saved.updatedAt, saved.date, saved.trashed, saved.hashCode())
        }
        writer.finish()
        // 빈 백업으로 좋은 백업 파일을 덮어쓰지 않는다(D12).
        check(written.isNotEmpty())
        val bytes = out.toByteArray()
        // 복구할 때와 같은 방법으로 먼저 읽어 본다. 되돌릴 수 없는 백업이면 고른 파일을 건드리기 전에 그만둔다.
        readBack(bytes, written)

        files.openWrite(to).use { it.write(bytes) }
        // 바이트가 모두 같으면 일기의 수도 위에서 확인한 것과 같다.
        check(files.openRead(to).use { it.hasExactly(bytes) })

        store.markBackedUp(written.associate { it.uid to it.updatedAt })
        settings.recordLastBackup(exportedAt)
        val trashed = written.count { it.trashed }
        // 확인하고 기록하는 일을 모두 마친 뒤에 만든다. 여기서 실패해도 백업은 성공이다.
        return BackupState.BackedUp(EntryCount(written.size - trashed, trashed), copies.make(bytes, exportedAt))
    }

    /** 문제가 있으면 어느 일기 때문인지 알 수 있게 던진다. */
    private fun readBack(bytes: ByteArray, written: List<Written>) {
        var read = 0
        try {
            readBackup(bytes.inputStream()) { entry ->
                val expected = written[read++]
                if (expected.hash != entry.hashCode()) throw expected.problem()
            }
        } catch (e: BackupRejected) {
            throw (e.reason as? RestoreFailure.BadEntry)?.let { written[it.number - 1].problem() } ?: e
        }
        check(read == written.size)
    }

    private class Written(val uid: String, val updatedAt: Long, val date: LocalDate, val trashed: Boolean, val hash: Int) {
        fun problem() = BackupBlocked(BackupFailure.BadEntry(date, trashed))
    }
}

/** 한도를 넘으면 메모리를 더 쓰지 않고 그만둔다. */
private class LimitedBytes(private val limit: Long) : ByteArrayOutputStream() {
    override fun write(byte: Int) {
        check(1)
        super.write(byte)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        check(length)
        super.write(bytes, offset, length)
    }

    private fun check(more: Int) {
        if (size().toLong() + more > limit) throw BackupBlocked(BackupFailure.TooLarge)
    }
}

internal fun InputStream.hasExactly(expected: ByteArray): Boolean {
    val buffer = ByteArray(64 * 1024)
    var position = 0
    while (true) {
        val read = read(buffer)
        if (read < 0) return position == expected.size
        if (read > expected.size - position) return false
        for (i in 0 until read) if (buffer[i] != expected[position + i]) return false
        position += read
    }
}
