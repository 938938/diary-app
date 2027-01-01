package com.localdiary.app.ui.trash

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.Entry
import com.localdiary.app.diaryApp
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

sealed interface TrashState {
    data object Loading : TrashState

    data class Loaded(val entries: List<Entry>) : TrashState

    /** 읽지 못했다. 비어 있는 것과 구분한다. */
    data object Failed : TrashState
}

class TrashViewModel(store: DiaryStore) : ViewModel() {
    val state: StateFlow<TrashState> = store.watchTrash()
        .map<List<Entry>, TrashState> { TrashState.Loaded(it) }
        .catch { emit(TrashState.Failed) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrashState.Loading)

    companion object {
        val Factory = viewModelFactory { initializer { TrashViewModel(diaryApp.store) } }
    }
}
