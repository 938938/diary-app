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
) {
    var text = text
        private set

    /** 일기로 저장했거나 취소했으면 그 결과. 이 뒤에 오는 임시 저장은 모두 무시한다. */
    private var end: SaveResult? = null
    private var draftIsOld = false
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

    fun saveDraftNow() {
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
        if (store.putDraft(uid, date, written) && written == text) draftIsOld = false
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
