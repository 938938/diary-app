package com.localdiary.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.localdiary.app.ui.DiaryNavHost
import com.localdiary.app.ui.theme.DiaryTheme
import com.localdiary.app.ui.theme.ThemeChoice
import com.localdiary.app.widget.WriteWidget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory }

    private val themeChoice get() = (applicationContext as DiaryApp).theme

    /** 고른 화면 모드를 이 화면의 모든 자원에 입힌다. 첫 화면을 그리기 전이라 반대 모드가 보이지 않는다. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        (newBase.applicationContext as DiaryApp).theme.override()?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isStackedByIcon()) {
            finish()
            return
        }
        themeChoice.tellSystem()
        recreateWhenThemeChanges()
        // 상태 표시줄과 내비게이션 막대의 아이콘 색도 밝은·어두운 모드에 맞춰 준다.
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // 안드로이드 8은 화면을 다시 만들면 첫 입력칸을 저절로 선택해 키보드를 올리고 달력을 줄인다. 그 선택을 입력칸 밖에서 받는다.
            findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        }
        viewModel.start(savedInstanceState?.getStringArrayList(OPEN_UIDS).orEmpty().toSet())
        // 화면을 되살릴 때와 최근 앱 목록에서 다시 열 때는 시스템이 예전에 누른 위젯의 인텐트를 그대로 다시 준다.
        val isNew = savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0
        if (isNew) receive(intent)
        setContent {
            DiaryTheme {
                val ready by viewModel.ready.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (ready) DiaryNavHost(viewModel, (application as DiaryApp).notices)
                }
            }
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

    /** 안드로이드 12부터는 시스템이 모드를 바꾸며 화면을 다시 만든다([ThemeChoice.tellSystem]). 그 아래에서는 직접 한다. */
    private fun recreateWhenThemeChanges() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        val shown = themeChoice.mode.value
        lifecycleScope.launch {
            themeChoice.mode.first { it != shown }
            recreate()
        }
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
