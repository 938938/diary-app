package com.localdiary.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.localdiary.app.R
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

class Notice(@StringRes val text: Int, val isError: Boolean)

/** 화면 아래에 잠깐 보여줄 안내. 보낸 화면이 닫혀도 다음 화면에서 보이도록 앱 범위에 둔다. */
class Notices {
    private val channel = Channel<Notice>(Channel.UNLIMITED)
    val flow: Flow<Notice> = channel.receiveAsFlow()

    fun info(@StringRes text: Int) {
        channel.trySend(Notice(text, isError = false))
    }

    fun error(@StringRes text: Int) {
        channel.trySend(Notice(text, isError = true))
    }
}

class NoticeVisuals(override val message: String, val isError: Boolean) : SnackbarVisuals {
    override val actionLabel: String? = null
    override val withDismissAction = false
    override val duration = if (isError) SnackbarDuration.Long else SnackbarDuration.Short
}

/** Material의 Snackbar는 그림자를 끌 수 없어 직접 그린다. 오류는 색 대신 느낌표로 구분한다(설계 1.8). */
@Composable
fun NoticeHost(state: SnackbarHostState) {
    SnackbarHost(state) { data ->
        Surface(
            modifier = Modifier.padding(16.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if ((data.visuals as? NoticeVisuals)?.isError == true) {
                    Icon(painterResource(R.drawable.ic_error), contentDescription = null)
                }
                Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
