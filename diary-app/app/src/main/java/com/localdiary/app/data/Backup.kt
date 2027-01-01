package com.localdiary.app.data

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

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

sealed interface BackupState {
    data object Idle : BackupState

    data class Working(val restoring: Boolean) : BackupState

    data class BackedUp(val count: EntryCount) : BackupState

    data object BackupFailed : BackupState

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
    private val time: DiaryTime,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    fun backUp(to: Uri) = work(restoring = false, onFailure = { BackupState.BackupFailed }) { makeBackup(to) }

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
        work(restoring = true, onFailure = { BackupState.RestoreFailed(RestoreFailure.NotSaved) }) {
            val result = store.merge(checked.entries)
            if (result == null) BackupState.RestoreFailed(RestoreFailure.NotSaved) else BackupState.Restored(result)
        }
    }

    /** 묻는 창을 닫았거나 결과를 보고 화면을 나갔다. 하고 있는 일은 멈추지 않는다. */
    fun dismiss() {
        if (_state.value !is BackupState.Working) _state.value = BackupState.Idle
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
        val exportedAt = time.now()
        val out = ByteArrayOutputStream()
        val writer = BackupWriter(out, exportedAt)
        val written = mutableListOf<Written>()
        var trashed = 0
        store.exportEntries { entry ->
            val saved = with(entry) { BackupEntry(uid, date, content, createdAt, updatedAt, trashDaysLeft != null) }
            writer.add(saved)
            written += Written(saved.uid, saved.updatedAt, saved.hashCode())
            if (saved.trashed) trashed++
        }
        writer.finish()
        // 빈 백업으로 좋은 백업 파일을 덮어쓰지 않는다(D12).
        check(written.isNotEmpty())
        val bytes = out.toByteArray()
        // 복구할 때와 같은 방법으로 먼저 읽어 본다. 되돌릴 수 없는 백업이면 고른 파일을 건드리기 전에 그만둔다.
        var read = 0
        readBackup(bytes.inputStream()) { check(written[read++].hash == it.hashCode()) }
        check(read == written.size)

        files.openWrite(to).use { it.write(bytes) }
        // 바이트가 모두 같으면 일기의 수도 위에서 확인한 것과 같다.
        check(files.openRead(to).use { it.hasExactly(bytes) })

        store.markBackedUp(written.associate { it.uid to it.updatedAt })
        settings.recordLastBackup(exportedAt)
        return BackupState.BackedUp(EntryCount(written.size - trashed, trashed))
    }

    private class Written(val uid: String, val updatedAt: Long, val hash: Int)
}

private fun InputStream.hasExactly(expected: ByteArray): Boolean {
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
