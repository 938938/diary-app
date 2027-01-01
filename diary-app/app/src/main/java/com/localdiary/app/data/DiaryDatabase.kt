package com.localdiary.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

/** 지운 일기가 휴지통에 머무는 날 수. */
const val TRASH_DAYS = 30

/** 휴지통의 남은 날을 한 번에 줄이는 가장 큰 수(D23). 폰의 날짜가 잘못되어도 휴지통이 한꺼번에 비지 않는다. */
const val MAX_TRASH_STEP = 7

/** 휴지통에서 날을 세는 일기. 아직 일기로 저장하지 못한 임시 글이 있으면 다음에 되살아나므로 세지도 지우지도 않는다. */
private const val COUNTED_TRASH = "trashDaysLeft IS NOT NULL AND uid NOT IN (SELECT uid FROM drafts)"

/** 저장된 일기. */
@Entity(tableName = "entries", indices = [Index("uid", unique = true), Index("date", "createdAt")])
data class Entry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 바뀌지 않는 UUID. 백업을 합칠 때 같은 일기인지 판단한다. */
    val uid: String,
    /** 사용자가 고른 날짜. 시각에서 계산하지 않는다. */
    val date: LocalDate,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 휴지통에 남은 날. 비어 있으면 지우지 않은 일기다. */
    val trashDaysLeft: Int? = null,
    /** 지금 내용이 백업 파일에 들어 있는지. */
    @ColumnInfo(defaultValue = "0") val backedUp: Boolean = false,
)

