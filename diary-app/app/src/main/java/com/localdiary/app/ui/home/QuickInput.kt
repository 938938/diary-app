package com.localdiary.app.ui.home

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.localdiary.app.R
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.DiaryTime
import com.localdiary.app.data.SaveResult
import com.localdiary.app.data.Writing
import com.localdiary.app.ui.Notices
import com.localdiary.app.ui.entryInputLimit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * 메인의 바로 입력칸(R14). 본문은 여기와 임시 글에만 있다. 메인 스레드에서만 부른다.
 *
 * 글의 날짜는 첫 글자를 입력할 때 선택된 날짜([date])로 정하고 바꾸지 않는다.
 * 그래서 선택한 날짜를 바꾸거나 메인을 떠나기 전에는 반드시 [settle]을 거쳐야 한다.
 * [restoredUid]는 시스템이 앱을 끝내기 전에 쓰던 글이다.
 */
@Stable
class QuickInput(
    private val store: DiaryStore,
    private val time: DiaryTime,
    private val notices: Notices,
    private val scope: CoroutineScope,
    private val date: () -> LocalDate,
    restoredUid: String?,
) {
    val text = TextFieldState()

    private val hasText by derivedStateOf { text.text.isNotBlank() }

    /** 입력칸이 선택되어 있는지. */
    var typing by mutableStateOf(false)
        private set

    /** 저장하거나 버리거나 되살리는 중. 이 동안에는 입력을 받지 않는다. */
    private var busy by mutableStateOf(false)

    var askDiscard by mutableStateOf(false)
        private set

    /** 입력을 마치고 키보드가 내려가기를 기다리는 중. 다 내려가면 화면이 [onKeyboardHidden]을 부른다. */
    var closing by mutableStateOf(false)
        private set

    /** 쓰기 화면으로 넘어가는 중. 사라지는 메인에서 버튼 줄이 쓰기 버튼으로 바뀌며 튀지 않게 한다. */
    private var handing by mutableStateOf(false)

    /** 입력 중이거나 글이 남아 있다. 쓰기 버튼 대신 `[취소] [넓게 쓰기] [저장]`이 보인다. */
    val active: Boolean get() = typing || hasText || closing || handing

    val canSave: Boolean get() = hasText && !busy && !closing
    val canCancel: Boolean get() = !busy && !closing && !handing

    /** 다른 화면을 열고 있다. 메인이 사라지는 동안 입력한 글자가 남의 화면 뒤에 새 글로 남지 않게 한다. */
    private var away = false

    val inputLimit = entryInputLimit(notices, locked = { busy || closing || away })

    private var writing: Writing? = null

    /** 쓰기 화면으로 넘겼지만 그 화면이 아직 열리지 않은 글. */
    private var handed: Writing? = null
    private var restoring: String? = restoredUid

    /** 지금 맡은 글. 시스템이 앱을 끝내도 이 글을 이어 쓸 수 있도록 화면 상태에 남긴다. */
    val uid: String? get() = (writing ?: handed)?.uid ?: restoring

    /** 저장한 일기의 날짜. 키보드가 내려간 뒤에 알린다. */
    private var saved: LocalDate? = null

    /** 저장, 버리기, 넘기기를 누른 순서대로 하나씩 한다. 앞의 일이 끝나면 글이 비어 있으므로 두 번 저장되지 않는다. */
    private val turn = Mutex()

    init {
        if (restoredUid != null) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { turn.withLock { whileBusy { restore(restoredUid) } } }
        }
        scope.launch { snapshotFlow { text.text.toString() }.collect { current() } }
    }

    private suspend fun restore(uid: String) {
        val restored = store.startWriting(uid, date(), ::tellDraftFailed)
        restoring = null
        when {
            // 임시 글은 그대로 있으므로 다음에 앱을 켤 때 일기가 된다.
            restored == null -> notices.error(R.string.load_failed)
            restored.isChanged -> {
                writing = restored
                text.setTextAndPlaceCursorAtEnd(restored.text)
            }
            // 임시 글이 없다. 시스템이 앱을 끝내기 직전에 저장했거나 버린 글이다.
            else -> drop(restored)
        }
    }

    /**
     * 글이 있으면 일기로 저장하고, 계속해도 되면 [next]를 부른 뒤 `true`를 돌려준다. 저장할 것이 없으면 멈추지 않고 끝난다.
     * [next]까지 차례 안에서 해야 잇달아 누른 일의 순서가 바뀌지 않는다.
     */
    suspend fun settle(next: () -> Unit): Boolean = turn.withLock {
        val writing = current()
        if (writing != null && writing.text.isNotBlank()) {
            if (whileBusy { writing.save() } == SaveResult.FAILED) {
                notices.error(R.string.save_failed)
                return false
            }
            saved = writing.date
            empty()
        } else {
            dropBlank()
        }
        finish()
        next()
        true
    }

    /** `[취소]`. 쓴 것이 있으면 먼저 묻는다. */
    fun cancel() {
        if (!canCancel) return
        if (current()?.isChanged == true) {
            askDiscard = true
        } else {
            dropBlank()
            finish()
        }
    }

    fun keepWriting() {
        askDiscard = false
    }

    fun discard() {
        askDiscard = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.withLock {
                val writing = current()
                if (writing == null || whileBusy { writing.discard() }) {
                    empty()
                    finish()
                } else {
                    notices.error(R.string.discard_failed)
                }
            }
        }
    }

    /** `[넓게 쓰기]`. 쓰던 글을 임시 글로 남기고 [next]에 넘긴다. 쓰기 화면이 같은 글을 이어 쓴다. */
    suspend fun handOver(next: (Writing) -> Unit) = turn.withLock {
        // 기다리는 사이에 글을 저장했거나 이미 넘겼다.
        if (!canCancel) return@withLock
        val writing = current() ?: store.startNew(date(), ::tellDraftFailed)
        this.writing = writing
        if (!whileBusy { writing.handOver() }) {
            notices.error(R.string.draft_failed)
            return@withLock
        }
        handed = writing
        away = true
        handing = true
        empty()
        next(writing)
    }

    /** 다른 화면을 연 직후에 부른다. */
    fun onLeft() {
        away = true
        handed = null
    }

    /** 메인이 다시 맨 위에 있는 화면이 되었다. */
    fun onReturned() {
        if (handed != null) return
        away = false
        handing = false
    }

    /** 메인이 화면에서 완전히 사라졌다. */
    fun onGone() {
        handing = false
    }

    /** 글 없이 입력칸만 선택되어 있다. 이때 키보드가 내려가면 입력을 그만둔 것이다. */
    val canStop: Boolean get() = typing && !hasText && !askDiscard && !handing

    fun onFocus(focused: Boolean) {
        typing = focused
        // 빈칸과 줄바꿈만 남아 있으면 글이 없는 것과 같다.
        if (!focused && !busy && !askDiscard && text.text.isBlank()) dropBlank()
    }

    fun onKeyboardHidden() {
        closing = false
        saved?.let { date ->
            val pattern = if (date.year == time.today().year) R.string.date_short else R.string.date_short_with_year
            notices.info(R.string.saved_on, date, pattern)
        }
        saved = null
    }

    fun onHidden() {
        current()?.saveDraftNow()
        // 키보드를 기다리던 중에 앱이 가려지면 더 기다리지 않는다.
        if (closing) onKeyboardHidden()
    }

    /** 메인이 완전히 닫힌다. 쓰던 글은 임시 글로 남아 다음에 일기가 된다. */
    fun close() {
        current()?.close()
        handed?.close()
    }

    /** 입력을 마친다. 키보드가 올라와 있을 수 있으면 내린다. */
    private fun finish() {
        askDiscard = false
        closing = closing || typing || saved != null
    }

    /** 저장했거나 버렸거나 넘긴 글을 입력칸에서 치운다. */
    private fun empty() {
        writing = null
        text.clearText()
    }

    /** 빈칸뿐인 글을 치운다. 잃을 글이 없으므로 지워지기를 기다리지 않는다. */
    private fun dropBlank() {
        val blank = writing
        empty()
        if (blank != null) scope.launch(start = CoroutineStart.UNDISPATCHED) { drop(blank) }
    }

    private suspend fun drop(blank: Writing) {
        // 지우지 못하면 임시 글로 두고 손을 뗀다. 다음에 앱을 켤 때 지워진다.
        if (!blank.discard()) blank.close()
    }

    /** 입력칸의 마지막 글자까지 반영한 글. 변경 알림은 한 박자 늦게 온다. 첫 글자를 입력했을 때 시작한다. */
    private fun current(): Writing? {
        val now = text.text.toString()
        if (writing == null && now.isNotEmpty()) writing = store.startNew(date(), ::tellDraftFailed)
        return writing?.also { it.edit(now) }
    }

    private fun tellDraftFailed() = notices.error(R.string.draft_failed)

    private inline fun <T> whileBusy(block: () -> T): T {
        busy = true
        askDiscard = false
        try {
            return block()
        } finally {
            busy = false
        }
    }
}
