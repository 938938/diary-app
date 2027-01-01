package com.localdiary.app.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 글 하나를 쓰기 시작해서 저장하거나 취소할 때까지. 임시 저장, 일기로 저장, 취소를 맡는다.
 * 쓰기 화면과 메인의 바로 입력칸이 함께 쓴다. 메인 스레드에서만 부른다.
 */
class Writing internal constructor(
    private val store: DiaryStore,
    val uid: String,
    val date: LocalDate,
    text: String,
    private val originalDate: LocalDate,
    private val originalText: String,
    private val onDraftFailed: () -> Unit,
) {
    var text = text
        private set

    /** 일기로 저장했거나 취소했으면 그 결과. 이 뒤에 오는 임시 저장은 모두 무시한다. */
    private var end: SaveResult? = null
    private var closed = false
    private var draftIsOld = false

    /** 저장하지 못한다는 것을 이미 알렸는지. 계속 실패해도 한 번만 알리고, 임시 저장에 성공하면 푼다. */
    private var failureTold = false
    private var idleTimer: Job? = null
    private var busyTimer: Job? = null

    /** 쓰기 시작할 때의 일기(새 일기면 빈 글)와 달라졌는지. */
    val isChanged: Boolean get() = date != originalDate || normalizeDiaryText(text) != originalText

    /** 글이 바뀔 때마다 부른다. 입력이 멈추면, 계속 입력 중이면 일정한 간격으로 임시 저장한다. */
    fun edit(newText: String) {
        if (end != null || newText == text) return
        text = newText
        draftIsOld = true
        scheduleDraft()
    }

    /** 예약된 임시 저장도 여기를 거친다. */
    fun saveDraftNow() {
        // 닫힌 글이 나중에 임시 저장되면, 같은 일기를 다시 열어 쓴 새 글을 옛 글로 덮어쓴다.
        if (closed) return
        cancelTimers()
        store.inOrder { writeDraft() }
    }

    /** 일기로 저장한다. 실패하면 계속 쓸 수 있다. 이미 끝난 글이면 아무것도 하지 않고 그 결과를 돌려준다. */
    suspend fun save(): SaveResult = finish { store.save(uid, date, text) }

    /** 쓰던 글을 버린다. 원래 일기는 그대로 둔다. 임시 글을 지우지 못하면 `false`이고 계속 쓸 수 있다. */
    suspend fun discard(): Boolean =
        finish { if (store.deleteDraft(uid)) SaveResult.UNCHANGED else SaveResult.FAILED } != SaveResult.FAILED

    /** 저장도 취소도 하지 않고 화면이 사라질 때 부른다. 글은 임시 글로 남아 다음에 일기가 된다. */
    fun close() {
        closed = true
        cancelTimers()
        store.inOrder {
            writeDraft()
            store.finished(this)
        }
    }

    private suspend fun finish(block: suspend () -> SaveResult): SaveResult {
        cancelTimers()
        return store.inOrder {
            end ?: block().also { result ->
                if (result == SaveResult.FAILED) {
                    // 부른 쪽이 실패를 알린다. 아래에서 예약한 임시 저장도 실패할 때 그 안내를 덮지 않게 한다.
                    failureTold = true
                    if (draftIsOld) scheduleDraft()
                } else {
                    end = result
                    store.finished(this)
                }
            }
        }.await()
    }

    private suspend fun writeDraft() {
        if (end != null || !draftIsOld) return
        val written = text
        if (store.putDraft(uid, date, written)) {
            failureTold = false
            if (written == text) draftIsOld = false
        } else if (!failureTold) {
            failureTold = true
            onDraftFailed()
        }
    }

    private fun scheduleDraft() {
        idleTimer?.cancel()
        idleTimer = store.scope.launch {
            delay(DRAFT_IDLE_MILLIS)
            saveDraftNow()
        }
        if (busyTimer?.isActive != true) {
            busyTimer = store.scope.launch {
                delay(DRAFT_BUSY_MILLIS)
                saveDraftNow()
            }
        }
    }

    private fun cancelTimers() {
        idleTimer?.cancel()
        busyTimer?.cancel()
    }

    companion object {
        /** 입력이 이만큼 멈추면 임시 저장한다. */
        const val DRAFT_IDLE_MILLIS = 500L

        /** 멈추지 않고 입력하면 이 간격으로 임시 저장한다. */
        const val DRAFT_BUSY_MILLIS = 2_000L
    }
}
