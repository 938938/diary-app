package com.localdiary.app.data

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

enum class SaveResult {
    SAVED,

    /** 고친 것이 없다. */
    UNCHANGED,

    /** 고치다가 모두 지워서 원래 일기를 그대로 두었다. */
    KEPT_ORIGINAL,

    /** 새 일기가 비어 있어 저장하지 않았다. */
    EMPTY,

    /** 저장하지 못했다. 임시 글은 지우지 않았다. */
    FAILED,
}

class LeftoverResult(val savedAny: Boolean, val failedAny: Boolean)

/**
 * 일기를 읽고 쓰는 유일한 통로.
 *
 * DB를 바꾸는 일은 모두 [lock]으로 한 줄로 세우고 [scope]에서 실행한다. 순서가 바뀌면 늦게 온 임시 저장이
 * 나중에 일기를 옛 글로 덮어쓰고, 화면의 작업으로 실행하면 화면이 닫힐 때 저장이 끊긴다.
 * [scope]는 앱이 살아 있는 동안 유지되고 메인 스레드에서 실행되어야 한다.
 */
class DiaryStore(
    private val db: DiaryDatabase,
    private val time: DiaryTime,
    internal val scope: CoroutineScope,
) {
    private val entries = db.entries()
    private val drafts = db.drafts()
    private val lock = Mutex()
    private val open = mutableSetOf<Writing>()

    /** 지금 열려 있는 쓰기 화면과 입력칸이 맡은 uid. */
    val openUids: Set<String> get() = open.mapTo(mutableSetOf()) { it.uid }

    fun watchDate(date: LocalDate): Flow<List<Entry>> = entries.watchDate(date)

    /** [from]부터 [to]까지 날짜마다 일기가 몇 개인지. */
    fun watchCounts(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, Int>> =
        entries.watchCounts(from, to).map { days -> days.associate { it.date to it.count } }

    /** [month]와 앞뒤 달의 날짜별 일기 수. 달력을 옆으로 밀 때 옆 달의 점도 바로 보이게 한다. */
    fun watchCountsAround(month: YearMonth): Flow<Map<LocalDate, Int>> =
        watchCounts(month.minusMonths(1).atDay(1), month.plusMonths(1).atEndOfMonth())

    fun watch(uid: String): Flow<Entry?> = entries.watch(uid)

    /**
     * 글쓰기를 시작한다. 임시 글, 저장된 일기, 빈 글 순서로 찾아 채운다.
     * [newDate]는 새 일기의 날짜다. 고칠 일기가 없거나 읽지 못하면 `null`이다. 이때 빈 글로 열면 안 된다.
     * 그 위에 쓴 글이 저장되면서 읽지 못한 일기를 덮어쓴다.
     * [onDraftFailed]는 임시 저장이 실패한 것을 사용자에게 알려야 할 때 부른다.
     */
    suspend fun startWriting(uid: String, newDate: LocalDate?, onDraftFailed: () -> Unit): Writing? = lock.withLock {
        // 입력칸이 넘긴 글이면 이제 새 화면이 맡는다.
        open.removeAll { it.uid == uid }
        attempt(null) {
            val draft = drafts.find(uid)
            val original = entries.find(uid)
            val originalDate = original?.date ?: newDate ?: draft?.date
            originalDate?.let {
                Writing(
                    store = this,
                    uid = uid,
                    date = draft?.date ?: it,
                    text = draft?.content ?: original?.content.orEmpty(),
                    originalDate = it,
                    originalText = original?.content.orEmpty(),
                    onDraftFailed = onDraftFailed,
                ).also(open::add)
            }
        }
    }

    /** [date]의 새 일기를 빈 글로 시작한다. 처음 만드는 글이라 DB를 읽지 않으므로 첫 글자부터 바로 지킬 수 있다. */
    fun startNew(date: LocalDate, onDraftFailed: () -> Unit): Writing =
        Writing(
            store = this,
            uid = UUID.randomUUID().toString(),
            date = date,
            text = "",
            originalDate = date,
            originalText = "",
            onDraftFailed = onDraftFailed,
        ).also(open::add)

    /** 앱이 꺼지면서 남은 임시 글을 모두 일기로 저장한다. 실패한 임시 글은 지우지 않아 다음에 다시 시도한다. */
    suspend fun saveLeftovers(except: Set<String>): LeftoverResult = inOrder {
        val leftovers = attempt(null) { drafts.all() }
            ?: return@inOrder LeftoverResult(savedAny = false, failedAny = true)
        val skip = except + openUids
        val results = leftovers.filter { it.uid !in skip }
            .map { draft -> attempt(SaveResult.FAILED) { db.withTransaction { saveAsEntry(draft) } } }
        LeftoverResult(savedAny = SaveResult.SAVED in results, failedAny = SaveResult.FAILED in results)
    }.await()

    /** 일기를 휴지통으로 옮긴다. 본문, 날짜, 시각, 백업 여부는 그대로 둔다. 실패하면 `false`다. */
    suspend fun moveToTrash(uid: String): Boolean = inOrder {
        attempt(false) {
            entries.moveToTrash(uid)
            true
        }
    }.await()

    /**
     * 앱 범위에서 부른 순서대로 하나씩 실행한다. 부른 화면이 닫혀도 끝까지 간다.
     * UNDISPATCHED여야 부르는 순간에 차례를 잡는다. 기본값이면 나중에 부른 일이 먼저 실행될 수 있다.
     */
    internal fun <T> inOrder(block: suspend () -> T): Deferred<T> =
        scope.async(start = CoroutineStart.UNDISPATCHED) { lock.withLock { block() } }

    // 아래 함수는 모두 inOrder 안에서만 부른다.

    internal suspend fun putDraft(uid: String, date: LocalDate, text: String): Boolean = attempt(false) {
        db.withTransaction { drafts.put(nextDraft(uid, date, text)) }
        true
    }

    internal suspend fun save(uid: String, date: LocalDate, text: String): SaveResult = attempt(SaveResult.FAILED) {
        db.withTransaction { saveAsEntry(nextDraft(uid, date, text)) }
    }

    internal suspend fun deleteDraft(uid: String): Boolean = attempt(false) {
        drafts.delete(uid)
        true
    }

    internal fun finished(writing: Writing) {
        open -= writing
    }

    /** 내용이 그대로면 마지막으로 입력한 시각을 지킨다. */
    private suspend fun nextDraft(uid: String, date: LocalDate, text: String): Draft {
        val last = drafts.find(uid)
        val now = time.now()
        return when {
            last == null -> Draft(uid, date, text, createdAt = now, updatedAt = now)
            last.date == date && last.content == text -> last
            else -> last.copy(date = date, content = text, updatedAt = now)
        }
    }

    /** 일기로 저장하는 규칙은 여기 하나뿐이다(설계 4.2). 트랜잭션 안에서 부른다. */
    private suspend fun saveAsEntry(draft: Draft): SaveResult {
        val content = normalizeDiaryText(draft.content)
        val saved = entries.find(draft.uid)
        val result = when {
            content.isBlank() -> if (saved == null) SaveResult.EMPTY else SaveResult.KEPT_ORIGINAL
            saved == null -> {
                entries.insert(
                    Entry(
                        uid = draft.uid,
                        date = draft.date,
                        content = content,
                        createdAt = draft.createdAt,
                        updatedAt = draft.updatedAt,
                    ),
                )
                SaveResult.SAVED
            }
            content != saved.content || draft.date != saved.date -> {
                entries.update(
                    saved.copy(
                        date = draft.date,
                        content = content,
                        // 폰 시계가 뒤로 가도 나중에 고친 쪽이 복구할 때 이기게 한다.
                        updatedAt = maxOf(draft.updatedAt, saved.updatedAt + 1),
                        trashDaysLeft = null,
                        backedUp = false,
                    ),
                )
                SaveResult.SAVED
            }
            saved.trashDaysLeft != null -> {
                entries.update(saved.copy(trashDaysLeft = null))
                SaveResult.SAVED
            }
            else -> SaveResult.UNCHANGED
        }
        drafts.delete(draft.uid)
        return result
    }

    private inline fun <T> attempt(onFailure: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("Diary", "일기 DB 작업 실패", e)
        onFailure
    }
}
