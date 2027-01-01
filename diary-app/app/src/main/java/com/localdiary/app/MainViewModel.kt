package com.localdiary.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.localdiary.app.data.DamageGuard
import com.localdiary.app.data.DiaryStore
import com.localdiary.app.ui.Notices
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 앱을 열 때 할 일. 쓰다 만 글을 일기로 저장한 뒤에 화면을 연다. */
class MainViewModel(
    private val store: DiaryStore,
    private val damage: DamageGuard,
    private val notices: Notices,
) : ViewModel() {
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private var started = false

    /** [restoredUids]는 시스템이 되살린 쓰기 화면이 맡은 글이다. 그 화면에서 이어 쓰므로 저장하지 않는다. */
    fun start(restoredUids: Set<String>) {
        if (started) return
        started = true
        viewModelScope.launch {
            val result = store.saveLeftovers(except = restoredUids)
            if (result.failedAny) {
                notices.failed(R.string.leftover_save_failed)
            } else if (result.savedAny) {
                notices.info(R.string.leftover_saved)
            }
            _ready.value = true
            damage.found.first { it }
            // 쓰던 글을 보관한 뒤에 알린다.
            store.inOrder {}.await()
            notices.failed(R.string.draft_failed)
        }
    }

    /** 앱이 보일 때마다 부른다. 처음 켤 때는 [start]가 먼저 줄을 서므로 쓰다 만 글을 저장한 뒤에 실행된다. */
    fun onShown() {
        viewModelScope.launch { store.ageTrash() }
    }

    companion object {
        val Factory = viewModelFactory { initializer { MainViewModel(diaryApp.store, diaryApp.damage, diaryApp.notices) } }
    }
}
