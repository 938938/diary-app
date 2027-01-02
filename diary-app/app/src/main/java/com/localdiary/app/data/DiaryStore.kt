package com.localdiary.app.data

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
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

enum class RestoreResult {
    RESTORED,

    /** 이미 완전히 사라진 일기다. */
    GONE,
    FAILED,
}

/** 합치면서 일기 하나가 어떻게 되었는지. 내용과 상태가 그대로면 [NONE]이다. */
internal enum class Change { ADDED, UPDATED, REVIVED, NONE }

/** [wasHere]는 합치기 전에도 있던 일기인지, [isTrashed]는 합친 뒤에 휴지통에 있는지다. */
internal data class Merged(val change: Change, val wasHere: Boolean, val isTrashed: Boolean)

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
    private val settings: Settings,
    private val time: DiaryTime,
    private val damage: DamageGuard,
    internal val scope: CoroutineScope,
) {
    private val entries = db.entries()
    private val drafts = db.drafts()
    private val lock = Mutex()
    private val open = mutableSetOf<Writing>()

    /** 시스템이 되살린 화면이 이어 쓸 글이다. 그 화면이 아직 글을 읽지 않아 [open]에는 없다. */
    private val restoring = mutableSetOf<String>()

    /** 쓰는 중에 일기 파일의 손상이 드러났다. 파일은 다음에 켤 때 옮기므로 그때까지 쓰는 글은 [damage]에 보관하고 DB는 바꾸지 않는다. */
    internal val isDamaged: Boolean get() = damage.found.value

    init {
        scope.launch {
            damage.found.first { it }
            // DB에 있는 임시 글은 파일을 옮길 때 가져온다.
            inOrder { open.filter { it.isChanged }.forEach { rescue(it.uid, it.date, it.text) } }
        }
    }

    /** 지금 열려 있는 쓰기 화면과 입력칸이 맡은 uid. */
    val openUids: Set<String> get() = open.mapTo(mutableSetOf()) { it.uid }

    /**
     * [inOrder]는 부른 스레드에서 시작하므로, 다른 스레드에서도 부르는 일은 차례를 잡은 뒤 여기로 읽는다.
     * [scope]와 같은 `Main.immediate`를 쓰면 이미 그곳에 있다고 보고 스레드를 옮기지 않는다.
     */
    private suspend fun <T> onMain(read: () -> T): T = withContext(Dispatchers.Main) { read() }

    fun watchDate(date: LocalDate): Flow<List<Entry>> = entries.watchDate(date)

    /** [from]부터 [to]까지 날짜마다 일기가 몇 개인지. */
    fun watchCounts(from: LocalDate, to: LocalDate): Flow<Map<LocalDate, Int>> =
        entries.watchCounts(from, to).map { days -> days.associate { it.date to it.count } }

    /** [month]와 앞뒤 달의 날짜별 일기 수. 달력을 옆으로 밀 때 옆 달의 점도 바로 보이게 한다. */
    fun watchCountsAround(month: YearMonth): Flow<Map<LocalDate, Int>> =
        watchCounts(month.minusMonths(1).atDay(1), month.plusMonths(1).atEndOfMonth())

    /** 휴지통의 일기도 보여준다. */
    fun watch(uid: String): Flow<Entry?> = entries.watch(uid)

    fun watchTrash(): Flow<List<Entry>> = entries.watchTrash()

    /** 백업할 수 있는 일기의 수. 본문이 빈 일기는 백업에 넣지 않으므로 세지 않는다. */
    fun watchCount(): Flow<EntryCount> = entries.watchCount().map { all ->
        val blank = entries.maybeBlank(BLANKS).filter { !hasDiaryText(it.content) }
        val trashed = blank.count { it.trashDaysLeft != null }
        EntryCount(entries = all.entries - (blank.size - trashed), trashed = all.trashed - trashed)
    }

    /**
     * 백업하지 않은 일기 가운데 가장 오래전에 고친 것의 `updatedAt`. 모두 백업했으면 `null`이다.
     * 본문이 빈 일기는 백업에 넣지 않으므로 뺀다. 넣으면 백업해도 백업하라는 안내가 사라지지 않는다.
     */
    fun watchOldestNotBackedUp(): Flow<Long?> = entries.watchNotBackedUp().map { all ->
        all.firstOrNull { entry -> entries.content(entry.uid)?.let(::hasDiaryText) ?: false }?.updatedAt
    }.distinctUntilChanged()

    /** [query]가 본문에 있는 일기를 최근 날짜부터. [query]는 [searchQuery]를 거친 비어 있지 않은 글자다. */
    fun watchMatches(query: String): Flow<List<FoundEntry>> = entries.watchMatches(likePattern(query))

    /** 일기에서 [query] 주변의 글. 그 사이에 없어진 일기면 `null`이다. */
    suspend fun excerpt(uid: String, query: String): Excerpt? = entries.content(uid)?.let { content ->
        withContext(Dispatchers.Default) { excerptOf(content, query) }
    }

    /**
     * 글쓰기를 시작한다. 임시 글, 저장된 일기, 빈 글 순서로 찾아 채운다.
     * [newDate]는 새 일기의 날짜다. 고칠 일기가 없거나 읽지 못하면 `null`이다. 이때 빈 글로 열면 안 된다.
     * 그 위에 쓴 글이 저장되면서 읽지 못한 일기를 덮어쓴다.
     * [onDraftFailed]는 임시 저장이 실패한 것을 사용자에게 알려야 할 때 부른다.
     * [onRead]는 읽은 글을 다른 일이 끼어들기 전에 이어서 처리할 때 쓴다.
     */
    suspend fun startWriting(
        uid: String,
        newDate: LocalDate?,
        onRead: suspend (Writing) -> Unit = {},
        onDraftFailed: () -> Unit,
    ): Writing? = lock.withLock {
        // 입력칸이 넘긴 글이면 이제 새 화면이 맡는다.
        open.removeAll { it.uid == uid }
        restoring -= uid
        attempt(null) {
            val draft = findDraft(uid)
            // 손상된 일기를 읽지 못해도 보관한 글은 이어 쓸 수 있다. 그 글은 이 DB에 저장되지 않으므로 일기를 덮어쓰지 않는다.
            val original = if (draft != null && isDamaged) attempt(null) { entries.find(uid) } else entries.find(uid)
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
        }?.also { onRead(it) }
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
        onMain { restoring += except }
        // 손상된 파일은 DB를 처음 열 때 옮기면서 그 안의 임시 글을 보관한다. 그래서 먼저 열고 나서 보관한 글을 가져온다.
        attempt(Unit) { drafts.all() }
        val allTaken = isDamaged || takeRescued()
        val leftovers = attempt(null) { drafts.all() }
            ?: return@inOrder LeftoverResult(savedAny = false, failedAny = true)
        val skip = except + onMain { openUids }
        val results = leftovers.filter { it.uid !in skip }
            .map { draft -> change(SaveResult.FAILED) { db.withTransaction { saveAsEntry(draft) } } }
        LeftoverResult(savedAny = SaveResult.SAVED in results, failedAny = SaveResult.FAILED in results || !allTaken || isDamaged)
    }.await()

    /**
     * 일기를 휴지통으로 옮긴다. 본문, 날짜, 시각, 백업 여부는 그대로 둔다. 실패하면 `false`다.
     * 앱을 켜 둔 채 지난 날을 먼저 센다. 세지 못했는데 옮기면 그 날들이 나중에 이 일기의 30일에서 빠진다.
     */
    suspend fun moveToTrash(uid: String): Boolean = inOrder {
        countTrashDays() && change(false) {
            db.withTransaction {
                // 앞에서 저장하지 못한 글이 남아 있으면 함께 옮긴다. 두고 가면 지운 일기가 다음에 되살아난다.
                if (uid !in openUids) drafts.find(uid)?.let { saveAsEntry(it) }
                entries.moveToTrash(uid)
            }
            true
        }
    }.await()

    /** 휴지통의 일기를 원래 날짜로 되돌린다. 본문, 날짜, 시각, 백업 여부는 그대로 둔다. */
    suspend fun restore(uid: String): RestoreResult = inOrder {
        change(RestoreResult.FAILED) {
            val restored = entries.restore(uid) > 0 || entries.find(uid) != null
            if (restored) RestoreResult.RESTORED else RestoreResult.GONE
        }
    }.await()

    /** 휴지통의 일기를 완전히 지운다. 휴지통에 없는 일기는 건드리지 않는다. 실패하면 `false`다. */
    suspend fun deleteForever(uid: String): Boolean = inOrder {
        withContext(Dispatchers.IO) { damage.markGone(uid) } && change(false) {
            val gone = db.withTransaction {
                entries.deleteForever(uid)
                // 임시 글이 남으면 다음에 앱을 켤 때 지운 일기가 되살아난다.
                (uid !in openUids && entries.find(uid) == null).also { if (it) drafts.delete(uid) }
            }
            // 이미 가져온 글의 기록이 남았을 때도 마찬가지다. 보통은 기록이 없어 아무것도 하지 않는다.
            if (gone) withContext(Dispatchers.IO) { damage.forget(uid) }
            true
        }
    }.await()

    /** 휴지통의 남은 날을 지난 날만큼 줄이고 다 된 일기를 지운다. 앱이 보일 때마다 부른다. 같은 날 여러 번 불러도 한 번만 줄어든다. */
    suspend fun ageTrash() {
        inOrder { countTrashDays() }.await()
    }

    /**
     * 백업할 일기를 휴지통까지 하나씩 [write]에 넘긴다. 넘기는 동안 일기가 바뀌지 않는다. 읽지 못하면 오류를 던진다.
     * 앞에서 일기로 저장하지 못한 글은 다시 저장해 보고, 그래도 안 되면 저장했을 때의 모습으로 넘긴다. 백업에서 빠지지 않게 한다.
     * 본문이 빈 일기는 잃을 글이 없고 복구할 수도 없으므로 넘기지 않는다.
     */
    suspend fun exportEntries(write: (Entry) -> Unit) {
        saveLeftovers(except = emptySet())
        inOrder {
            val skip = onMain { openUids }
            db.withTransaction {
                val rescued = if (isDamaged) withContext(Dispatchers.IO) { damage.rescued() } else emptyList()
                // 같은 글이면 나중에 보관한 것이 남는다.
                val unsaved = (drafts.all() + rescued).filter { it.uid !in skip }.associateByTo(LinkedHashMap()) { it.uid }
                for (uid in entries.allUids()) {
                    val saved = checkNotNull(entries.find(uid))
                    val entry = unsaved.remove(uid)?.let { entryOf(it, saved) } ?: saved
                    if (hasDiaryText(entry.content)) write(entry)
                }
                unsaved.values.forEach { draft -> entryOf(draft, saved = null)?.let(write) }
            }
        }.await()
    }

    /** 확인까지 끝난 백업에 든 일기를 표시한다. 백업하는 사이에 고친 일기는 그대로 둔다. [written]은 uid와 그때의 `updatedAt`이다. */
    suspend fun markBackedUp(written: Map<String, Long>) = inOrder {
        change(Unit) {
            db.withTransaction { for ((uid, updatedAt) in written) entries.markBackedUp(uid, updatedAt) }
        }
    }.await()

    /**
     * 백업 파일의 일기를 합친다(설계 5장). 살아 있는 일기를 지우거나 휴지통으로 옮기지 않는다.
     * 하나라도 실패하면 아무것도 바꾸지 않고 `null`을 돌려준다. 휴지통의 날을 세지 못했을 때도 삭제할 때처럼 그만둔다.
     */
    suspend fun merge(backup: List<BackupEntry>): MergeResult? = inOrder {
        if (!countTrashDays()) return@inOrder null
        val skip = openUids
        change(null) {
            db.withTransaction {
                // 저장하지 못한 글이 남아 있으면 먼저 일기로 만들어 함께 견준다. 두면 다음에 앱을 켤 때 복구한 더 최신 글을 덮어쓴다.
                drafts.all().filter { it.uid !in skip }.forEach { saveAsEntry(it) }
                val merged = backup.map { mergeEntry(it, isBackedUp = true).change }.groupingBy { it }.eachCount()
                fun count(change: Change) = merged[change] ?: 0
                MergeResult(count(Change.ADDED), count(Change.UPDATED), count(Change.REVIVED), count(Change.NONE))
            }
        }
    }.await()

    /**
     * 망가진 파일 [from]에서 꺼낸 일기를 합친다(설계 4.8). [merge]와 같은 규칙이고, 백업 파일에 있다는 증거가 없으므로 백업한 것으로 표시하지 않는다.
     * 지금 쓰고 있는 일기의 더 최신 글이 나오면 바꾸지 않고 따로 넣는다. 바꾸면 쓰기 화면을 닫을 때 그 화면의 옛 글이 덮는다.
     * 일기마다 어떻게 되었는지 `uid`로 돌려준다. 하나라도 실패하면 아무것도 바꾸지 않고 `null`을 돌려준다.
     */
    internal suspend fun mergeSalvaged(from: String, salvaged: List<SalvagedEntry>): Map<String, Merged>? = inOrder {
        if (!countTrashDays()) return@inOrder null
        val (skip, restored) = onMain { openUids to restoring.toSet() }
        val gone = withContext(Dispatchers.IO) { damage.goneFrom(from) }
        change(null) {
            db.withTransaction {
                // 되살아난 화면이 이어 쓸 글은 임시 글이 있을 때만 지킨다. 없으면 그 화면은 합친 뒤의 글을 읽는다.
                val (left, kept) = drafts.all().filter { it.uid !in skip }.partition { it.uid !in restored }
                left.forEach { saveAsEntry(it) }
                val writing = skip + kept.map { it.uid }
                val here = entries.allUids().toHashSet()
                val merged = LinkedHashMap<String, Merged>()
                for (found in salvaged) {
                    val apart = UUID.nameUUIDFromBytes("$from:${found.entry.uid}".toByteArray()).toString()
                    // 전에 합치다가 따로 넣었다. 지금은 닫혀 있어도 보통 방식으로 합치면 같은 글이 둘이 된다.
                    if (apart in here || apart in gone) {
                        if (apart in here) merged[apart] = mergeEntry(found.entry.copy(uid = apart), isBackedUp = false)
                        continue
                    }
                    // 완전히 삭제한 일기다. 그 뒤에 백업에서 복구해 지금 있으면 보통 때처럼 합친다.
                    if (found.uids.any { it in gone && entries.find(it) == null }) continue
                    val whole = found.brokenUid?.let { entries.find(it) }
                    if (whole != null && normalizeDiaryText(whole.content) == found.entry.content) {
                        if (whole.uid !in merged) merged[whole.uid] = Merged(Change.NONE, wasHere = true, whole.trashDaysLeft != null)
                    } else {
                        val mine = if (found.entry.uid in writing) entries.find(found.entry.uid) else null
                        // 한쪽이라도 지우지 않은 일기면 일기로 남긴다(D24).
                        val entry = if (mine == null || !found.entry.replaces(mine)) {
                            found.entry
                        } else {
                            found.entry.copy(uid = apart, trashed = found.entry.trashed && mine.trashDaysLeft != null)
                        }
                        merged[entry.uid] = mergeEntry(entry, isBackedUp = false)
                        here += entry.uid
                    }
                }
                if (merged.values.any { it.change != Change.NONE } && !withContext(Dispatchers.IO) { damage.promiseNotice() }) {
                    throw IOException("안내할 것이 있다고 기록하지 못함")
                }
                merged
            }
        }
    }.await()

    /**
     * 앱 범위에서 부른 순서대로 하나씩 실행한다. 부른 화면이 닫혀도 끝까지 간다.
     * UNDISPATCHED여야 부르는 순간에 차례를 잡는다. 기본값이면 나중에 부른 일이 먼저 실행될 수 있다.
     */
    internal fun <T> inOrder(block: suspend () -> T): Deferred<T> =
        scope.async(start = CoroutineStart.UNDISPATCHED) { lock.withLock { block() } }

    // 아래 함수는 모두 inOrder 안에서만 부른다.

    /**
     * 앱이 스스로 일기를 지우는 곳은 여기뿐이다(설계 4.7, D23). 오늘 날짜를 기록했으면 `true`다.
     *
     * 날짜를 파일에 먼저 기록하고 그다음에 줄인다. 그 사이에 꺼지거나 DB가 실패하면 그만큼 덜 줄어들 뿐이다.
     * 순서를 바꾸면 같은 날을 켤 때마다 다시 줄인다. 기록이 없거나 읽을 수 없으면 오늘부터 센다.
     * 망가진 파일에서 일기를 다 꺼내기 전에는 날짜만 기록한다(설계 4.8).
     */
    private suspend fun countTrashDays(): Boolean {
        val today = time.today()
        val checked = withContext(Dispatchers.IO) {
            val last = settings.trashCheckedDate()
            if (!settings.recordTrashChecked(today)) return@withContext null
            if (last == null || damage.isSalvageLeft()) today else last
        } ?: return false
        // 폰의 날짜가 뒤로 갔으면 0이다. Int로 바꾸기 전에 양쪽을 막아야 깨진 기록의 아주 먼 날짜가 넘쳐 큰 양수가 되지 않는다.
        val passed = ChronoUnit.DAYS.between(checked, today).coerceIn(0, MAX_TRASH_STEP.toLong()).toInt()
        if (passed > 0) {
            change(Unit) {
                db.withTransaction {
                    entries.countDown(passed)
                    entries.deleteExpired()
                }
            }
        }
        return true
    }

    internal suspend fun putDraft(uid: String, date: LocalDate, text: String): Boolean {
        val put = change(false) {
            db.withTransaction { drafts.put(nextDraft(uid, date, text)) }
            true
        }
        return put || isDamaged && rescue(uid, date, text)
    }

    internal suspend fun save(uid: String, date: LocalDate, text: String): SaveResult {
        val result = change(SaveResult.FAILED) { db.withTransaction { saveAsEntry(nextDraft(uid, date, text)) } }
        if (isDamaged) rescue(uid, date, text)
        return result
    }

    internal suspend fun deleteDraft(uid: String): Boolean {
        val deleted = attempt(false) {
            drafts.delete(uid)
            true
        }
        return if (isDamaged) withContext(Dispatchers.IO) { damage.forget(uid) } else deleted
    }

    /**
     * 손상된 DB 대신 따로 보관한다. 시각을 DB에 있는 일기와 다른 임시 글보다 뒤로 두어, 파일이 멀쩡했던 것으로 밝혀졌을 때 [takeRescued]가
     * 더 새로운 글인지 시각만으로 가릴 수 있게 한다. 처음 쓴 시각은 원래 일기의 것을 지킨다. 새 파일에는 원래 일기가 없다.
     */
    private suspend fun rescue(uid: String, date: LocalDate, text: String): Boolean {
        val draft = nextDraft(uid, date, text)
        val saved = attempt(null) { entries.find(uid) }
        val older = listOfNotNull(
            saved?.updatedAt,
            attempt(null) { drafts.find(uid) }?.takeIf { it.date != draft.date || it.content != draft.content }?.updatedAt,
        )
        val updatedAt = older.fold(draft.updatedAt) { latest, old -> maxOf(latest, old + 1) }
        return withContext(Dispatchers.IO) { damage.rescue(draft.copy(createdAt = saved?.createdAt ?: draft.createdAt, updatedAt = updatedAt)) }
    }

    /**
     * 지난번에 보관한 글을 임시 글로 가져온다. 하나라도 가져오지 못하면 `false`이고 다음에 켤 때 다시 가져온다. 보관한 글이 없으면 아무것도 하지 않는다.
     * 연 파일이 손상되지 않았다고 확인하지 못했으면 가져오지 않고 그대로 둔다.
     * 이미 가져온 글이거나 그 뒤에 고친 일기가 있으면 건드리지 않는다. 그래서 보관한 기록을 지우지 못해도 새 글을 덮어쓰지 않는다.
     */
    private suspend fun takeRescued(): Boolean = withContext(Dispatchers.IO) { damage.rescued() }.map { rescued ->
        damage.canTakeRescued && change(false) {
            db.withTransaction {
                val newest = maxOf(
                    entries.find(rescued.uid)?.updatedAt ?: Long.MIN_VALUE,
                    drafts.find(rescued.uid)?.updatedAt ?: Long.MIN_VALUE,
                )
                if (newest < rescued.updatedAt) drafts.put(rescued)
            }
            withContext(Dispatchers.IO) { damage.forget(rescued.uid) }
            true
        }
    }.all { it }

    private suspend fun findDraft(uid: String): Draft? =
        if (!isDamaged) {
            drafts.find(uid)
        } else {
            withContext(Dispatchers.IO) { damage.rescued(uid) } ?: attempt(null) { drafts.find(uid) }
        }

    internal fun finished(writing: Writing) {
        open -= writing
    }

    /** 내용이 그대로면 마지막으로 입력한 시각을 지킨다. */
    private suspend fun nextDraft(uid: String, date: LocalDate, typed: String): Draft {
        val text = storableText(typed)
        val last = findDraft(uid)
        val now = time.now()
        return when {
            last == null -> Draft(uid, date, text, createdAt = now, updatedAt = now)
            last.date == date && last.content == text -> last
            else -> last.copy(date = date, content = text, updatedAt = now)
        }
    }

    /** 합치면 [mine]의 글이나 날짜가 이것으로 바뀌는지. */
    private fun BackupEntry.replaces(mine: Entry) =
        updatedAt > mine.updatedAt && (date != mine.date || normalizeDiaryText(content) != normalizeDiaryText(mine.content))

    /** 일기 하나를 합친다. [isBackedUp]은 [file]의 내용이 백업 파일에 들어 있는지다. */
    private suspend fun mergeEntry(file: BackupEntry, isBackedUp: Boolean): Merged {
        val content = normalizeDiaryText(file.content)
        val mine = entries.find(file.uid)
        if (mine == null) {
            entries.insert(
                Entry(
                    uid = file.uid,
                    date = file.date,
                    content = content,
                    createdAt = file.createdAt,
                    updatedAt = file.updatedAt,
                    trashDaysLeft = if (file.trashed) TRASH_DAYS else null,
                    backedUp = isBackedUp,
                ),
            )
            return Merged(Change.ADDED, wasHere = false, file.trashed)
        }
        val sameText = mine.date == file.date && normalizeDiaryText(mine.content) == content
        val newer = file.updatedAt > mine.updatedAt
        val latest = if (newer) {
            mine.copy(date = file.date, content = content, createdAt = file.createdAt, updatedAt = file.updatedAt)
        } else {
            mine
        }
        val merged = latest.copy(
            // 한쪽이라도 지우지 않은 일기면 일기로 남긴다(D24).
            trashDaysLeft = if (file.trashed) mine.trashDaysLeft else null,
            backedUp = if (isBackedUp) {
                mine.backedUp || newer || sameText && file.updatedAt == mine.updatedAt
            } else {
                mine.backedUp && !newer
            },
        )
        when {
            newer -> entries.update(merged)
            merged != mine -> entries.setState(mine.id, merged.trashDaysLeft, merged.backedUp)
        }
        val change = when {
            mine.trashDaysLeft != null && merged.trashDaysLeft == null -> Change.REVIVED
            newer && !sameText -> Change.UPDATED
            else -> Change.NONE
        }
        return Merged(change, wasHere = true, merged.trashDaysLeft != null)
    }

    /** 일기로 저장하는 규칙은 [entryOf] 하나뿐이다(설계 4.2). 트랜잭션 안에서 부른다. */
    private suspend fun saveAsEntry(draft: Draft): SaveResult {
        val saved = entries.find(draft.uid)
        val entry = entryOf(draft, saved)
        val result = when {
            entry == null -> if (saved == null) SaveResult.EMPTY else SaveResult.KEPT_ORIGINAL
            entry == saved -> SaveResult.UNCHANGED
            else -> {
                when {
                    saved == null -> entries.insert(entry)
                    entry.updatedAt == saved.updatedAt -> entries.setState(saved.id, entry.trashDaysLeft, entry.backedUp)
                    else -> entries.update(entry)
                }
                SaveResult.SAVED
            }
        }
        drafts.delete(draft.uid)
        return result
    }

    /** DB를 바꾼다. 손상된 파일에 쓴 것은 다음에 켤 때 파일과 함께 치워지므로, 썼더라도 실패로 본다. */
    private suspend inline fun <T> change(onFailure: T, block: () -> T): T {
        if (isDamaged) return onFailure
        val result = attempt(onFailure, block)
        return if (isDamaged) onFailure else result
    }

    private suspend inline fun <T> attempt(onFailure: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("Diary", "일기 DB 작업 실패", e)
        // 트랜잭션을 시작하거나 마칠 때의 손상은 콜백으로 오지 않는다.
        if (e.isDamage()) withContext(Dispatchers.IO) { damage.report() }
        onFailure
    }

    private companion object {
        /** 빈 글에 있을 수 있는 모든 글자. SQLite가 맨 앞의 U+FEFF를 버리므로 빈칸이 앞에 오게 한다. */
        val BLANKS by lazy {
            " " + ('\u0000'..'\uFFFE').filter { it.isWhitespace() || it == '\uFEFF' || it == '\uFFFE' }.joinToString("")
        }
    }
}

/** [draft]를 일기로 저장한 모습. [saved]는 지금 저장된 같은 일기다. 빈 글이라 저장할 것이 없으면 `null`이다. */
internal fun entryOf(draft: Draft, saved: Entry?): Entry? {
    val content = normalizeDiaryText(draft.content)
    return when {
        !hasDiaryText(content) -> null
        saved == null -> Entry(
            uid = draft.uid,
            date = draft.date,
            content = content,
            createdAt = draft.createdAt,
            updatedAt = draft.updatedAt,
        )
        content != normalizeDiaryText(saved.content) || draft.date != saved.date -> saved.copy(
            date = draft.date,
            content = content,
            // 폰 시계가 뒤로 가도 나중에 고친 쪽이 복구할 때 이기게 한다.
            updatedAt = maxOf(draft.updatedAt, saved.updatedAt + 1),
            trashDaysLeft = null,
            backedUp = false,
        )
        else -> saved.copy(trashDaysLeft = null)
    }
}
