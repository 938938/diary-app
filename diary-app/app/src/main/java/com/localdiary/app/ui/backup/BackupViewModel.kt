package com.localdiary.app.ui.backup

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.R
import com.localdiary.app.data.Backup
import com.localdiary.app.data.BackupState
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.EntryCount
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ShareCopies
import com.localdiary.app.diaryApp
import com.localdiary.app.ui.Notices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.io.File

sealed interface BackupInfo {
    data object Loading : BackupInfo

    data class Loaded(val count: EntryCount, val lastBackupAt: Long?) : BackupInfo

    /** 일기를 읽지 못했다. 비어 있는 것과 구분한다. */
    data object Failed : BackupInfo
}

/** 진행 상태와 결과는 화면이 닫혀도 남도록 [Backup]에 있다. */
class BackupViewModel(
    private val backup: Backup,
    store: DiaryStore,
    settings: Settings,
    val time: DiaryTime,
    private val copies: ShareCopies,
    private val notices: Notices,
) : ViewModel() {
    val state: StateFlow<BackupState> = backup.state

    /** 백업이 끝나면 마지막 백업 날짜도 다시 읽는다. */
    val info: StateFlow<BackupInfo> = combine<EntryCount, BackupState, BackupInfo>(store.watchCount(), backup.state) { count, _ ->
        BackupInfo.Loaded(count, settings.lastBackupAt())
    }
        .catch { emit(BackupInfo.Failed) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BackupInfo.Loading)

    fun backUp(to: Uri) = backup.backUp(to)

    fun check(from: Uri) = backup.check(from)

    fun restore() = backup.restore()

    fun dismiss() = backup.dismiss()

    fun tellNoPicker() = notices.error(R.string.no_file_picker)

    /** 다른 앱에 넘길 [copy]의 주소. 없어졌으면 알리고 `null`이다. */
    fun uriOf(copy: File): Uri? = copies.uriOf(copy).also { if (it == null) notices.error(R.string.share_gone) }

    fun tellNoReceiver() = notices.error(R.string.share_no_app)

    companion object {
        val Factory = viewModelFactory {
            initializer {
                with(diaryApp) { BackupViewModel(backup, store, settings, time, copies, notices) }
            }
        }
    }
}