/** 쓰는 중인 글의 임시 저장. 본문은 정리하지 않고 쓰던 그대로 둔다. */
@Entity(tableName = "drafts")
data class Draft(
    /** 저장될 일기의 uid. entries에 같은 uid가 있으면 수정, 없으면 새 일기다. */
    @PrimaryKey val uid: String,
    val date: LocalDate,
    val content: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 하루에 쓴 일기의 수. */
data class DateCount(val date: LocalDate, val count: Int)

/** 일기를 마지막으로 고친 시각. */
data class EditTime(val uid: String, val updatedAt: Long)

data class BlankEntry(val content: String, val trashDaysLeft: Int?)

@Dao
interface EntryDao {
    @Query("SELECT * FROM entries WHERE trashDaysLeft IS NULL AND date = :date ORDER BY createdAt ASC, id ASC")
    fun watchDate(date: LocalDate): Flow<List<Entry>>

    /** 일기가 없는 날은 나오지 않는다. */
    @Query(
        "SELECT date, COUNT(*) AS count FROM entries " +
            "WHERE trashDaysLeft IS NULL AND date BETWEEN :from AND :to GROUP BY date",
    )
    fun watchCounts(from: LocalDate, to: LocalDate): Flow<List<DateCount>>

    /** 휴지통의 일기도 찾는다. */
    @Query("SELECT * FROM entries WHERE uid = :uid")
    fun watch(uid: String): Flow<Entry?>

    /** 최근에 지운 일기부터. */
    @Query("SELECT * FROM entries WHERE trashDaysLeft IS NOT NULL ORDER BY trashDaysLeft DESC, id DESC")
    fun watchTrash(): Flow<List<Entry>>

    /** 본문에 [pattern]이 있는 일기. 본문을 함께 읽으면 긴 일기가 많을 때 메모리가 모자라므로 [content]로 따로 읽는다. */
    @Query(
        "SELECT uid, date, updatedAt FROM entries WHERE trashDaysLeft IS NULL AND content LIKE :pattern ESCAPE '\\' " +
            "ORDER BY date DESC, createdAt DESC, id DESC",
    )
    fun watchMatches(pattern: String): Flow<List<FoundEntry>>

    @Query("SELECT content FROM entries WHERE uid = :uid")
    suspend fun content(uid: String): String?

    /** 휴지통의 일기도 찾는다. */
    @Query("SELECT * FROM entries WHERE uid = :uid")
    suspend fun find(uid: String): Entry?

    /** 휴지통의 일기까지 모두. 본문을 한꺼번에 읽으면 메모리가 모자랄 수 있어 [find]로 하나씩 읽는다. */
    @Query("SELECT uid FROM entries ORDER BY date ASC, createdAt ASC, id ASC")
    suspend fun allUids(): List<String>

    @Query("SELECT COUNT(*) - COUNT(trashDaysLeft) AS entries, COUNT(trashDaysLeft) AS trashed FROM entries")
    fun watchCount(): Flow<EntryCount>

    /** 본문이 비어 보이는 일기. 빈 글인지는 [hasDiaryText]로 다시 판정한다. [blanks]는 앞뒤에서 떼어 볼 글자다. */
    @Query("SELECT content, trashDaysLeft FROM entries WHERE trim(content, :blanks) = ''")
    suspend fun maybeBlank(blanks: String): List<BlankEntry>

    /** 백업하지 않은 일기를 고친 지 오래된 것부터. 휴지통의 일기는 뺀다. 본문은 [content]로 따로 읽는다. */
    @Query("SELECT uid, updatedAt FROM entries WHERE trashDaysLeft IS NULL AND backedUp = 0 ORDER BY updatedAt ASC")
    fun watchNotBackedUp(): Flow<List<EditTime>>

    /** 본문을 다시 쓰지 않고 휴지통과 백업 여부만 바꾼다. */
    @Query("UPDATE entries SET trashDaysLeft = :trashDaysLeft, backedUp = :backedUp WHERE id = :id")
    suspend fun setState(id: Long, trashDaysLeft: Int?, backedUp: Boolean)

    /** 그 뒤에 고친 일기는 `updatedAt`이 달라 바뀌지 않는다. */
    @Query("UPDATE entries SET backedUp = 1 WHERE uid = :uid AND updatedAt = :updatedAt AND backedUp = 0")
    suspend fun markBackedUp(uid: String, updatedAt: Long)

    @Insert
    suspend fun insert(entry: Entry)

    /** 본문까지 모두 다시 쓴다. [normalizeDiaryText]를 거친 본문이어야 한다. 아니면 SQLite가 글자를 바꿀 수 있다. */
    @Update
    suspend fun update(entry: Entry)

    @Query("UPDATE entries SET trashDaysLeft = $TRASH_DAYS WHERE trashDaysLeft IS NULL AND uid = :uid")
    suspend fun moveToTrash(uid: String)

    /** 되살린 일기의 수. 휴지통에 없으면 0이다. */
    @Query("UPDATE entries SET trashDaysLeft = NULL WHERE trashDaysLeft IS NOT NULL AND uid = :uid")
    suspend fun restore(uid: String): Int

    // 일기의 행을 지우는 명령은 아래의 두 개뿐이다. 둘 다 휴지통에 있는 일기만 지운다.

    @Query("DELETE FROM entries WHERE trashDaysLeft IS NOT NULL AND uid = :uid")
    suspend fun deleteForever(uid: String)

    @Query("DELETE FROM entries WHERE trashDaysLeft <= 0 AND $COUNTED_TRASH")
    suspend fun deleteExpired()

    @Query("UPDATE entries SET trashDaysLeft = trashDaysLeft - :days WHERE $COUNTED_TRASH")
    suspend fun countDown(days: Int)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE uid = :uid")
    suspend fun find(uid: String): Draft?

    @Query("SELECT * FROM drafts ORDER BY createdAt ASC")
    suspend fun all(): List<Draft>

    @Upsert
    suspend fun put(draft: Draft)

    @Query("DELETE FROM drafts WHERE uid = :uid")
    suspend fun delete(uid: String)
}

class DateConverter {
    @TypeConverter
    fun toText(date: LocalDate): String = date.toString()

    @TypeConverter
    fun toDate(text: String): LocalDate = LocalDate.parse(text)
}

@Database(entities = [Entry::class, Draft::class], version = 1, exportSchema = true)
@TypeConverters(DateConverter::class)
abstract class DiaryDatabase : RoomDatabase() {
    abstract fun entries(): EntryDao
    abstract fun drafts(): DraftDao

    companion object {
        const val FILE_NAME = "diary.db"

        fun open(context: Context): DiaryDatabase =
            Room.databaseBuilder(context, DiaryDatabase::class.java, FILE_NAME)
                .openHelperFactory(KeepDamagedFileFactory())
                .build()
    }
}

/**
 * 기본 설정은 DB 파일이 손상되면 파일을 지우고 오류 없이 빈 DB를 연다. 일기가 모두 사라지는 것과 같다.
 * androidx.sqlite 2.6.2에서 파일을 지우는 길은 아래의 두 가지다. 둘 다 막아 읽기와 쓰기가 오류로 끝나게 한다.
 * - 손상을 알리는 콜백의 기본 동작: [KeepDamagedFile]에서 아무것도 하지 않는다.
 * - 열기가 거듭 실패하면 지우고 새로 만들기: `allowDataLossOnRecovery(false)`. 기본값도 `false`지만 바뀌지 않게 적는다.
 */
private class KeepDamagedFileFactory : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                .name(configuration.name)
                .callback(KeepDamagedFile(configuration.callback))
                .noBackupDirectory(configuration.useNoBackupDirectory)
                .allowDataLossOnRecovery(false)
                .build(),
        )
}

private class KeepDamagedFile(private val room: SupportSQLiteOpenHelper.Callback) :
    SupportSQLiteOpenHelper.Callback(room.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        room.onUpgrade(db, oldVersion, newVersion)

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        room.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase) = Unit
}
