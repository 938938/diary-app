package com.localdiary.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Entry
import com.localdiary.app.diaryApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

/** [failed]이면 일기를 읽지 못한 것이다. 일기가 없는 것과 구분한다. */
data class HomeState(val date: LocalDate, val entries: List<Entry> = emptyList(), val failed: Boolean = false)

/** 오늘의 일기만 보여주는 임시 메인. F2에서 달력이 있는 메인으로 바꾼다. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(private val store: DiaryStore, private val time: DiaryTime) : ViewModel() {
    private val date = MutableStateFlow(time.today())

    val state: StateFlow<HomeState> = date.flatMapLatest { day ->
        store.watchDate(day)
            .map { HomeState(day, it) }
            .catch { emit(HomeState(day, failed = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState(date.value))

    fun today(): LocalDate = time.today()

    fun refreshToday() {
        date.value = time.today()
    }

    companion object {
        val Factory = viewModelFactory { initializer { HomeViewModel(diaryApp.store, diaryApp.time) } }
    }
}
