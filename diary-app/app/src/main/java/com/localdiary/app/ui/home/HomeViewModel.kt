package com.localdiary.app.ui.home

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.R
import com.localdiary.app.data.DamageNotice
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.Entry
import com.localdiary.app.data.Salvage
import com.localdiary.app.data.ThemeMode
import com.localdiary.app.diaryApp
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.Routes
import com.localdiary.app.ui.theme.ThemeChoice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.YearMonth

/** 하루의 일기. [failed]이면 일기를 읽지 못한 것이다. 일기가 없는 것과 구분한다. */
data class DayEntries(val date: LocalDate, val entries: List<Entry> = emptyList(), val failed: Boolean = false)

/** 열어야 할 화면. 같은 [route]라도 누를 때마다 다른 것이다. 같다고 보면 잇달아 눌렀을 때 뒤의 것이 처리되지 않고 남는다. [isReturn]이면 보관한 화면을 그대로 되살린다. */
class Opening(val route: String, val isReturn: Boolean = false)

/** 메인 화면. 다른 화면이 위에 열려 있어도 날짜가 바뀐 것을 알 수 있도록 Activity 범위에 둔다. */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(
    handle: SavedStateHandle,
    private val store: DiaryStore,
    private val time: DiaryTime,
    private val salvage: Salvage,
    private val theme: ThemeChoice,
    private val notices: Notices,
) : ViewModel() {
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

    val swipe = DaySwipe(selected.value)

    /** 선택한 날짜를 바꾼 횟수. 화면이 기억해 둔 목록의 자리가 지금 선택한 날짜를 보던 때의 것인지 가린다. */
    var moves = saved?.getInt(MOVES) ?: 0
        private set

    /** 같은 날짜를 첫 일기부터 다시 보여주라고 한 횟수. 화면에 남아 있는 목록은 [moves]를 견주지 않으므로 이것이 바뀌면 새로 만든다. */
    var restarts by mutableIntStateOf(0)
        private set

    val input = QuickInput(store, time, notices, viewModelScope, { selected.value }, saved?.getString(INPUT_UID))

    /** 열어야 할 화면. 키보드가 다 내려간 뒤에 화면이 [onOpened]를 부르고 연다. */
    var opening by mutableStateOf<Opening?>(null)
        private set

    /** 검색 결과에서 날짜로 왔고, 뒤로 가면 그 검색으로 돌아간다(R31). 거짓이 되면 보관한 검색 화면을 지운다. */
    var returnToSearch by mutableStateOf(saved?.getBoolean(RETURN_TO_SEARCH) ?: false)
        private set

    /** 목록에서 길게 눌러 지울지 묻고 있는 일기의 uid(R33). 목록의 자리로 기억하면 그사이 차례가 바뀌었을 때 다른 일기를 지운다. */
    var askDelete by mutableStateOf(saved?.getString(ASK_DELETE))
        private set

    /** 지우는 중인 일기. 앞의 DB 작업을 기다리는 동안 목록에 남아 있어도 다시 묻지 않는다. */
    private val deleting = mutableSetOf<String>()

    /** 화면이 가려질 때의 날짜. 다시 보일 때 오늘과 비교한다. */
    private var leftOn: LocalDate? = saved?.getString(LEFT_ON)?.let(LocalDate::parse)

    /** 화면이 보일 때마다 늘어난다. 읽지 못했던 일기를 다시 읽게 한다. */
    private val visits = MutableStateFlow(0)

    /**
     * 선택한 날짜와 앞뒤 [NEARBY_DAYS]일의 일기. 옆으로 밀 때 바로 보이도록 미리 읽는다.
     * 처음 읽는 동안은 비어 있고, 날짜를 바꾸면 그 날짜의 일기를 읽을 때까지 앞의 것이 남아 있다.
     * 아직 읽지 못한 날짜는 들어 있지 않다. 일기가 없는 날과 구분한다.
     * 다른 화면에서 저장한 일기도 돌아오기 전에 반영되도록, 한 번 시작하면 계속 지켜본다.
     */
    val days: StateFlow<Map<LocalDate, DayEntries>> = flow {
        var known = emptyMap<LocalDate, DayEntries>()
        val loads = combine(selected, visits) { date, _ -> date }.flatMapLatest { date ->
            val nearby = (-NEARBY_DAYS..NEARBY_DAYS).map(date::plusDays)
            known = known.filterKeys { it in nearby }
            nearby.map(::watchDay).merge().onEach { known += it.date to it }.filter { date in known }
        }
        emitAll(loads.map { known })
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyMap())

    /** 날짜별 일기 수. 옆으로 밀 때 바로 보이도록 앞뒤 달까지 읽는다. 읽지 못한 것은 [days]가 알린다. */
    val counts: StateFlow<Map<LocalDate, Int>> = combine(snapshotFlow { calendar.month }, visits) { month, _ ->
        month
    }.flatMapLatest { month ->
        store.watchCountsAround(month).catch { }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * 백업하지 않은 일기가 있는 채 30일이 지났는지(R16). 읽지 못하면 안내하지 않는다.
     * 백업하고 돌아온 메인에 안내가 잠깐도 남지 않도록, 한 번 시작하면 계속 지켜본다.
     */
    val needsBackup: StateFlow<Boolean> = visits.flatMapLatest {
        store.watchOldestNotBackedUp()
            .flatMapLatest { oldest -> if (oldest == null) flowOf(false) else time.watchPassed(oldest, BACKUP_PERIOD) }
            .catch { emit(false) }
    }.stateIn(viewModelScope, SharingStarted.Lazily, false)

    /** 일기 파일이 망가졌다는 안내와 꺼내 온 일기의 수. 사용자가 확인할 때까지 켤 때마다 보여준다. */
    val damageNotice: StateFlow<DamageNotice?> = salvage.notice

    val themeMode: StateFlow<ThemeMode> = theme.mode

    /** 메인을 떠나지 않으므로 입력칸의 글은 저장하지 않고 그대로 둔다. */
    fun chooseTheme(mode: ThemeMode) = theme.choose(mode)

    fun onDamageNoticeRead(notice: DamageNotice) = salvage.dismiss(notice)

    init {
        handle.setSavedStateProvider(SAVED) {
            Bundle().apply {
                putString(SELECTED, selected.value.toString())
                putInt(MOVES, moves)
                putString(MONTH, calendar.month.toString())
                putBoolean(FOLDED, calendar.fold > 0.5f)
                putString(LEFT_ON, leftOn?.toString())
                putString(INPUT_UID, input.uid)
                putBoolean(RETURN_TO_SEARCH, returnToSearch)
                putString(ASK_DELETE, askDelete)
            }
        }
    }

    /**
     * 선택한 날짜를 바꾸거나 메인을 떠나는 길은 모두 여기를 거친다. 입력칸의 글을 쓰던 날짜의 일기로 저장하고, 성공하면 [next]를 한다.
     * 실패하면 글과 날짜를 그대로 두고 `false`를 돌려준다. 글이 없으면 그 자리에서 [next]까지 끝낸다.
     */
    private suspend fun afterInput(next: () -> Unit): Boolean = input.settle(next)

    private fun launchNow(block: suspend () -> Unit) {
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
    }

    /** 이미 선택된 날짜면 달력만 그 달로 돌아오고 쓰던 글은 입력칸에 남는다. */
    fun select(date: LocalDate) {
        if (date == selected.value) show(date) else launchNow { afterInput { show(date) } }
    }

    /** 옆으로 밀어 [date]로 간다. 저장하지 못해 날짜가 그대로면 `false`다. 부른 화면이 닫혀도 끝까지 한다. */
    suspend fun turnTo(date: LocalDate): Boolean =
        viewModelScope.async(start = CoroutineStart.UNDISPATCHED) { afterInput { show(date) } }.await()

    /** 메인 위에 다른 화면을 연다. 이미 열고 있는 화면이 있으면 그것을 연다. 쓰기 화면으로 넘긴 글이 묻히지 않게 한다. */
    fun open(route: String) = launchNow { afterInput { if (opening == null) opening = Opening(route) } }

    /** 검색 결과에서 [date]로 간다. [leave]는 검색 화면을 보관하고 닫는다. 이미 다른 화면으로 넘어갔으면 `false`이고 아무것도 하지 않는다. */
    fun showFromSearch(date: LocalDate, leave: () -> Boolean) = launchNow {
        afterInput {
            if (leave()) {
                // 이미 선택된 날짜여도 첫 일기부터 보여준다.
                if (date == selected.value) {
                    moves++
                    restarts++
                }
                show(date)
                calendar.jumpTo(YearMonth.from(date))
                returnToSearch = true
            }
        }
    }

    /** 검색에서 온 메인의 뒤로 가기. 보던 검색을 되살린다. */
    fun backToSearch() = launchNow {
        afterInput { if (returnToSearch && opening == null) opening = Opening(Routes.SEARCH, isReturn = true) }
    }

    /** 돌아갈 검색이 없어졌다. */
    fun forgetSearch() {
        returnToSearch = false
        if (opening?.isReturn == true) opening = null
    }

    /**
     * 위젯을 눌렀다. 입력칸의 글을 저장하고 오늘을 선택한 뒤 오늘의 새 일기를 연다. 저장하지 못하면 메인에 머문다.
     * 쓰기 화면으로 넘기는 글이 있으면 그 화면이 먼저 열려 글을 맡아야 하므로 [onAnswered]를 부르지 않고 그대로 둔다.
     */
    fun writeToday(onAnswered: () -> Unit) = launchNow {
        val done = afterInput {
            if (opening == null || !input.handing) {
                _today.value = time.today()
                show(today.value)
                forgetSearch()
                opening = Opening(Routes.writeNew(today.value))
                onAnswered()
            }
        }
        if (!done) onAnswered()
    }

    /** `[저장]`, 그리고 입력칸에 글이 있을 때의 뒤로 가기. 같은 날짜에 머문다. */
    fun saveInput() = launchNow { afterInput { } }

    /** `[넓게 쓰기]`. 저장하지 않고 쓰던 글 그대로 쓰기 화면으로 이어진다. */
    fun widenInput() = launchNow { input.handOver { opening = Opening(Routes.continueNew(it.uid, it.date)) } }

    /**
     * [date]의 목록에서 일기를 길게 눌렀다. 메인을 떠나지 않으므로 입력칸의 글은 저장하지 않고 그대로 둔다(D45).
     * 이미 묻고 있거나(두 손가락으로 두 일기를 눌렀을 때), 다른 화면을 여는 중이거나, 날짜가 아직 옮겨 가는 중이면 무시한다.
     */
    fun askToDelete(date: LocalDate, uid: String) {
        if (askDelete != null || opening != null || uid in deleting) return
        if (date == selected.value && swipe.offset == 0f) askDelete = uid
    }

    /** 지우지 않고 창을 닫는다. */
    fun keepEntry() {
        askDelete = null
    }

    /** 묻고 있는 일기가 [uid]일 때만 휴지통으로 옮긴다. 잇달아 눌러도 한 번만 한다. 화면이 닫혀도 끝까지 하고 결과를 알린다. */
    fun delete(uid: String) {
        if (askDelete != uid) return
        askDelete = null
        deleting += uid
        store.scope.launch {
            val done = store.moveToTrash(uid)
            deleting -= uid
            if (done) notices.info(R.string.moved_to_trash) else notices.failed(R.string.delete_failed)
        }
    }

    fun onOpened() {
        opening = null
        input.onLeft()
    }

    /** [afterInput]을 거친 뒤에만 부른다. 달력은 그 달을, 아래쪽은 그날의 일기를 보여준다. */
    private fun show(date: LocalDate) {
        if (date != selected.value) {
            moves++
            keepEntry()
        }
        _selected.value = date
        calendar.moveTo(YearMonth.from(date))
        swipe.moveTo(date)
    }

    private fun watchDay(date: LocalDate): Flow<DayEntries> = store.watchDate(date)
        .map { DayEntries(date, it) }
        .catch { emit(DayEntries(date, failed = true)) }

    fun selectToday() {
        _today.value = time.today()
        select(today.value)
    }

    fun onHidden() {
        leftOn = time.today()
        input.onHidden()
    }

    override fun onCleared() = input.close()

    /** 다른 날 돌아왔으면 오늘을 선택한다(D4). 보고 있는 중에 자정이 지난 것은 [followToday]가 맡는다. */
    fun onShown() {
        _today.value = time.today()
        // 내일 날짜에 미리 쓰던 글도 저장한다. 날짜가 바뀐 뒤까지 입력칸에 남는 글은 없다.
        if (leftOn.let { it != null && it != today.value }) {
            launchNow {
                afterInput {
                    show(today.value)
                    // 내일 날짜를 미리 보고 있었으면 날짜가 그대로다.
                    keepEntry()
                    forgetSearch()
                }
            }
        }
        leftOn = null
    }

    /** 화면이 보이는 동안 자정마다 오늘 표시를 옮긴다. 선택한 날짜는 그대로 둔다. */
    suspend fun followToday() {
        visits.value++
        time.watchToday().collect { _today.value = it }
    }

    companion object {
        private const val NEARBY_DAYS = 2L

        /** 백업하지 않은 일기를 이만큼 두면 안내한다(D26). */
        private val BACKUP_PERIOD = Duration.ofDays(30)
        private const val SAVED = "home"
        private const val SELECTED = "selected"
        private const val MOVES = "moves"
        private const val MONTH = "month"
        private const val FOLDED = "folded"
        private const val LEFT_ON = "left_on"
        private const val INPUT_UID = "input_uid"
        private const val RETURN_TO_SEARCH = "return_to_search"
        private const val ASK_DELETE = "ask_delete"

        val Factory = viewModelFactory {
            initializer {
                HomeViewModel(
                    createSavedStateHandle(),
                    diaryApp.store,
                    diaryApp.time,
                    diaryApp.salvage,
                    diaryApp.theme,
                    diaryApp.notices,
                )
            }
        }
    }
}
