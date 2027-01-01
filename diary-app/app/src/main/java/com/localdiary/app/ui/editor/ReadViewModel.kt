package com.localdiary.app.ui.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.R
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Entry
import com.localdiary.app.data.RestoreResult
import com.localdiary.app.diaryApp
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.Routes
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.ZoneId

sealed interface ReadState {
    data object Loading : ReadState

    /** [inTrash]이면 고칠 수 없고 되살리거나 완전히 지울 수 있다. */
    data class Shown(val entry: Entry, val inTrash: Boolean) : ReadState

    /** 지웠거나 되살렸거나 없어진 일기. 직전 화면으로 돌아간다. */
    data object Gone : ReadState
}

class ReadViewModel(
    private val handle: SavedStateHandle,
    private val store: DiaryStore,
    private val time: DiaryTime,
    private val notices: Notices,
) : ViewModel() {
    private val uid: String = checkNotNull(handle[Routes.UID])

    /** 지우거나 되살리기 시작한 뒤. 실패했을 때만 풀린다. 잇달아 누른 것은 먼저 누른 것만 한다. */
    private var busy = false

    val state: StateFlow<ReadState> = store.watch(uid)
        .map(::stateOf)
        .catch {
            notices.failed(R.string.load_failed)
            emit(ReadState.Gone)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadState.Loading)

    /** 쓴 시간을 보여줄 시간대. */
    fun zone(): ZoneId = time.zone()

    /**
     * 화면을 열었을 때 휴지통에 있었는지를 기억했다가 달라지면 닫는다. 그러지 않으면 지우거나 되살린 뒤
     * 직전 화면으로 가지 않고 버튼만 바뀐다. 시스템이 앱을 끝냈다가 되살려도 같다.
     */
    private fun stateOf(entry: Entry?): ReadState {
        val opened: Boolean? = handle[IN_TRASH]
        if (entry == null) {
            // 보고 있는 사이에 남은 날이 다 됐다. 화면이 까닭 없이 닫힌 것처럼 보이지 않게 한다.
            if (opened == true && !busy) notices.info(R.string.trash_gone)
            return ReadState.Gone
        }
        val inTrash = entry.trashDaysLeft != null
        if (opened == null) handle[IN_TRASH] = inTrash
        return if (opened == null || opened == inTrash) ReadState.Shown(entry, inTrash) else ReadState.Gone
    }

    fun delete() = act {
        store.moveToTrash(uid).also { done ->
            if (done) notices.info(R.string.moved_to_trash) else notices.failed(R.string.delete_failed)
        }
    }

    fun restore(entry: Entry) = act {
        val result = store.restore(uid)
        when (result) {
            RestoreResult.RESTORED -> notices.info(R.string.restored_to, entry.date, time.today())
            RestoreResult.GONE -> notices.info(R.string.trash_gone)
            RestoreResult.FAILED -> notices.failed(R.string.restore_failed)
        }
        result != RestoreResult.FAILED
    }

    fun deleteForever() = act {
        store.deleteForever(uid).also { done -> if (!done) notices.failed(R.string.delete_forever_failed) }
    }

    /**
     * [block]이 `false`를 돌려주면 실패한 것이라 다시 누를 수 있다. 성공하면 [state]가 바뀌어 화면이 닫힌다.
     * 앱 범위에서 실행한다. 화면의 작업으로 실행하면 끝나기 전에 화면이 닫혔을 때 실패한 것도 알리지 못한다.
     */
    private fun act(block: suspend () -> Boolean) {
        if (busy) return
        busy = true
        store.scope.launch { busy = block() }
    }

    companion object {
        private const val IN_TRASH = "in_trash"

        val Factory = viewModelFactory {
            initializer { ReadViewModel(createSavedStateHandle(), diaryApp.store, diaryApp.time, diaryApp.notices) }
        }
    }
}
