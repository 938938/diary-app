package com.localdiary.app.ui.editor

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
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
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.SaveResult
import com.localdiary.app.data.Writing
import com.localdiary.app.data.hasDiaryText
import com.localdiary.app.diaryApp
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.Routes
import com.localdiary.app.ui.entryInputLimit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth

data class WriteState(
    /** 글을 불러오는 동안은 비어 있다. */
    val editor: Editor? = null,
    /** 저장하거나 버리기 시작한 뒤. 실패해서 화면에 머물 때만 풀린다. 이 동안에는 입력을 받지 않는다. */
    val busy: Boolean = false,
    val askDiscard: Boolean = false,
    /** 저장하거나 버리는 일이 끝났다. 화면은 키보드가 내려간 뒤에 닫힌다. */
    val closed: Boolean = false,
    /** 닫으면서 메인에 선택할 날짜. 비어 있으면 메인의 날짜를 그대로 둔다. */
    val showDate: LocalDate? = null,
)

/** 쓰기 화면의 날짜와 글. 날짜를 바꿔도 같은 객체라 입력칸의 커서와 키보드가 그대로다. */
@Stable
class Editor(date: LocalDate, val text: TextFieldState) {
    var date by mutableStateOf(date)
        internal set
}

class WriteViewModel(
    private val handle: SavedStateHandle,
    private val store: DiaryStore,
    val time: DiaryTime,
    private val notices: Notices,
) : ViewModel() {
    private val _state = MutableStateFlow(WriteState())
    val state: StateFlow<WriteState> = _state.asStateFlow()

    // 본문은 SavedStateHandle에 넣지 않는다. 긴 글이 시스템의 한도를 넘으면 앱이 강제로 종료된다.
    private var writing: Writing? = null

    /** 새 일기의 날짜. 있던 일기를 고치는 중이면 비어 있다. */
    private val newDate: LocalDate? = handle.get<String>(Routes.NEW_DATE)?.let(LocalDate::parse)

    /** 저장한 결과. 화면을 닫을 때 알려 다음 화면에 나오게 한다. */
    private var farewell: Int? = null

    val inputLimit = entryInputLimit(notices, locked = { _state.value.busy })

    init {
        val uid: String = checkNotNull(handle[Routes.UID])
        viewModelScope.launch { load(uid) }
    }

    private suspend fun load(uid: String) {
        val wasFinishing = handle.remove<Boolean>(FINISHING) ?: false
        val showDate = handle.remove<String>(SHOW_DATE)?.let(LocalDate::parse)
        val started = store.startWriting(uid, newDate) { notices.error(R.string.draft_failed) }
        if (started == null) {
            notices.error(R.string.load_failed)
            _state.update { it.copy(closed = true) }
            return
        }
        if (wasFinishing && !started.isChanged) {
            // 저장하거나 버리는 사이에 시스템이 앱을 끝냈고 그 일은 끝까지 갔다. 이미 끝난 글의 쓰기 화면을 다시 열지 않는다.
            started.close()
            val saved = hasDiaryText(started.text) && started.date == showDate
            _state.update { it.copy(closed = true, showDate = showDate.takeIf { saved }) }
            return
        }
        writing = started
        val text = TextFieldState(started.text)
        _state.update { it.copy(editor = Editor(started.date, text)) }
        snapshotFlow { text.text.toString() }.collect(started::edit)
    }

    fun onHidden() {
        currentWriting()?.saveDraftNow()
        handle[LEFT_ON] = time.today().toString()
    }

    /** 다른 날 돌아왔을 때 아무것도 쓰지 않은 새 일기면 닫는다(설계 2.5). 글이 있으면 그대로 둔다. */
    fun onShown() {
        val leftOn = handle.remove<String>(LEFT_ON) ?: return
        if (leftOn == time.today().toString()) return
        handle[DAY_CHANGED] = true
        if (newDate == null) return
        viewModelScope.launch {
            val editor = _state.first { it.editor != null || it.closed }.editor
            if (editor != null && !hasDiaryText(editor.text.text)) saveAndClose()
        }
    }

    /** 일기의 날짜를 바꾼다(R17). 일기에는 저장할 때 글과 함께 반영된다. */
    fun changeDate(date: LocalDate) {
        if (_state.value.busy) return
        currentWriting()?.moveTo(date)
        _state.value.editor?.date = date
    }

    /** 날짜를 고르는 달력에 점을 찍을 날짜별 일기 수. 읽지 못하면 점만 없다. */
    fun watchCounts(month: YearMonth): Flow<Map<LocalDate, Int>> = store.watchCountsAround(month).catch { }

    /** `[저장]`과 뒤로 가기. 저장하고 닫는다. */
    fun saveAndClose() = finish { writing ->
        // 날짜를 옮겼거나, 쓰는 사이에 날짜가 바뀌어 메인은 오늘을 선택했다. 방금 쓴 일기가 사라진 것으로 오해하지 않게 한다(D25).
        val showDate = writing.date.takeIf { writing.isMoved || handle[DAY_CHANGED] ?: false }
        handle[SHOW_DATE] = showDate?.toString()
        when (writing.save()) {
            SaveResult.SAVED -> {
                farewell = R.string.saved
                _state.update { it.copy(showDate = showDate) }
            }
            SaveResult.KEPT_ORIGINAL -> farewell = R.string.kept_original
            SaveResult.UNCHANGED, SaveResult.EMPTY -> Unit
            SaveResult.FAILED -> {
                notices.error(R.string.save_failed)
                return@finish false
            }
        }
        true
    }

    /** `[취소]`. 달라진 내용이 있으면 먼저 묻는다. */
    fun cancel() {
        if (_state.value.busy) return
        if (currentWriting()?.isChanged == true) {
            _state.update { it.copy(askDiscard = true) }
        } else {
            discardAndClose()
        }
    }

    fun keepWriting() {
        _state.update { it.copy(askDiscard = false) }
    }

    fun discardAndClose() = finish { writing ->
        writing.discard().also { if (!it) notices.error(R.string.discard_failed) }
    }

    /** 화면을 닫기 직전에 부른다. */
    fun onLeave() {
        farewell?.let(notices::info)
        farewell = null
    }

    override fun onCleared() {
        currentWriting()?.close()
    }

    /** [block]이 `false`를 돌려주면 글을 그대로 둔 채 화면을 닫지 않는다. */
    private fun finish(block: suspend (Writing) -> Boolean) {
        if (_state.value.busy) return
        val writing = currentWriting()
        if (writing == null) {
            _state.update { it.copy(closed = true) }
            return
        }
        _state.update { it.copy(busy = true, askDiscard = false) }
        handle[FINISHING] = true
        viewModelScope.launch {
            val done = block(writing)
            if (!done) {
                handle.remove<Boolean>(FINISHING)
                handle.remove<String>(SHOW_DATE)
            }
            _state.update { if (done) it.copy(closed = true) else it.copy(busy = false) }
        }
    }

    /** 입력칸의 마지막 글자까지 반영한 글. 변경 알림은 한 박자 늦게 온다. */
    private fun currentWriting(): Writing? = writing?.also { writing ->
        _state.value.editor?.let { writing.edit(it.text.text.toString()) }
    }

    companion object {
        private const val LEFT_ON = "left_on"

        /** 저장하거나 버리기 시작했는지. 끝나기 전에 시스템이 앱을 끝내도 남는다. */
        private const val FINISHING = "finishing"

        /** 저장이 끝나면 메인에 선택할 날짜. 저장하는 사이에 시스템이 앱을 끝내도 남는다. */
        private const val SHOW_DATE = "show_date"

        /** 쓰는 사이에 다른 날 돌아온 적이 있는지. 시스템이 앱을 끝내도 남는다. */
        private const val DAY_CHANGED = "day_changed"

        val Factory = viewModelFactory {
            initializer { WriteViewModel(createSavedStateHandle(), diaryApp.store, diaryApp.time, diaryApp.notices) }
        }
    }
}
