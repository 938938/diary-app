package com.localdiary.app

import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localdiary.app.ui.DiaryNavHost
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.theme.DarkBarScrim
import com.localdiary.app.ui.theme.DiaryTheme
import com.localdiary.app.ui.theme.LightBarScrim
import com.localdiary.app.ui.theme.diaryColors
import com.localdiary.app.ui.theme.isDark
import com.localdiary.app.widget.WriteWidget

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory }

    private val themeChoice get() = (applicationContext as DiaryApp).theme

    /** 창에 딸린 것이 지금 따르는 모드. 처음 맞추기 전에는 `null`이다. */
    private var windowIsDark: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isStackedByIcon()) {
            finish()
            return
        }
        themeChoice.tellSystem()
        // 첫 장면을 그리기 전에 맞춰야 반대 모드가 번쩍이지 않는다.
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        matchWindow(themeChoice.mode.value.isDark(phoneIsDark = night == Configuration.UI_MODE_NIGHT_YES))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // 안드로이드 8은 화면을 다시 만들면 첫 입력칸을 저절로 선택해 키보드를 올리고 달력을 줄인다. 그 선택을 입력칸 밖에서 받는다.
            findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        }
        viewModel.start(savedInstanceState?.getStringArrayList(OPEN_UIDS).orEmpty().toSet())
        // 화면을 되살릴 때와 최근 앱 목록에서 다시 열 때는 시스템이 예전에 누른 위젯의 인텐트를 그대로 다시 준다.
        val isNew = savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        if (isNew) receive(intent)
        setContent {
            val mode by themeChoice.mode.collectAsStateWithLifecycle()
            val dark = mode.isDark(phoneIsDark = isSystemInDarkTheme())
            // 화면의 색과 같은 장면에서 바뀐다.
            SideEffect { matchWindow(dark) }
            DiaryTheme(dark) {
                val ready by viewModel.ready.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (ready) DiaryNavHost(viewModel, (application as DiaryApp).notices) else Waiting()
                }
            }
        }
    }

    /** 보통은 눈에 띄지 않을 만큼 짧아 아무것도 그리지 않는다. */
    @Composable
    private fun Waiting() {
        val isSalvaging by viewModel.isSalvaging.collectAsStateWithLifecycle()
        if (!isSalvaging) return
        Box(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()), Alignment.Center) {
            Text(
                stringResource(R.string.salvage_waiting),
                Modifier.padding(SIDE).semantics { liveRegion = LiveRegionMode.Polite },
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }

    /**
     * 위젯으로 켠 앱이 파일 창을 띄운 채 뒤에 있을 때 앱 아이콘을 누르면, 시스템이 처음 켠 인텐트와 다르다고 보고
     * 파일 창 위에 이 화면을 하나 더 쌓는다. 그것을 닫으면 있던 파일 창이 그대로 보인다.
     * 아이콘은 언제나 [Intent.FLAG_ACTIVITY_NEW_TASK]로 켠다. 이것 없이 다른 앱의 작업 안에서 켠 것은 닫으면 앱을 열 수 없다.
     */
    private fun isStackedByIcon() = !isTaskRoot &&
        intent.action == Intent.ACTION_MAIN &&
        intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
        intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0

    /**
     * Compose 밖에 있는 것을 [dark]에 맞춘다: 키보드가 오르내릴 때 뒤에 비치는 창 배경, 상태 표시줄과 내비게이션 막대의 아이콘,
     * 글자를 길게 누르면 시스템이 띄우는 메뉴의 색.
     */
    private fun matchWindow(dark: Boolean) {
        if (windowIsDark == dark) return
        windowIsDark = dark
        setTheme(if (dark) R.style.Theme_Diary_Dark else R.style.Theme_Diary_Light)
        window.setBackgroundDrawable(diaryColors(dark).background.toArgb().toDrawable())
        // 처음 넘긴 것이 남아 시스템의 설정이 바뀔 때마다 다시 불린다. 그래서 값이 아니라 지금 값을 읽는 함수를 넘긴다.
        val isDark = { _: Resources -> windowIsDark == true }
        enableEdgeToEdge(
            SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT, isDark),
            SystemBarStyle.auto(LightBarScrim, DarkBarScrim, isDark),
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        if (intent.action == WriteWidget.WRITE_TODAY) viewModel.askToWriteToday()
    }

    override fun onStart() {
        super.onStart()
        viewModel.onShown()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(OPEN_UIDS, ArrayList((application as DiaryApp).store.openUids))
    }

    private companion object {
        const val OPEN_UIDS = "open_uids"
    }
}
