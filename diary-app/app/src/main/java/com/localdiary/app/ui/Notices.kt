package com.localdiary.app.ui

import android.content.res.Resources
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
import java.time.LocalDate

class Notice(val isError: Boolean, val text: (Resources) -> String)

/**
 * 화면 아래에 잠깐 보여줄 안내. 보낸 화면이 닫혀도 다음 화면에서 보이도록 앱 범위에 둔다.
 * [damaged]는 쓰는 중에 일기 파일의 손상이 드러났고 쓰던 글은 보관했는지다.
 */
class Notices(private val damaged: () -> Boolean) {
    private val channel = Channel<Notice>(Channel.UNLIMITED)
    val flow: Flow<Notice> = channel.receiveAsFlow()

    fun info(@StringRes text: Int) {
        channel.trySend(Notice(isError = false) { it.getString(text) })
    }

    /** [text]의 `%1$s` 자리에 [date]를 넣는다. 올해가 아니면 연도까지 적는다. */
    fun info(@StringRes text: Int, date: LocalDate, today: LocalDate) {
        val datePattern = if (date.year == today.year) R.string.date_short else R.string.date_short_with_year
        channel.trySend(Notice(isError = false) { it.getString(text, date.format(it, datePattern)) })
    }

    fun error(@StringRes text: Int) {
        channel.trySend(Notice(isError = true) { it.getString(text) })
    }

    /** 일기를 읽거나 쓰지 못했다. 파일이 손상된 것이 까닭이면 저장 공간 대신 그것을 알린다. */
    fun failed(@StringRes text: Int) = error(if (damaged()) R.string.damage_found else text)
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
