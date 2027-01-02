package com.localdiary.app.data

import android.database.Cursor
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** 일기의 번호는 1부터 늘어난다. 이보다 큰 번호는 망가진 값으로 보고, 인덱스에 있을 때만 읽어 본다. */
private const val MAX_ID = 200_000L

/** 가장 큰 번호를 알 수 없을 때 읽어 보는 데까지. */
private const val UNKNOWN_MAX_ID = 20_000L

/** 본문 한도의 글이 UTF-8로 가장 길어진 크기. 이보다 길면 읽어도 한도를 넘고, 아주 길면 커서가 담지 못한다. */
private const val MAX_CONTENT_BYTES = MAX_RESTORED_LENGTH * 3

/** 망가진 파일에서 꺼낸 일기. [brokenUid]는 온전하지 않아 새 `uid`로 만든 일기의, 파일에 적혀 있던 `uid`다(D37). */
internal class SalvagedEntry(val entry: BackupEntry, val isBroken: Boolean, val brokenUid: String?) {
    val uids: List<String> get() = listOfNotNull(entry.uid, brokenUid)
}

/**
 * 사본을 다시 읽어도 마찬가지인 오류인지. 입출력 오류나 메모리 부족은 여기에 들지 않는다.
 * - 표를 찾지 못하거나 형식을 모르는 오류에는 따로 정해진 종류가 없다.
 * - 예전 SQLite는 망가진 페이지에 아주 큰 페이지 번호가 적혀 있으면 공간이 모자란다는 오류를 낸다. 읽기만 하므로 정말 모자란 것일 수 없다.
 */
internal fun SQLiteException.isUnreadable() = isDamage() || this is SQLiteBlobTooBigException || this is SQLiteFullException ||
    javaClass == SQLiteException::class.java

/**
 * 망가진 파일의 사본에서 읽을 수 있는 일기를 모은다(설계 4.8). 새 일기 파일은 모른다.
 *
 * 번호를 하나씩 읽는다. 여러 행을 한 커서로 읽으면 망가진 곳에서 앞의 행까지 잃고 그 뒤로 넘어가지도 못한다.
 * 손상이 아닌 오류는 그대로 던진다. 잠깐 읽지 못한 것을 "읽을 수 없는 일기"로 굳히지 않는다.
 *
 * [read]는 사본을 여는 방법을 바꿔 여러 번 부를 수 있고, 다 부른 뒤에 [finish]를 부른다.
 */
