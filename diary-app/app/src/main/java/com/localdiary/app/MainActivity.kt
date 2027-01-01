package com.localdiary.app

import android.os.Bundle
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
import com.localdiary.app.ui.DiaryNavHost
import com.localdiary.app.ui.theme.DiaryTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 상태 표시줄과 내비게이션 막대의 아이콘 색도 밝은·어두운 모드에 맞춰 준다.
        enableEdgeToEdge()
        viewModel.start(savedInstanceState?.getStringArrayList(OPEN_UIDS).orEmpty().toSet())
        setContent {
            DiaryTheme {
                val ready by viewModel.ready.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (ready) DiaryNavHost((application as DiaryApp).notices)
                }
            }
        }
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
