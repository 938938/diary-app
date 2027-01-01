package com.localdiary.app.data

import android.content.Context
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.await
import com.localdiary.app.breakEntryDeletes
import com.localdiary.app.breakEntryWrites
import com.localdiary.app.breakReads
import com.localdiary.app.breakSettingsWrites
import com.localdiary.app.draftTexts
import com.localdiary.app.entryRows
import com.localdiary.app.repairEntryDeletes
import com.localdiary.app.repairEntryWrites
import com.localdiary.app.repairReads
import com.localdiary.app.repairSettingsWrites
import com.localdiary.app.trashCheckedOnDisk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/** 휴지통의 남은 날 줄이기(설계 4.7), 되살리기, 완전히 삭제. 시계는 2027년 1월 15일 오전 9시에서 시작한다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class TrashStoreTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val store get() = app.store

    @After
    fun makeWritable() = app.repairSettingsWrites()

    // 남은 날 줄이기

    @Test
    fun `매일 열면 29일째에는 남아 있고 30일째에 지워지며 같은 날 여러 번 열어도 한 번만 줄어든다`() {
        add("지울 일기")
        age()
        assertTrue(await { store.moveToTrash("지울 일기") })
        for (day in 1..29) {
            app.clock.advance(Duration.ofDays(1))
            repeat(3) { age() }
            assertEquals("${day}일째", 30 - day, daysLeft("지울 일기"))
        }
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `며칠 만에 열면 지난 날만큼, 아무리 오래 지났어도 7일까지만 줄어든다`() {
        add("a", trashDaysLeft = 30)
        age()
        for ((passed, left) in listOf(2L to 28, 7L to 21, 8L to 14, 400L to 7)) {
            app.clock.advance(Duration.ofDays(passed))
            age()
            assertEquals("$passed", left, daysLeft("a"))
        }
    }

    @Test
    fun `자정을 넘기면 몇 분 뒤라도 하루이고 24시간이 안 지났어도 날짜로 센다`() {
        app.clock.set("2027-01-15T23:59")
        add("a", trashDaysLeft = 30)
        age()
        app.clock.set("2027-01-16T00:01")
        age()
        assertEquals(29, daysLeft("a"))
        app.clock.set("2027-01-16T23:59")
        age()
        assertEquals(29, daysLeft("a"))
    }

    @Test
    fun `폰 날짜가 10년 앞으로 가도 7일만 줄고 바로잡은 뒤에는 하루씩 줄어든다`() {
        for (left in listOf(30, 8, 7)) add("$left", trashDaysLeft = left)
        age()
        app.clock.set("2037-01-15T09:00")
        repeat(3) { age() }
        assertEquals(mapOf("30" to 23, "8" to 1), trash())
        app.clock.set("2027-01-15T09:10")
        repeat(3) { age() }
        assertEquals("바로잡은 날에는 줄지 않는다", mapOf("30" to 23, "8" to 1), trash())
        app.clock.set("2027-01-16T09:00")
        age()
        assertEquals(mapOf("30" to 22), trash())
        app.clock.set("2027-01-17T09:00")
        age()
        assertEquals(mapOf("30" to 21), trash())
    }

    @Test
    fun `폰 날짜가 1970년으로 갔다가 바로잡혀도 합쳐서 7일까지만 줄어든다`() {
        for (left in listOf(30, 8)) add("$left", trashDaysLeft = left)
        age()
        app.clock.set("1970-01-01T09:00")
        repeat(3) { age() }
        assertEquals("뒤로 간 것으로는 줄지 않는다", mapOf("30" to 30, "8" to 8), trash())
        app.clock.set("2027-01-15T09:10")
        repeat(3) { age() }
        assertEquals(mapOf("30" to 23, "8" to 1), trash())
    }

    @Test
    fun `비행기로 시간대를 옮겨 오늘이 하루 앞당겨져도 그 자리에서 줄지 않는다`() {
        add("a", trashDaysLeft = 30)
        age()
        app.zone = ZoneId.of("America/New_York")
        assertEquals(LocalDate.of(2027, 1, 14), app.time.today())
        age()
        assertEquals(30, daysLeft("a"))
    }

    @Test
    fun `줄이거나 지우는 동안 살아 있는 일기는 하나도 바뀌지 않는다`() {
        add("산 일기 1")
        add("산 일기 2", backedUp = true, date = LocalDate.of(1950, 3, 1))
        add("사라질 일기", trashDaysLeft = 1)
        add("줄어들 일기", trashDaysLeft = 20)
        await { app.database.drafts().put(Draft("산 일기 1", today(), "고치던 글", app.time.now(), app.time.now())) }
        val living = app.entryRows().take(2)
        age()
        repeat(3) {
            app.clock.advance(Duration.ofDays(5))
            age()
            assertEquals(living, app.entryRows().filter { it.trashDaysLeft == null })
        }
        assertEquals(mapOf("줄어들 일기" to 5), trash())
    }

    // 기록이 없거나 깨졌을 때

    @Test
    fun `날짜 기록이 없으면 줄이지 않고 오늘부터 센다`() {
        // 휴지통이 생기기 전의 시험판에서 업데이트하면 일기는 휴지통에 있고 기록은 없다.
        add("a", trashDaysLeft = 30)
        add("b", trashDaysLeft = 1)
        assertNull(app.trashCheckedOnDisk())
        age()
        assertEquals(mapOf("a" to 30, "b" to 1), trash())
        assertEquals("2027-01-15", app.trashCheckedOnDisk())
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(mapOf("a" to 29), trash())
    }

    @Test
    fun `날짜 기록이 깨졌거나 다른 형식이면 줄이지 않고 오늘부터 다시 센다`() {
        add("a", trashDaysLeft = 7)
        val prefs = app.getSharedPreferences(Settings.FILE_NAME, Context.MODE_PRIVATE)
        for (broken in listOf("+8000000-01-01", "", "깨짐", "2026-02-30", "2026-1-5", "0", null)) {
            val edit = prefs.edit()
            // 글자가 아닌 값이 들어 있으면 읽을 때 예외가 난다.
            if (broken == null) edit.putLong(KEY, 1L) else edit.putString(KEY, broken)
            check(edit.commit())
            age()
            assertEquals("$broken", 7, daysLeft("a"))
            assertEquals("$broken", "2027-01-15", app.trashCheckedOnDisk())
        }
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(6, daysLeft("a"))
    }

    // 실패하거나 중단될 때

    @Test
    fun `날짜를 기록하지 못하면 아무것도 줄이거나 지우지 않는다`() {
        add("a", trashDaysLeft = 5)
        age()
        app.clock.advance(Duration.ofDays(5))
        app.breakSettingsWrites()
        repeat(3) { age() }
        assertEquals(mapOf("a" to 5), trash())
        assertEquals("2027-01-15", app.trashCheckedOnDisk())

        // 다시 쓸 수 있게 되면 그날부터 센다. 기록하지 못한 사이의 날은 덜 줄어드는 쪽이 된다.
        app.repairSettingsWrites()
        age()
        assertEquals(mapOf("a" to 5), trash())
        assertEquals("2027-01-20", app.trashCheckedOnDisk())
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(mapOf("a" to 4), trash())
    }

    @Test
    fun `날짜를 기록한 뒤 DB를 바꾸기 전에 중단되면 지워지지 않고 그날은 다시 줄이지 않는다`() {
        add("a", trashDaysLeft = 3)
        age()
        app.clock.advance(Duration.ofDays(3))
        app.breakEntryWrites()
        age()
        // 파일에는 이미 오늘이 적혀 있다. 기록이 DB보다 먼저다.
        assertEquals("2027-01-18", app.trashCheckedOnDisk())
        assertEquals(mapOf("a" to 3), trash())

        app.repairEntryWrites()
        age()
        assertEquals(mapOf("a" to 3), trash())
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(mapOf("a" to 2), trash())
    }

    @Test
    fun `지우는 데 실패하면 줄인 것도 되돌아간다`() {
        add("a", trashDaysLeft = 2)
        add("b", trashDaysLeft = 20)
        age()
        app.clock.advance(Duration.ofDays(2))
        app.breakEntryDeletes()
        age()
        assertEquals(mapOf("a" to 2, "b" to 20), trash())
        app.repairEntryDeletes()
        app.clock.advance(Duration.ofDays(1))
        age()
        assertEquals(mapOf("a" to 1, "b" to 19), trash())
    }

    @Test
    fun `DB를 읽지 못해도 멈추지 않고 일기는 그대로다`() {
        add("a", trashDaysLeft = 2)
        age()
        app.clock.advance(Duration.ofDays(2))
        for (table in listOf("entries", "drafts")) {
            app.breakReads(table)
            age()
            app.repairReads(table)
            assertEquals(table, mapOf("a" to 2), trash())
            app.clock.advance(Duration.ofDays(2))
        }
    }

    // 삭제와의 순서

    @Test
    fun `앱을 켜 둔 채 며칠 지나 지우면 먼저 지운 일기만 줄고 방금 지운 일기는 30일이다`() {
        add("먼저 지운 일기", trashDaysLeft = 20)
        add("오늘 지울 일기")
        add("남을 일기")
        age()
        app.clock.advance(Duration.ofDays(5))
        assertTrue(await { store.moveToTrash("오늘 지울 일기") })
        assertEquals(mapOf("먼저 지운 일기" to 15, "오늘 지울 일기" to 30), trash())
        age()
        assertEquals("같은 날 다시 보여도 줄지 않는다", mapOf("먼저 지운 일기" to 15, "오늘 지울 일기" to 30), trash())
        assertEquals(1, app.entryRows().count { it.trashDaysLeft == null })
    }

    @Test
    fun `날짜를 기록하지 못하면 일기를 지우지 않고 실패로 알린다`() {
        add("a")
        age()
        app.clock.advance(Duration.ofDays(5))
        app.breakSettingsWrites()
        assertFalse(await { store.moveToTrash("a") })
        assertEquals(emptyMap<String, Int>(), trash())
        app.repairSettingsWrites()
        assertTrue(await { store.moveToTrash("a") })
        assertEquals(mapOf("a" to 30), trash())
    }

    @Test
    fun `먼저 지운 일기를 줄이지 못해도 새로 지우는 것은 되고 30일이다`() {
        add("먼저 지운 일기", trashDaysLeft = 20)
        add("a")
        age()
        app.clock.advance(Duration.ofDays(5))
        app.breakEntryWrites(only = "먼저 지운 일기")
        assertTrue(await { store.moveToTrash("a") })
        assertEquals(mapOf("먼저 지운 일기" to 20, "a" to 30), trash())
    }

    // 되살리기와의 순서

    @Test
    fun `되살리기를 먼저 눌렀으면 남은 날이 다 됐어도 지워지지 않는다`() {
        add("a", trashDaysLeft = 1)
        age()
        app.clock.advance(Duration.ofDays(1))
        val results = inThisOrder({ store.restore("a") }, { store.ageTrash() })
        assertEquals(RestoreResult.RESTORED, results[0])
        assertEquals(listOf<Int?>(null), app.entryRows().map { it.trashDaysLeft })
    }

    @Test
    fun `먼저 지워졌으면 되살렸다고 하지 않는다`() {
        add("a", trashDaysLeft = 1)
        age()
        app.clock.advance(Duration.ofDays(1))
        val results = inThisOrder({ store.ageTrash() }, { store.restore("a") })
        assertEquals(RestoreResult.GONE, results[1])
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `되살리기와 삭제를 잇달아 부르면 부른 순서대로 된다`() {
        add("a", trashDaysLeft = 10)
        age()
        inThisOrder({ store.restore("a") }, { store.deleteForever("a") })
        assertEquals("되살린 일기는 지우지 않는다", listOf<Int?>(null), app.entryRows().map { it.trashDaysLeft })

        inThisOrder({ store.moveToTrash("a") }, { store.restore("a") }, { store.moveToTrash("a") })
        assertEquals(mapOf("a" to 30), trash())

        val results = inThisOrder({ store.deleteForever("a") }, { store.restore("a") }, { store.deleteForever("a") })
        assertEquals(listOf<Any>(true, RestoreResult.GONE, true), results)
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `되살리면 지우기 전과 모든 값이 같다`() {
        add("a", backedUp = true)
        val before = app.entryRows()
        app.clock.advance(Duration.ofDays(3))
        await { store.moveToTrash("a") }
        app.clock.advance(Duration.ofDays(3))
        age()
        assertEquals(mapOf("a" to 27), trash())
        assertEquals(RestoreResult.RESTORED, await { store.restore("a") })
        assertEquals(before, app.entryRows())
        // 다시 지우면 처음부터 30일이다.
        await { store.moveToTrash("a") }
        assertEquals(mapOf("a" to 30), trash())
    }

    @Test
    fun `이미 되살아난 일기를 되살리면 사라졌다고 하지 않고 그대로 둔다`() {
        add("a")
        val before = app.entryRows()
        assertEquals(RestoreResult.RESTORED, await { store.restore("a") })
        assertEquals(before, app.entryRows())
    }

    @Test
    fun `되살리거나 완전히 지우지 못하면 실패로 알리고 휴지통에 그대로 있다`() {
        add("a", trashDaysLeft = 10)
        app.breakEntryWrites()
        assertEquals(RestoreResult.FAILED, await { store.restore("a") })
        app.repairEntryWrites()
        app.breakEntryDeletes()
        assertFalse(await { store.deleteForever("a") })
        assertEquals(mapOf("a" to 10), trash())
    }

    // 완전히 삭제

    @Test
    fun `완전히 삭제하면 그 일기만 없어지고 휴지통에 없는 일기는 지우지 않는다`() {
        add("a", trashDaysLeft = 10)
        add("b", trashDaysLeft = 10)
        add("산 일기")
        val before = app.entryRows()
        assertTrue(await { store.deleteForever("a") })
        await { store.deleteForever("산 일기") }
        await { store.deleteForever("없는 일기") }
        assertEquals(before.drop(1), app.entryRows())
    }

    // 임시 글이 남은 일기

    @Test
    fun `임시 글이 남은 일기는 남은 날이 다 돼도 지우지 않고 다음에 그 글로 되살아난다`() {
        add("a", trashDaysLeft = 1)
        add("b", trashDaysLeft = 1)
        putDraft("a", "고치던 글")
        app.breakEntryWrites(only = "고치던 글")
        age()
        app.clock.advance(Duration.ofDays(3))
        // 앱을 켤 때의 순서와 같다. 쓰다 만 글을 저장하지 못한 채 날을 센다.
        val results = inThisOrder({ store.saveLeftovers(emptySet()) }, { store.ageTrash() })
        assertTrue((results[0] as LeftoverResult).failedAny)
        assertEquals(mapOf("a" to 1), trash())
        assertEquals(listOf("고치던 글"), app.draftTexts())

        app.repairEntryWrites()
        inThisOrder({ store.saveLeftovers(emptySet()) }, { store.ageTrash() })
        assertEquals(listOf("고치던 글" to null), app.entryRows().map { it.content to it.trashDaysLeft })
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `쓰다 만 글을 저장하며 되살아난 일기는 바로 뒤에 날을 세도 지워지지 않는다`() {
        add("a", trashDaysLeft = 1)
        putDraft("a", "고치던 글")
        age()
        app.clock.advance(Duration.ofDays(30))
        inThisOrder({ store.saveLeftovers(emptySet()) }, { store.ageTrash() })
        assertEquals(listOf("고치던 글" to null), app.entryRows().map { it.content to it.trashDaysLeft })
    }

    @Test
    fun `저장하지 못한 임시 글이 남은 일기를 지우면 그 글까지 휴지통으로 가고 다음에 되살아나지 않는다`() {
        add("a")
        putDraft("a", "고치던 글")
        assertTrue(await { store.moveToTrash("a") })
        assertEquals(listOf("고치던 글" to 30), app.entryRows().map { it.content to it.trashDaysLeft })
        assertEquals(emptyList<String>(), app.draftTexts())
        assertFalse(await { store.saveLeftovers(emptySet()) }.savedAny)
        assertEquals(mapOf("a" to 30), trash())
    }

    @Test
    fun `남은 임시 글을 옮기지 못하면 일기도 지우지 않고 둘 다 그대로 둔다`() {
        add("a")
        putDraft("a", "고치던 글")
        val before = app.entryRows()
        app.breakEntryWrites(only = "고치던 글")
        assertFalse(await { store.moveToTrash("a") })
        assertEquals(before, app.entryRows())
        assertEquals(listOf("고치던 글"), app.draftTexts())
    }

    @Test
    fun `완전히 삭제한 일기는 임시 글이 남아 있었어도 다음에 되살아나지 않고 다른 임시 글은 그대로다`() {
        add("a", trashDaysLeft = 10)
        putDraft("a", "고치던 글")
        putDraft("다른 글", "쓰다 만 새 일기")
        assertTrue(await { store.deleteForever("a") })
        assertEquals(listOf("쓰다 만 새 일기"), app.draftTexts())
        await { store.saveLeftovers(emptySet()) }
        assertEquals(listOf("쓰다 만 새 일기"), app.entryRows().map { it.content })
    }

    @Test
    fun `완전히 지우지 못하면 임시 글도 지우지 않는다`() {
        add("a", trashDaysLeft = 10)
        putDraft("a", "고치던 글")
        app.breakEntryDeletes()
        assertFalse(await { store.deleteForever("a") })
        assertEquals(listOf("고치던 글"), app.draftTexts())
    }

    @Test
    fun `살아 있는 일기를 완전히 삭제하려 해도 쓰던 글이 지워지지 않는다`() {
        add("a")
        putDraft("a", "고치던 글")
        await { store.deleteForever("a") }
        assertEquals(1, app.entryRows().size)
        assertEquals(listOf("고치던 글"), app.draftTexts())
    }

    // 조회

    @Test
    fun `휴지통에는 지운 일기만 최근에 지운 것부터 나온다`() {
        add("산 일기")
        add("오래전", trashDaysLeft = 3)
        add("같은 날 먼저 쓴 것", trashDaysLeft = 20)
        add("같은 날 나중에 쓴 것", trashDaysLeft = 20)
        add("방금", trashDaysLeft = 30)
        assertEquals(
            listOf("방금", "같은 날 나중에 쓴 것", "같은 날 먼저 쓴 것", "오래전"),
            await { store.watchTrash().first() }.map { it.content },
        )
    }

    /** uid와 본문이 같은 일기를 넣는다. */
    private fun add(uid: String, trashDaysLeft: Int? = null, backedUp: Boolean = false, date: LocalDate = today()) = await {
        app.database.entries().insert(
            Entry(
                uid = uid,
                date = date,
                content = uid,
                createdAt = app.time.now(),
                updatedAt = app.time.now(),
                trashDaysLeft = trashDaysLeft,
                backedUp = backedUp,
            ),
        )
    }

    private fun today() = LocalDate.of(2027, 1, 15)

    private fun putDraft(uid: String, text: String) =
        await { app.database.drafts().put(Draft(uid, today(), text, app.time.now(), app.time.now())) }

    /** 앱이 보일 때마다 하는 일. */
    private fun age() = await { store.ageTrash() }

    private fun trash(): Map<String, Int> =
        app.entryRows().mapNotNull { row -> row.trashDaysLeft?.let { row.uid to it } }.toMap()

    private fun daysLeft(uid: String): Int? = app.entryRows().single { it.uid == uid }.trashDaysLeft

    /** 앞의 DB 작업이 끝나지 않은 사이에 [calls]를 차례로 부른다. */
    private fun inThisOrder(vararg calls: suspend () -> Any): List<Any> = await {
        val gate = CompletableDeferred<Unit>()
        store.inOrder { gate.await() }
        val results = calls.map { call -> store.scope.async(start = CoroutineStart.UNDISPATCHED) { call() } }
        gate.complete(Unit)
        results.map { it.await() }
    }

    private companion object {
        const val KEY = Settings.TRASH_CHECKED_DATE
    }
}
