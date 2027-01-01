package com.localdiary.app.data

import com.localdiary.app.await
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

/** 가장 낮은 지원 버전과 시험할 수 있는 가장 높은 버전에서 실제 DB 파일을 연다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
class DiaryDatabaseTest {
    private val context = RuntimeEnvironment.getApplication()
    private val day = LocalDate.of(2028, 2, 29)
    private val entry = Entry(uid = "a", date = day, content = "첫 줄\n\n  끝 줄 😀\"'\\", createdAt = 1, updatedAt = 2)

    @Test
    fun `앱을 다시 열어도 일기가 그대로 있다`() {
        use { it.entries().insert(entry) }
        use { assertEquals(entry, it.entries().watchDate(day).first().single().copy(id = 0)) }
    }

    private fun use(block: suspend (DiaryDatabase) -> Unit) {
        val db = DiaryDatabase.open(context, DamageGuard(context, DiaryTime()))
        try {
            await { block(db) }
        } finally {
            db.close()
        }
    }
}
