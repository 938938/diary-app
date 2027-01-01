package com.localdiary.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.localdiary.app.ui.home.HomeScreen
import com.localdiary.app.ui.theme.DiaryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 상태 표시줄과 내비게이션 막대의 아이콘 색도 밝은·어두운 모드에 맞춰 준다.
        enableEdgeToEdge()
        setContent {
            DiaryTheme {
                HomeScreen()
            }
        }
    }
}
