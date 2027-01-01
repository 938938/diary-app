package com.localdiary.app.ui.search

import android.os.Looper
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.SavedStateHandle
import com.localdiary.app.TestDiaryApp
import com.localdiary.app.addEntry
import com.localdiary.app.await
import com.localdiary.app.passTime
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 검색을 시작하는 때. 화면이 없어 앱의 시계가 저절로 흐르지 않는다. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestDiaryApp::class)
class SearchViewModelTest {
    private val app = RuntimeEnvironment.getApplication() as TestDiaryApp
    private val viewModel by lazy { SearchViewModel(SavedStateHandle(), app.store, app.notices) }

    @Test
    fun `입력이 0_3초 멈춰야 찾고 그 사이에 또 입력하면 마지막 검색어만 찾는다`() {
        app.addEntry("2027-01-15", "한강공원")
        type("한")
        letReadsFinish()
        passTime(299)
        letReadsFinish()
        assertNull(viewModel.result.value)
        type("공원")
        passTime(299)
        letReadsFinish()
        assertNull("앞의 입력부터 세지 않는다", viewModel.result.value)
        passTime(1)
        await { viewModel.result.first { it != null } }
        val found = viewModel.result.value as SearchResult.Found
        assertEquals("공원", found.query)
        assertEquals(1, found.entries.size)
        assertTrue(found.entries.single() in found.excerpts)
    }

    private fun type(text: String) {
        viewModel.text.setTextAndPlaceCursorAtEnd(text)
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** 찾기 시작했다면 결과가 나오고도 남게 실제로 기다린다. 앱의 시계는 그대로다. */
    private fun letReadsFinish() = repeat(60) {
        Thread.sleep(5)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
