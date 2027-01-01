package com.localdiary.app.data

import com.localdiary.app.TestDiaryApp
import com.localdiary.app.addEntry
import com.localdiary.app.await
import com.localdiary.app.breakDraftWrites
import com.localdiary.app.breakEntryWrites
import com.localdiary.app.breakReads
import com.localdiary.app.draftRows
import com.localdiary.app.draftTexts
import com.localdiary.app.entryRows
import com.localdiary.app.passTime
import com.localdiary.app.repairDraftWrites
import com.localdiary.app.repairEntryWrites
import com.localdiary.app.repairReads
import java.text.Normalizer
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class DiaryStoreTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val store get() = app.store
    private val day = LocalDate.of(2027, 1, 15)

    // 저장

    @Test
    fun `글자 하나까지 그대로 저장되고 다시 읽힌다`() {
        val texts = listOf(
            "첫 줄\n둘째 줄\n\n\n빈 줄 세 개 뒤",
            "\n\n  앞뒤 공백과 빈 줄  \n\n",
            "이모지 😀 👨‍👩‍👧 🇰🇷",
            "따옴표 ' \" 역슬래시 \\ \\n 퍼센트 % 밑줄 _",
            "가".repeat(MAX_ENTRY_LENGTH),
        )
        for (text in texts) {
            val uid = write(text)
            assertEquals(text, await { store.watch(uid).first() }?.content)
        }
        assertEquals(texts, app.entryRows().map { it.content })
        assertEquals(texts, entriesOn(day).map { it.content })
    }

    @Test
    fun `한 날짜의 일기 두 개는 먼저 쓰기 시작한 것이 먼저 나온다`() {
        val first = start("첫 일기")
        first.saveDraftAndWait()
        app.clock.advance(Duration.ofMinutes(5))
        write("둘째 일기")
        app.clock.advance(Duration.ofMinutes(5))
        await { first.save() }

        assertEquals(listOf("첫 일기", "둘째 일기"), entriesOn(day).map { it.content })
    }

    @Test
    fun `공백과 줄바꿈뿐인 새 일기는 저장하지 않는다`() {
        for (blank in listOf("", "   ", "\n\n\n", " \t\n \r\n ")) {
            assertEquals(SaveResult.EMPTY, start(blank).saveAndWait())
        }
        assertEquals(emptyList<Any>(), app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `조합형 한글과 CRLF는 정리해서 저장한다`() {
        write(Normalizer.normalize("한강공원\r\n산책", Normalizer.Form.NFD))
        assertEquals("한강공원\n산책", app.entryRows().single().content)
    }

    @Test
    fun `시간대를 바꿔도 저장된 날짜는 바뀌지 않는다`() {
        app.clock.set("2027-01-15T00:30")
        write("새벽 일기")
        app.zone = ZoneId.of("America/New_York")
        assertEquals(LocalDate.of(2027, 1, 14), app.time.today())
        assertEquals("2027-01-15", app.entryRows().single().date)
        assertEquals(1, entriesOn(day).size)
    }

    // 수정

    @Test
    fun `모두 지운 수정은 원래 일기를 그대로 둔다`() {
        val uid = write("원래 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))
        for (blank in listOf("", " \n ")) assertEquals(SaveResult.KEPT_ORIGINAL, edit(uid, blank).saveAndWait())
        assertEquals(before, app.entryRows())
        assertEquals(emptyList<String>(), app.draftTexts())
    }

    @Test
    fun `바꾸지 않은 수정은 updatedAt과 backedUp을 바꾸지 않는다`() {
        await { app.database.entries().insert(entry("a", "그대로\n둘째 줄", backedUp = true)) }
        val before = app.entryRows()
        app.clock.advance(Duration.ofHours(1))

        assertEquals(SaveResult.UNCHANGED, edit("a", null).saveAndWait())
        // 고쳤다가 되돌린 글이 임시 글로 남은 경우도 같다.
        val writing = edit("a", "고침")
        writing.saveDraftAndWait()
        writing.edit("그대로\n둘째 줄")
        assertEquals(SaveResult.UNCHANGED, await { writing.save() })

        assertEquals(before, app.entryRows())
    }

    @Test
    fun `고치면 본문과 updatedAt이 바뀌고 백업하지 않은 것이 된다`() {
        await { app.database.entries().insert(entry("a", "처음", backedUp = true)) }
        val before = app.entryRows().single()
        app.clock.advance(Duration.ofHours(1))

        assertEquals(SaveResult.SAVED, edit("a", "고침").saveAndWait())

        val expected = before.copy(content = "고침", updatedAt = app.time.now(), backedUp = 0)
        assertEquals(expected, app.entryRows().single())
    }

    @Test
    fun `시계를 과거로 돌린 뒤 고쳐도 updatedAt은 커진다`() {
        val uid = write("처음")
        val before = app.entryRows().single().updatedAt
        app.clock.set("2020-01-01T00:00")
        edit(uid, "고침 1").saveAndWait()
        edit(uid, "고침 2").saveAndWait()
        assertEquals(before + 2, app.entryRows().single().updatedAt)
    }

    @Test
    fun `날짜만 바꾼 임시 글을 저장하면 날짜와 updatedAt만 바뀐다`() {
        await { app.database.entries().insert(entry("a", "옮길 일기", backedUp = true)) }
        val before = app.entryRows().single()
        app.clock.advance(Duration.ofHours(1))
        putDraft("a", "옮길 일기", date = LocalDate.of(2026, 12, 31))

        assertEquals(SaveResult.SAVED, edit("a", null).saveAndWait())

        val expected = before.copy(date = "2026-12-31", updatedAt = app.time.now(), backedUp = 0)
        assertEquals(expected, app.entryRows().single())
    }

    @Test
    fun `날짜를 바꾸고 본문을 모두 지우면 날짜까지 원래대로다`() {
        await { app.database.entries().insert(entry("a", "원래 일기")) }
        val before = app.entryRows()
        putDraft("a", "  ", date = LocalDate.of(2026, 12, 31))
        assertEquals(SaveResult.KEPT_ORIGINAL, edit("a", null).saveAndWait())
        assertEquals(before, app.entryRows())
    }

    @Test
    fun `휴지통에 있는 일기를 고쳐 저장하면 되살아난다`() {
        for ((uid, text) in listOf("a" to "고침", "b" to null)) {
            await { app.database.entries().insert(entry(uid, "처음", trashDaysLeft = 3)) }
            assertEquals(SaveResult.SAVED, edit(uid, text).saveAndWait())
        }
        assertEquals(listOf(null, null), app.entryRows().map { it.trashDaysLeft })
        assertEquals(listOf("고침", "처음"), app.entryRows().map { it.content })
    }

    @Test
    fun `없는 일기를 고치려 하면 빈 글로 열지 않는다`() {
        assertNull(open("없음"))
        assertEquals(emptySet<String>(), store.openUids)
    }

    @Test
    fun `저장된 일기나 임시 글을 읽지 못하면 빈 글로 열지 않는다`() {
        val uid = write("읽지 못할 일기")
        putDraft("쓰던 글", "읽지 못할 임시 글")
        for (table in listOf("entries", "drafts")) {
            app.breakReads(table)
            assertNull("$table: 저장된 일기", open(uid))
            assertNull("$table: 새 일기", open("새 일기", newDate = day))
            assertNull("$table: 임시 글", open("쓰던 글", newDate = day))
            assertEquals(emptySet<String>(), store.openUids)
            app.repairReads(table)
        }
        assertEquals("읽지 못할 일기", open(uid)?.text)
        assertEquals("읽지 못할 임시 글", open("쓰던 글", newDate = day)?.text)
    }

    // 취소와 삭제

    @Test
    fun `취소하면 임시 글만 지우고 원래 일기는 그대로다`() {
        val uid = write("원래 일기")
        val before = app.entryRows()
        for (writing in listOf(start("버릴 새 일기"), edit(uid, "버릴 수정"))) {
            writing.saveDraftAndWait()
            assertEquals(1, app.draftTexts().size)
            assertTrue(await { writing.discard() })
            assertEquals(emptyList<String>(), app.draftTexts())
        }
        assertEquals(before, app.entryRows())
    }

    @Test
    fun `삭제하면 그 일기만 목록에서 빠지고 행은 그대로 남는다`() {
        await { app.database.entries().insert(entry("a", "지울 일기", backedUp = true)) }
        write("남을 일기")
        val before = app.entryRows()
        app.clock.advance(Duration.ofDays(1))

        assertTrue(await { store.moveToTrash("a") })

        assertEquals(listOf("남을 일기"), entriesOn(day).map { it.content })
        assertEquals(listOf("a"), await { store.watchTrash().first() }.map { it.uid })
        assertEquals(listOf(before[0].copy(trashDaysLeft = 30), before[1]), app.entryRows())
    }

    @Test
    fun `이미 휴지통에 있으면 남은 날을 다시 세지 않는다`() {
        await { app.database.entries().insert(entry("a", "지운 일기", trashDaysLeft = 3)) }
        await { store.moveToTrash("a") }
        assertEquals(3, app.entryRows().single().trashDaysLeft)
    }

    // 임시 저장의 시점과 순서

    @Test
    fun `입력이 0_5초 멈추면 임시 저장한다`() {
        val writing = start("가")
        passTime(499)
        assertEquals(emptyList<String>(), settledDrafts())
        passTime(1)
        assertEquals(listOf("가"), settledDrafts())
        writing.edit("")
        passTime(500)
        assertEquals("빈 글도 저장한다", listOf(""), settledDrafts())
    }

    @Test
    fun `멈추지 않고 입력하면 2초마다 임시 저장한다`() {
        val writing = start("0")
        for (i in 1..9) {
            passTime(200)
            writing.edit("$i")
        }
        assertEquals(emptyList<String>(), settledDrafts())
        passTime(200)
        assertEquals(listOf("9"), settledDrafts())
        for (i in 10..19) {
            writing.edit("$i")
            passTime(200)
        }
        assertEquals(listOf("19"), settledDrafts())
    }

    @Test
    fun `글을 임시 저장하는 사이에 날짜를 바꿔도 마지막 날짜가 임시 저장된다`() {
        val writing = start("쓰던 글")
        writing.saveDraftNow()
        writing.moveTo(LocalDate.of(2027, 1, 20))
        await { store.inOrder {}.await() }
        assertEquals(listOf("2027-01-20" to "쓰던 글"), app.draftRows())
    }

    @Test
    fun `저장하거나 취소하거나 닫은 글은 날짜를 바꿔도 임시 글이 생기거나 바뀌지 않는다`() {
        val ends = listOf<suspend (Writing) -> Unit>({ it.save() }, { it.discard() }, { it.close() })
        for (end in ends) {
            val writing = start("끝난 글")
            await { end(writing) }
            await { store.inOrder {}.await() }
            val before = app.draftRows()
            writing.moveTo(LocalDate.of(2027, 1, 20))
            await { store.inOrder {}.await() }
            assertEquals(before, app.draftRows())
        }
        assertEquals(listOf("2027-01-15"), app.entryRows().map { it.date })
    }

    @Test
    fun `저장한 뒤 예약된 임시 저장이 실행돼도 임시 글이 생기지 않는다`() {
        val writing = start("일기")
        await { writing.save() }
        passTime(5_000)
        assertEquals(emptyList<String>(), settledDrafts())

        writing.edit("늦게 온 글")
        writing.saveDraftNow()
        passTime(5_000)
        assertEquals(emptyList<String>(), settledDrafts())
        assertEquals(listOf("일기"), app.entryRows().map { it.content })
    }

    @Test
    fun `이미 시작한 임시 저장과 저장이 겹쳐도 임시 글이 남지 않는다`() {
        val writing = start("일기")
        writing.saveDraftNow()
        val result = await {
            writing.edit("일기 끝")
            writing.saveDraftNow()
            writing.save()
        }
        writing.saveDraftNow()
        assertEquals(SaveResult.SAVED, result)
        assertEquals(emptyList<String>(), settledDrafts())
        assertEquals(listOf("일기 끝"), app.entryRows().map { it.content })
    }

    @Test
    fun `DB 작업은 부른 순서대로 실행된다`() {
        val order = mutableListOf<Int>()
        await {
            val jobs = (1..5).map { i ->
                store.inOrder {
                    app.database.drafts().all()
                    order += i
                }
            }
            jobs.forEach { it.await() }
        }
        assertEquals(listOf(1, 2, 3, 4, 5), order)
    }

    @Test
    fun `화면을 닫고 곧바로 남은 글을 저장해도 닫은 화면의 글이 먼저 정리된다`() {
        val writing = start("닫은 화면의 글")
        val result = await {
            writing.close()
            store.saveLeftovers(except = emptySet())
        }
        assertTrue(result.savedAny)
        assertEquals(listOf("닫은 화면의 글"), app.entryRows().map { it.content })
        assertEquals(emptyList<String>(), settledDrafts())
    }

    @Test
    fun `화면을 닫고 곧바로 다시 열어도 마지막 글자까지 보인다`() {
        val writing = start("마지막 글자까지")
        val reopened = await {
            writing.close()
            store.startWriting(writing.uid, day, onDraftFailed = {})
        }
        assertEquals("마지막 글자까지", reopened?.text)
    }

    @Test
    fun `저장을 연달아 두 번 불러도 일기는 하나다`() {
        val writing = start("일기")
        await { listOf(writing.save(), writing.save()) }
        assertEquals(1, app.entryRows().size)
    }

    @Test
    fun `저장한 일기를 다시 고치는 것은 새 작성이다`() {
        val uid = write("처음")
        val again = edit(uid, "다시 고치는 중")
        passTime(500)
        assertEquals(listOf("다시 고치는 중"), settledDrafts())
        await { again.save() }
        assertEquals(listOf("다시 고치는 중"), app.entryRows().map { it.content })
    }

    @Test
    fun `저장이 실패하면 임시 글이 남고 다시 저장할 수 있다`() {
        app.database.openHelper.writableDatabase
        app.breakEntryWrites()
        val writing = start("일기")
        assertEquals(SaveResult.FAILED, await { writing.save() })
        passTime(500)
        assertEquals(listOf("일기"), settledDrafts())

        app.repairEntryWrites()
        assertEquals(SaveResult.SAVED, await { writing.save() })
        assertEquals(listOf("일기"), app.entryRows().map { it.content })
        assertEquals(emptyList<String>(), settledDrafts())
    }

    // 임시 저장 실패를 알리기

    @Test
    fun `임시 저장이 계속 실패해도 한 번만 알리고 성공한 뒤 다시 실패하면 또 알린다`() {
        app.breakDraftWrites()
        val writing = start("가")
        for (text in listOf("가나", "가나다")) {
            assertEquals(emptyList<String>(), settledDrafts(afterMillis = 500))
            assertEquals(1, draftFailures)
            writing.edit(text)
        }
        writing.saveDraftAndWait()
        assertEquals(1, draftFailures)
        assertEquals("가나다", writing.text)

        app.repairDraftWrites()
        writing.saveDraftAndWait()
        assertEquals("실패했던 글이 저장된다", listOf("가나다"), app.draftTexts())

        app.breakDraftWrites()
        writing.edit("가나다라")
        assertEquals(listOf("가나다"), settledDrafts(afterMillis = 500))
        assertEquals(2, draftFailures)
    }

    @Test
    fun `일기로 저장하다 실패한 것을 알렸으면 임시 저장 실패는 따로 알리지 않는다`() {
        app.breakEntryWrites()
        app.breakDraftWrites()
        val writing = start("일기")
        assertEquals(SaveResult.FAILED, writing.saveAndWait())
        assertEquals(emptyList<String>(), settledDrafts(afterMillis = 5_000))
        assertEquals(0, draftFailures)
    }

    @Test
    fun `임시 저장할 것이 없어 바로 끝난 것은 성공으로 치지 않는다`() {
        val writing = start("일기")
        writing.saveDraftAndWait()
        app.breakEntryWrites()
        assertEquals(SaveResult.FAILED, writing.saveAndWait())

        writing.saveDraftAndWait()
        app.breakDraftWrites()
        writing.edit("일기 이어서")
        settledDrafts(afterMillis = 500)
        assertEquals(0, draftFailures)
    }

    @Test
    fun `저장이 실패하는 사이에 닫힌 글은 나중에 임시 저장되지 않는다`() {
        app.breakEntryWrites()
        app.breakDraftWrites()
        val closed = start("옛 글")
        await {
            val saving = store.scope.async(start = CoroutineStart.UNDISPATCHED) { closed.save() }
            closed.close()
            assertEquals(SaveResult.FAILED, saving.await())
            store.inOrder {}.await()
        }
        app.repairDraftWrites()

        val reopened = open(closed.uid, newDate = day)!!
        reopened.edit("새 글")
        reopened.saveDraftAndWait()
        closed.edit("닫힌 뒤에 온 글")
        closed.saveDraftNow()

        assertEquals(listOf("새 글"), settledDrafts(afterMillis = 5_000))
    }

    @Test
    fun `임시 저장이 실패하면 입력이 없어도 10초마다 다시 시도하고 안내는 늘지 않는다`() {
        app.breakDraftWrites()
        start("메모리에만 있는 글")
        assertEquals(emptyList<String>(), settledDrafts(afterMillis = 500))
        repeat(3) { assertEquals(emptyList<String>(), settledDrafts(afterMillis = 10_000)) }
        assertEquals(1, draftFailures)

        app.repairDraftWrites()
        assertEquals("10초가 되기 전", emptyList<String>(), settledDrafts(afterMillis = 9_999))
        assertEquals(listOf("메모리에만 있는 글"), settledDrafts(afterMillis = 1))
        assertEquals(1, draftFailures)
    }

    @Test
    fun `저장, 취소, 화면 닫기 뒤에는 임시 저장을 다시 시도하지 않는다`() {
        for ((name, end) in mapOf<String, suspend (Writing) -> Unit>(
            "저장" to { assertEquals(SaveResult.SAVED, it.save()) },
            "취소" to { assertTrue(it.discard()) },
            "화면 닫기" to { it.close() },
        )) {
            app.breakDraftWrites()
            val writing = start(name)
            settledDrafts(afterMillis = 500)
            // 저장은 drafts에 쓰지 않으므로 임시 저장이 실패하는 중에도 된다.
            await { end(writing) }
            await { store.inOrder {}.await() }
            app.repairDraftWrites()
            repeat(3) { assertEquals(name, emptyList<String>(), settledDrafts(afterMillis = 10_000)) }
        }
        assertEquals(listOf("저장"), app.entryRows().map { it.content })
    }

    @Test
    fun `차례를 기다리던 임시 저장이 실패한 뒤 일기로 저장되면 다시 시도하지 않는다`() {
        app.breakDraftWrites()
        val writing = start("일기")
        await {
            writing.saveDraftNow()
            assertEquals(SaveResult.SAVED, writing.save())
        }
        app.repairDraftWrites()
        assertEquals(emptyList<String>(), settledDrafts(afterMillis = 30_000))
        assertEquals(listOf("일기"), app.entryRows().map { it.content })
    }

    // 다른 화면에 넘기기

    @Test
    fun `넘긴 글은 마지막 글자까지 임시 글로 남고 다음 화면이 열릴 때까지 열린 글로 친다`() {
        val first = store.startNew(day) { draftFailures++ }
        first.edit("넘길 글")
        assertTrue(await { first.handOver() })
        assertEquals(listOf("넘길 글"), app.draftTexts())
        assertEquals(setOf(first.uid), store.openUids)
        assertFalse("아직 일기로 저장하지 않는다", await { store.saveLeftovers(except = emptySet()) }.savedAny)

        val second = open(first.uid, newDate = day)!!
        assertEquals("넘길 글", second.text)
        first.edit("늦게 온 글자")
        first.saveDraftNow()
        assertEquals(listOf("넘길 글"), settledDrafts(afterMillis = 5_000))
        second.saveAndWait()
        assertEquals(listOf("넘길 글"), app.entryRows().map { it.content })
        assertEquals(emptySet<String>(), store.openUids)
    }

    @Test
    fun `임시 글을 저장하지 못하면 넘기지 않고 이어 쓸 수 있다`() {
        app.breakDraftWrites()
        val writing = store.startNew(day) { draftFailures++ }
        writing.edit("넘기지 못한 글")
        assertFalse(await { writing.handOver() })
        assertEquals("부른 쪽이 알린다", 0, draftFailures)
        app.repairDraftWrites()
        assertEquals(listOf("넘기지 못한 글"), settledDrafts(afterMillis = 10_000))
        writing.edit("넘기지 못한 글 더")
        assertEquals(SaveResult.SAVED, writing.saveAndWait())
        assertEquals(listOf("넘기지 못한 글 더"), app.entryRows().map { it.content })
    }

    // 남은 임시 글

    @Test
    fun `남은 임시 글은 쓰던 날짜와 시각의 일기가 되고 한 번만 저장된다`() {
        await { app.database.entries().insert(entry("수정", "처음")) }
        val startedAt = app.time.now()
        putDraft("새 글", "쓰다 만 글", date = LocalDate.of(2027, 1, 3))
        putDraft("빈 글", " \n")
        app.clock.advance(Duration.ofMinutes(1))
        putDraft("수정", "고치다 만 글")
        app.clock.advance(Duration.ofDays(2))

        val result = await { store.saveLeftovers(except = emptySet()) }

        assertTrue(result.savedAny)
        assertFalse(result.failedAny)
        assertEquals(emptyList<String>(), app.draftTexts())
        val rows = app.entryRows().associateBy { it.uid }
        assertEquals(setOf("수정", "새 글"), rows.keys)
        assertEquals("고치다 만 글", rows.getValue("수정").content)
        assertEquals(startedAt + 60_000, rows.getValue("수정").updatedAt)
        with(rows.getValue("새 글")) {
            assertEquals(listOf("쓰다 만 글", "2027-01-03", startedAt, startedAt), listOf(content, date, createdAt, updatedAt))
        }

        val again = await { store.saveLeftovers(except = emptySet()) }
        assertFalse(again.savedAny)
        assertEquals(rows.values.toList(), app.entryRows())
    }

    @Test
    fun `이어서 쓰고 있는 글은 일기로 저장하지 않는다`() {
        putDraft("복원된 화면", "복원된 글")
        val writing = start("열려 있는 글")
        writing.saveDraftAndWait()

        assertFalse(await { store.saveLeftovers(except = setOf("복원된 화면")) }.savedAny)
        assertEquals(setOf("복원된 글", "열려 있는 글"), app.draftTexts().toSet())
        assertEquals(emptyList<Any>(), app.entryRows())
    }

    @Test
    fun `임시 글 하나가 실패해도 지우지 않고 나머지는 저장한다`() {
        putDraft("a", "실패할 글")
        putDraft("b", "저장될 글")
        app.breakEntryWrites(only = "실패할 글")

        val result = await { store.saveLeftovers(except = emptySet()) }
        assertTrue(result.savedAny && result.failedAny)
        assertEquals(listOf("저장될 글"), app.entryRows().map { it.content })
        assertEquals(listOf("실패할 글"), app.draftTexts())

        app.repairEntryWrites()
        assertTrue(await { store.saveLeftovers(except = emptySet()) }.savedAny)
        assertEquals(listOf("저장될 글", "실패할 글"), app.entryRows().map { it.content })
    }

    private fun entry(uid: String, text: String, backedUp: Boolean = false, trashDaysLeft: Int? = null) =
        Entry(
            uid = uid,
            date = day,
            content = text,
            createdAt = app.time.now(),
            updatedAt = app.time.now(),
            trashDaysLeft = trashDaysLeft,
            backedUp = backedUp,
        )

    private fun putDraft(uid: String, text: String, date: LocalDate = day) =
        await { app.database.drafts().put(Draft(uid, date, text, app.time.now(), app.time.now())) }

    private var count = 0

    /** 임시 저장 실패를 알린 횟수. */
    private var draftFailures = 0

    private fun open(uid: String, newDate: LocalDate? = null): Writing? =
        await { store.startWriting(uid, newDate, onDraftFailed = { draftFailures++ }) }

    private fun start(text: String): Writing {
        val writing = open("새 일기 ${count++}", day)
        assertNotNull(writing)
        return writing!!.apply { edit(text) }
    }

    private fun write(text: String): String = start(text).also { it.saveAndWait() }.uid

    private fun edit(uid: String, text: String?): Writing {
        val writing = open(uid)
        assertNotNull(writing)
        return writing!!.apply { if (text != null) edit(text) }
    }

    private fun Writing.saveAndWait(): SaveResult = await { save() }

    private fun Writing.saveDraftAndWait() {
        saveDraftNow()
        await { store.inOrder {}.await() }
    }

    /** 시간을 [afterMillis]만큼 흘려보내고, 그때까지 시작한 DB 작업이 끝난 뒤의 임시 글. */
    private fun settledDrafts(afterMillis: Long = 0): List<String> {
        passTime(afterMillis)
        await { store.inOrder {}.await() }
        return app.draftTexts()
    }

    @Test
    fun `날짜별 일기 수는 범위 안의 지우지 않은 일기만 센다`() {
        for (date in listOf("2026-12-31", "2027-01-01", "2027-01-15", "2027-01-15", "2027-01-20", "2027-01-31", "2027-02-01")) {
            app.addEntry(date, "일기")
        }
        val january = { await { store.watchCounts(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 31)).first() } }
        fun counts(vararg days: Pair<Int, Int>) = days.associate { (day, count) -> LocalDate.of(2027, 1, day) to count }
        assertEquals(counts(1 to 1, 15 to 2, 20 to 1, 31 to 1), january())

        for (date in listOf("2027-01-15", "2027-01-20")) {
            val uid = app.entryRows().first { it.date == date }.uid
            await { store.moveToTrash(uid) }
        }
        assertEquals(counts(1 to 1, 15 to 1, 31 to 1), january())
    }

    private fun entriesOn(date: LocalDate) = await { store.watchDate(date).first() }
}
