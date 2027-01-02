package com.localdiary.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.data.Backup
import com.localdiary.app.data.DamageGuard
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.Salvage
import com.localdiary.app.data.ShareCopies
import com.localdiary.app.ui.Notices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 앱을 열 때 할 일. 쓰다 만 글을 일기로 저장하고, 망가져 옮겨 둔 파일이 있으면 일기를 꺼낸 뒤에 화면을 연다. */
class MainViewModel(
    private val store: DiaryStore,
    private val damage: DamageGuard,
    private val salvage: Salvage,
    private val copies: ShareCopies,
    private val backup: Backup,
    private val notices: Notices,
) : ViewModel() {
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _isSalvaging = MutableStateFlow(false)

    /** 망가진 파일에서 일기를 꺼내느라 화면을 여는 것이 늦어지고 있다. 빈 화면 대신 까닭을 알린다. */
    val isSalvaging: StateFlow<Boolean> = _isSalvaging.asStateFlow()

    private var started = false

    /**
     * 위젯을 눌렀고 아직 오늘의 새 일기를 열지 않았다. 잇달아 여러 번 눌러도 한 번 여는 것과 같다.
     * 누를 때마다 다른 것이어야 한다. 같다고 보면 앞의 누름이 끝나자마자 누른 것을 화면이 모르고 지나친다.
     */
    var writeTodayAsk by mutableStateOf<Any?>(null)
        private set

    fun askToWriteToday() {
        writeTodayAsk = Any()
    }

    /** 오늘의 새 일기를 열었거나, 쓰던 글을 저장하지 못해 그 화면에 머문다. */
    fun onWriteTodayAnswered() {
        writeTodayAsk = null
    }

    /** [restoredUids]는 시스템이 되살린 쓰기 화면이 맡은 글이다. 그 화면에서 이어 쓰므로 저장하지 않는다. */
    fun start(restoredUids: Set<String>) {
        if (started) return
        started = true
        // 첫 화면은 기다리지 않는다. 받는 앱이 프로세스만 깨웠을 때는 하지 않도록 DiaryApp이 아니라 여기서 한다.
        viewModelScope.launch(Dispatchers.IO) { copies.removeOld() }
        viewModelScope.launch {
            val result = store.saveLeftovers(except = restoredUids)
            if (result.failedAny) {
                notices.failed(R.string.leftover_save_failed)
            } else if (result.savedAny) {
                notices.info(R.string.leftover_saved)
            }
            waitForSalvage()
            _ready.value = true
            damage.found.first { it }
            // 쓰던 글을 보관한 뒤에 알린다.
            store.inOrder {}.await()
            notices.failed(R.string.draft_failed)
        }
    }

    /** 텅 빈 일기장을 먼저 보고 놀라지 않게 기다리되, 오래 걸려도 오늘 일기를 쓰는 것은 막지 않는다(D35). */
    private suspend fun waitForSalvage() {
        val job = salvage.start()
        withTimeoutOrNull(Salvage.WAIT_MILLIS) {
            withTimeoutOrNull(Salvage.QUIET_MILLIS) { job.join() }
            _isSalvaging.value = salvage.isWorking
            job.join()
        }
        _isSalvaging.value = false
    }

    /** 앱이 보일 때마다 부른다. 처음 켤 때는 [start]가 먼저 줄을 서므로 쓰다 만 글을 저장한 뒤에 실행된다. */
    fun onShown() {
        viewModelScope.launch { store.ageTrash() }
    }

    /** 위젯을 눌러 백업 화면이 닫힌다. */
    fun onBackupClosedByWidget() = backup.forgetBackedUp()

    companion object {
        val Factory = viewModelFactory {
            initializer { with(diaryApp) { MainViewModel(store, damage, salvage, copies, backup, notices) } }
        }
    }
}