internal class DamagedReader(
    /** 원본 파일의 이름. 온전하지 않은 일기의 `uid`를 만든다. 다시 읽어도 같은 값이 나온다. */
    private val name: String,
    /** 원본 파일이 마지막으로 바뀐 시각. 일기의 시각을 읽을 수 없을 때 쓴다. */
    private val modifiedAt: Long,
    private val zone: ZoneId,
    /** 시간이 다 되었는지. 그때까지 읽은 것만 쓴다. */
    private val isTimeUp: () -> Boolean,
    /** 모은 글이 이만큼(글자 수)을 넘으면 [emit]으로 넘긴다. 메모리가 모자라지 않게 한다. */
    private val batchLength: Int,
    /** 일기 하나를 읽기 전마다 부른다. */
    private val beforeRow: suspend () -> Unit,
    private val emit: suspend (List<SalvagedEntry>) -> Unit,
) {
    /** 읽지 못한 부분이 있다. */
    var isMissing = false
        private set

    /** 일기 표에서 읽은 것이 있다. */
    var hasEntries = false
        private set

    private val batch = LinkedHashMap<String, SalvagedEntry>()
    private var length = 0

    /** 지금까지 모은 온전한 일기의 `updatedAt`. 같은 `uid`가 둘 이상이면 가장 최근의 것만 쓴다. */
    private val newest = HashMap<String, Long>()

    /** 온전한 임시 글. */
    private val drafts = LinkedHashMap<String, Draft>()
    private val brokenDrafts = LinkedHashMap<String, SalvagedEntry>()

    /** 파일의 앞부분이 망가져 다른 방법으로 읽는다. */
    fun expectMissing() {
        isMissing = true
    }

    suspend fun read(db: SQLiteDatabase) {
        // 머리글의 글자 방식이 망가졌으면 모든 글이 다른 글자로 읽힌다.
        if (read { db.rows("PRAGMA encoding") { it.getString(0) } }?.singleOrNull() != "UTF-8") return
        readTable(db, "drafts", "trashDaysLeft" to "NULL", listOf("sqlite_autoindex_drafts_1"), sequence = null) { id, row ->
            val found = check(row, "draft:$id")
            if (found.isBroken) {
                brokenDrafts[found.entry.uid] = found
            } else {
                val draft = with(found.entry) { Draft(uid, date, content, createdAt, updatedAt) }
                if (draft.updatedAt > (drafts[draft.uid]?.updatedAt ?: Long.MIN_VALUE)) drafts[draft.uid] = draft
            }
        }
        readTable(
            db, "entries", "trashDaysLeft" to "CASE typeof(trashDaysLeft) WHEN 'integer' THEN 1 END",
            listOf("index_entries_uid", "index_entries_date_createdAt"), sequence = "entries",
        ) { id, row ->
            hasEntries = true
            val found = check(row, "$id")
            val draft = if (found.isBroken) null else drafts[found.entry.uid]
            add(if (draft == null) found else found.with(draft))
        }
    }

    /** 일기의 행을 읽지 못한 임시 글은 그것만으로 일기가 된다. */
    suspend fun finish() {
        for (draft in drafts.values) if (draft.uid !in newest) add(SalvagedEntry(checkNotNull(entryOf(draft, null)).toBackup(), isBroken = false, brokenUid = null))
        for (draft in brokenDrafts.values) add(draft)
        flush()
    }

    private suspend fun add(found: SalvagedEntry) {
        val entry = found.entry
        if (!found.isBroken) {
            val before = newest[entry.uid]
            if (before != null && before >= entry.updatedAt) return
            newest[entry.uid] = entry.updatedAt
        }
        batch[entry.uid] = found
        length += entry.content.length
        if (length > batchLength) flush()
    }

    private suspend fun flush() {
        if (batch.isNotEmpty()) emit(batch.values.toList())
        batch.clear()
        length = 0
    }

    /** 저장하지 못한 임시 글을 일기로 저장한 모습으로 바꾼다. */
    private fun SalvagedEntry.with(draft: Draft): SalvagedEntry {
        val saved = with(entry) {
            Entry(uid = uid, date = date, content = content, createdAt = createdAt, updatedAt = updatedAt, trashDaysLeft = if (trashed) TRASH_DAYS else null)
        }
        return SalvagedEntry(checkNotNull(entryOf(draft, saved)).toBackup(), isBroken = false, brokenUid = null)
    }

    private fun Entry.toBackup() = BackupEntry(uid, date, content, createdAt, updatedAt, trashDaysLeft != null)

    // 표 하나

    private suspend fun readTable(
        db: SQLiteDatabase,
        table: String,
        trashed: Pair<String, String>,
        indexes: List<String>,
        sequence: String?,
        onRow: suspend (id: Long, row: Row) -> Unit,
    ) {
        val sql = "SELECT ${text("uid", 40)}, ${text("date", 40)}, ${integer("createdAt")}, ${integer("updatedAt")}, ${trashed.second}, " +
            "CASE WHEN typeof(content) = 'text' AND length(CAST(content AS BLOB)) <= $MAX_CONTENT_BYTES THEN CAST(content AS BLOB) END " +
            "FROM $table WHERE rowid = CAST(? AS INTEGER)"
        val indexed = sortedSetOf<Long>()
        for (id in idsToRead(db, table, indexes, sequence, indexed)) {
            if (isTimeUp()) {
                isMissing = true
                return
            }
            beforeRow()
            val rows = read { db.rows(sql, "$id", read = ::Row) }
            val row = rows?.firstOrNull()
            when {
                // 읽다가 손상이 드러났거나, 인덱스에는 있는데 표에 없거나, 글을 읽지 못했다.
                rows == null || row == null && id in indexed || row != null && row.content == null -> isMissing = true
                row == null -> Unit
                hasDiaryText(checkNotNull(row.content)) -> onRow(id, row)
            }
        }
    }

    /** 읽어 볼 번호. 인덱스에서 찾은 번호를 [indexed]에 넣는다. 날짜와 글은 인덱스에서 읽지 않는다. */
    private fun idsToRead(
        db: SQLiteDatabase,
        table: String,
        indexes: List<String>,
        sequence: String?,
        indexed: MutableSet<Long>,
    ): Sequence<Long> {
        fun number(sql: String): List<Long?>? = read { db.rows(sql) { if (it.isNull(0)) null else it.getLong(0) } }
        val issued = sequence?.let { number("SELECT seq FROM sqlite_sequence WHERE name = '$it'") }?.firstOrNull()
        val last = number("SELECT MAX(rowid) FROM $table")
        // 모두 불러야 하므로 any로 줄이지 않는다.
        val hasWholeIndex = indexes.map { readIndex(db, table, it, indexed) }.any { it }
        val top = (listOf(issued, last?.firstOrNull()) + indexed).filterNotNull().filter { it in 1..MAX_ID }.maxOrNull() ?: 0
        // 인덱스를 앞부분만 읽었으면 거기에 있는 가장 큰 번호가 전체에서 가장 큰 것은 아니다.
        val isKnown = issued in 1..MAX_ID || last != null || hasWholeIndex
        if (!isKnown) isMissing = true
        return (1..(if (isKnown) top else maxOf(top, UNKNOWN_MAX_ID))).asSequence() + indexed.filter { it !in 1..MAX_ID }
    }

    private operator fun LongRange.contains(number: Long?) = number != null && number >= first && number <= last

    /** 인덱스에 있는 번호를 망가진 곳 앞까지 모은다. 끝까지 읽었으면 `true`다. */
    private fun readIndex(db: SQLiteDatabase, table: String, index: String, ids: MutableSet<Long>): Boolean {
        var offset = 0
        var limit = 100
        var hasFailed = false
        while (limit > 0) {
            val read = read { db.rows("SELECT rowid FROM $table INDEXED BY $index LIMIT $limit OFFSET $offset") { it.getLong(0) } }
            if (read == null) {
                // 한꺼번에 읽은 것은 모두 잃으므로 줄여 가며 망가진 곳 바로 앞까지 읽는다.
                hasFailed = true
                limit /= 2
                continue
            }
            ids += read
            offset += read.size
            if (read.size < limit) return true
            if (!hasFailed) limit = minOf(limit * 2, 5_000)
        }
        return false
    }

    /** 손상 때문에 읽지 못했으면 `null`이다. */
    private fun <T> read(block: () -> List<T>): List<T>? = try {
        block()
    } catch (e: SQLiteException) {
        if (e.isUnreadable()) null else throw e
    } catch (e: IllegalStateException) {
        // 안드로이드 8은 한 행이 너무 커서 읽지 못하면 이 오류를 낸다.
        null
    }

    // 행 하나

    /** 글자로 저장된 값을 바이트로 읽는다. 잘못된 UTF-8을 커서가 바꾸는 방법은 안드로이드 버전마다 달라, 망가진 글자를 알아보지 못할 수 있다. */
    private fun text(column: String, max: Int) = "CASE typeof($column) WHEN 'text' THEN substr(CAST($column AS BLOB), 1, $max) END"

    private fun integer(column: String) = "CASE typeof($column) WHEN 'integer' THEN $column END"

    private class Row(cursor: Cursor) {
        val uid = cursor.text(0)
        val date = cursor.text(1)
        val createdAt = cursor.number(2)
        val updatedAt = cursor.number(3)
        val isTrashed = !cursor.isNull(4)

        /** 정리한 글. 읽을 수 없거나 너무 길면 `null`이다. */
        val content = cursor.text(5)?.let(::normalizeDiaryText)?.takeIf { it.length <= MAX_RESTORED_LENGTH }

        private fun Cursor.text(column: Int) = if (isNull(column)) null else String(getBlob(column) ?: ByteArray(0), Charsets.UTF_8)

        private fun Cursor.number(column: Int) = if (isNull(column)) null else getLong(column)
    }

    /** 온전하지 않은 값은 정해 둔 순서로 채우고 새 `uid`를 준다. [id]는 이 파일에서 하나뿐이다. */
    private fun check(row: Row, id: String): SalvagedEntry {
        val content = checkNotNull(row.content)
        val uid = row.uid?.takeIf(UID::matches)
        val date = row.date?.let(::toDate)
        val createdAt = row.createdAt?.takeIf { it in TIMES }
        val updatedAt = row.updatedAt?.takeIf { it in TIMES }
        val isBroken = uid == null || date == null || createdAt == null || updatedAt == null || content.any { it == '\uFFFD' || it == '\u0000' }
        val entry = BackupEntry(
            uid = if (isBroken) "${UUID.nameUUIDFromBytes("$name:$id".toByteArray())}" else checkNotNull(uid),
            // 날짜를 시각에서 계산하지 않는다는 원칙의 하나뿐인 예외다.
            date = date ?: listOfNotNull(createdAt, updatedAt, modifiedAt).map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                .let { dates -> dates.find { it in DIARY_DATES } ?: dates.last().coerceIn(DIARY_DATES) },
            content = content,
            createdAt = createdAt ?: updatedAt ?: modifiedAt,
            updatedAt = updatedAt ?: createdAt ?: modifiedAt,
            trashed = row.isTrashed,
        )
        return SalvagedEntry(entry, isBroken, brokenUid = uid.takeIf { isBroken })
    }

    private fun toDate(text: String): LocalDate? = try {
        LocalDate.parse(text).takeIf { it in DIARY_DATES }
    } catch (e: DateTimeException) {
        null
    }

    private fun <T> SQLiteDatabase.rows(sql: String, vararg args: String, read: (Cursor) -> T): List<T> =
        rawQuery(sql, args).use { buildList { while (it.moveToNext()) add(read(it)) } }
}
