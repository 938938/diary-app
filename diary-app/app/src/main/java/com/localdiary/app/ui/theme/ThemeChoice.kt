package com.localdiary.app.ui.theme

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.localdiary.app.data.Settings
import com.localdiary.app.data.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 고른 화면 모드(A12, 설계 4.6). 기준은 언제나 설정 파일의 값이고 시스템에는 그 값을 알려 주기만 한다. */
class ThemeChoice(private val context: Context, private val settings: Settings) {
    private val _mode = MutableStateFlow(settings.themeMode())
    val mode: StateFlow<ThemeMode> = _mode.asStateFlow()

    fun choose(mode: ThemeMode) {
        if (mode == _mode.value) return
        settings.recordThemeMode(mode)
        _mode.value = mode
        tellSystem()
    }

    /** 화면에 덮어씌울 설정. 휴대폰 설정을 따르면 `null`이다. */
    fun override(): Configuration? {
        val night = when (_mode.value) {
            ThemeMode.SYSTEM -> return null
            ThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
            ThemeMode.DARK -> Configuration.UI_MODE_NIGHT_YES
        }
        // 나머지 값은 모두 비어 있어 휴대폰의 글자 크기 같은 설정은 그대로다.
        return Configuration().apply {
            fontScale = 0f
            uiMode = night
        }
    }

    /**
     * 안드로이드 12부터 앱보다 먼저 시작 화면을 그리는 시스템에 모드를 알린다. 시스템은 앱을 지울 때까지 기억하고,
     * 값이 달라졌으면 이 앱의 화면만 다시 만든다. 일기를 남기고 앱을 지웠다 깔면 시스템만 잊으므로 켤 때마다 알린다.
     *
     * 문서에는 AUTO가 시간과 위치에 따라 바꾼다고 적혀 있다. 하지만 시스템은 앱에 대해서는 AUTO를 "정하지 않음"으로 바꿔
     * 기록을 지우므로 휴대폰 설정을 따르게 된다(AOSP 12~최신의 UiModeManagerService.setApplicationNightMode).
     */
    fun tellSystem() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (_mode.value) {
                ThemeMode.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.LIGHT -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.DARK -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }
}
