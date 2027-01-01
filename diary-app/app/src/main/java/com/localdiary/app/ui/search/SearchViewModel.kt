package com.localdiary.app.ui.search

import android.os.Bundle
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.R
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.data.Excerpt
import com.localdiary.app.data.FoundEntry
import com.localdiary.app.data.MAX_QUERY_LENGTH
import com.localdiary.app.data.normalizeDiaryText
import com.localdiary.app.data.searchQuery
import com.localdiary.app.diaryApp
import com.localdiary.app.ui.Notices
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** [query]로 찾은 결과. 화면은 지금 입력된 검색어의 결과일 때만 보여준다. */
sealed interface SearchResult {
    val query: String

    /** [excerpts]는 보이는 곳부터 차례로 채워진다. */
    @Stable
    class Found(
        override val query: String,
        val entries: List<FoundEntry>,
        val excerpts: Map<FoundEntry, Excerpt>,
    ) : SearchResult

    /** 읽지 못했다. 찾은 일기가 없는 것과 구분한다. */
    class Failed(override val query: String) : SearchResult
}

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModel(
    handle: SavedStateHandle,
    private val store: DiaryStore,
    notices: Notices,
) : ViewModel() {
    val text = TextFieldState(handle.get<Bundle>(SAVED)?.getString(TEXT).orEmpty())

    /** 지금 입력된 검색어. 비어 있으면 찾지 않는다. */
    val query: String by derivedStateOf { searchQuery(text.text) }

    /** 긴 글은 잘라 넣지 않고 통째로 거부한다. 일부만 넣으면 넣은 것과 다른 글자를 찾게 된다. */
    val inputLimit = InputTransformation {
        if (length > originalText.length && normalizeDiaryText(asCharSequence().toString()).length > MAX_QUERY_LENGTH) {
            revertAllChanges()
            notices.error(R.string.search_too_long)
        }
    }

    /** 화면에 보이는 결과의 자리. */
    private val visible = MutableStateFlow(0..0)

    /** 읽지 못한 뒤 다시 찾을 때마다 늘어난다. */
    private val retries = MutableStateFlow(0)

    /** 마지막으로 찾기 시작한 검색어. 시스템이 되살린 검색어는 입력한 것이 아니므로 기다리지 않는다. */
    private var searched = query

    /** 읽기 화면에서 고치거나 지운 것이 돌아오기 전에 반영되도록 계속 지켜본다. */
    val result: StateFlow<SearchResult?> = combine(snapshotFlow { query }, retries) { query, _ -> query }
        .transformLatest { query ->
            val typed = query != searched
            searched = query
            if (query.isEmpty()) {
                emit(null)
            } else {
                if (typed) {
                    visible.value = 0..0
                    delay(SEARCH_IDLE_MILLIS)
                }
                emitAll(search(query))
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        handle.setSavedStateProvider(SAVED) { Bundle().apply { putString(TEXT, text.text.toString()) } }
    }

    private fun search(query: String): Flow<SearchResult> = flow<SearchResult> {
        val excerpts = mutableStateMapOf<FoundEntry, Excerpt>()
        emitAll(
            store.watchMatches(query).transformLatest { entries ->
                suspend fun readNearby() {
                    while (true) {
                        val next = nextToRead(entries, excerpts) ?: return
                        // 그 사이에 없어진 일기는 곧 목록에서도 빠진다.
                        excerpts[next] = store.excerpt(next.uid, query) ?: Excerpt("", emptyList())
                    }
                }
                // 처음 보일 것을 다 읽은 뒤에 내보내야 목록이 흔들리지 않는다.
                readNearby()
                emit(SearchResult.Found(query, entries, excerpts))
                while (true) {
                    visible.first { nextToRead(entries, excerpts) != null }
                    readNearby()
                }
            },
        )
    }.catch { emit(SearchResult.Failed(query)) }

    /** 아직 읽지 않은 것 가운데 화면에 보이는 것, 그 뒤, 그 앞의 차례로 고른다. */
    private fun nextToRead(entries: List<FoundEntry>, read: Map<FoundEntry, Excerpt>): FoundEntry? {
        val (first, last) = visible.value.let { it.first to it.last }
        return (first..last + NEARBY).plus(first - 1 downTo first - NEARBY)
            .firstNotNullOfOrNull { at -> entries.getOrNull(at)?.takeIf { it !in read } }
    }

    fun onVisible(entries: IntRange) {
        visible.value = entries
    }

    fun clear() = text.clearText()

    /** 화면이 보일 때마다 부른다. 읽지 못했던 것을 다시 찾는다. */
    fun onShown() {
        if (result.value is SearchResult.Failed) retries.value++
    }

    companion object {
        /** 입력이 이만큼 멈추면 찾는다. */
        const val SEARCH_IDLE_MILLIS = 300L

        /** 화면에 보이는 것의 앞뒤로 이만큼 미리 읽는다. */
        private const val NEARBY = 12

        private const val SAVED = "search"
        private const val TEXT = "text"

        val Factory = viewModelFactory {
            initializer { SearchViewModel(createSavedStateHandle(), diaryApp.store, diaryApp.notices) }
        }
    }
}
