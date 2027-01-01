package com.localdiary.app.ui.home

import android.os.Bundle
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Entry
import com.localdiary.app.diaryApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.YearMonth

/** 하루의 일기. [failed]이면 일기를 읽지 못한 것이다. 일기가 없는 것과 구분한다. */
data class DayEntries(val date: LocalDate, val entries: List<Entry> = emptyList(), val failed: Boolean = false)

/** 메인 화면. 다른 화면이 위에 열려 있어도 날짜가 바뀐 것을 알 수 있도록 Activity 범위에 둔다. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(handle: SavedStateHandle, private val store: DiaryStore, private val time: DiaryTime) :
    ViewModel() {
    private val saved: Bundle? = handle[SAVED]

    private val _today = MutableStateFlow(time.today())
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    private val _selected = MutableStateFlow(saved?.getString(SELECTED)?.let(LocalDate::parse) ?: today.value)
    val selected: StateFlow<LocalDate> = _selected.asStateFlow()

    val calendar = CalendarState(
        month = saved?.getString(MONTH)?.let(YearMonth::parse) ?: YearMonth.from(selected.value),
        home = YearMonth.from(selected.value),
        folded = saved?.getBoolean(FOLDED) ?: false,
    )

    /** 화면이 가려질 때의 날짜. 다시 보일 때 오늘과 비교한다. */
    private var leftOn: LocalDate? = saved?.getString(LEFT_ON)?.let(LocalDate::parse)

    /** 선택한 날짜의 일기. 처음 읽는 동안은 비어 있고, 날짜를 바꾸면 새 일기를 읽을 때까지 앞의 것이 남아 있다. */
    val day: StateFlow<DayEntries?> = selected.flatMapLatest { date ->
        store.watchDate(date)
            .map { DayEntries(date, it) }
            .catch { emit(DayEntries(date, failed = true)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 날짜별 일기 수. 옆으로 밀 때 바로 보이도록 앞뒤 달까지 읽는다. 읽지 못한 것은 [day]가 알린다. */
    val counts: StateFlow<Map<LocalDate, Int>> = snapshotFlow { calendar.month }.flatMapLatest { month ->
        store.watchCounts(month.minusMonths(1).atDay(1), month.plusMonths(1).atEndOfMonth()).catch { }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        handle.setSavedStateProvider(SAVED) {
            Bundle().apply {
                putString(SELECTED, selected.value.toString())
                putString(MONTH, calendar.month.toString())
                putBoolean(FOLDED, calendar.fold > 0.5f)
                putString(LEFT_ON, leftOn?.toString())
            }
        }
    }

    /** 선택 날짜를 바꾸는 길은 여기 하나다. 달력도 그 달을 보여준다. */
    fun select(date: LocalDate) {
        _selected.value = date
        calendar.moveTo(YearMonth.from(date))
    }

    fun selectToday() {
        _today.value = time.today()
        select(today.value)
    }

    fun onHidden() {
        leftOn = time.today()
    }

    /** 다른 날 돌아왔으면 오늘을 선택한다(D4). 보고 있는 중에 자정이 지난 것은 [followToday]가 맡는다. */
    fun onShown() {
        _today.value = time.today()
        if (leftOn.let { it != null && it != today.value }) select(today.value)
        leftOn = null
    }

    /** 화면이 보이는 동안 자정마다 오늘 표시를 옮긴다. 선택한 날짜는 그대로 둔다. */
    suspend fun followToday() {
        while (true) {
            _today.value = time.today()
            delay(time.untilTomorrow().toMillis() + 1)
        }
    }

    companion object {
        private const val SAVED = "home"
        private const val SELECTED = "selected"
        private const val MONTH = "month"
        private const val FOLDED = "folded"
        private const val LEFT_ON = "left_on"

        val Factory = viewModelFactory {
            initializer { HomeViewModel(createSavedStateHandle(), diaryApp.store, diaryApp.time) }
        }
    }
}
