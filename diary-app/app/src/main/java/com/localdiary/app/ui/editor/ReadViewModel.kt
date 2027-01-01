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

    data class Shown(val entry: Entry) : ReadState

    /** 지웠거나 없어진 일기. 직전 화면으로 돌아간다. */
    data object Gone : ReadState
}

class ReadViewModel(
    handle: SavedStateHandle,
    private val store: DiaryStore,
    private val time: DiaryTime,
    private val notices: Notices,
) : ViewModel() {
    private val uid: String = checkNotNull(handle[Routes.UID])

    val state: StateFlow<ReadState> = store.watch(uid)
        .map { if (it == null) ReadState.Gone else ReadState.Shown(it) }
        .catch {
            notices.error(R.string.load_failed)
            emit(ReadState.Gone)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadState.Loading)

    /** 쓴 시간을 보여줄 시간대. */
    fun zone(): ZoneId = time.zone()

    fun delete() {
        viewModelScope.launch {
            if (store.moveToTrash(uid)) {
                notices.info(R.string.moved_to_trash)
            } else {
                notices.error(R.string.delete_failed)
            }
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { ReadViewModel(createSavedStateHandle(), diaryApp.store, diaryApp.time, diaryApp.notices) }
        }
    }
}
