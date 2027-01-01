package com.localdiary.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.localdiary.app.R
import com.localdiary.app.ui.theme.LocalDisabledTextColor
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 모든 화면의 뼈대. 상태 표시줄, 화면 잘린 곳, 키보드를 피해 내용을 놓는다. */
@Composable
fun DiaryScreen(
    snackbar: SnackbarHostState,
    topBar: @Composable () -> Unit = {},
    floatingButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = topBar,
        snackbarHost = { NoticeHost(snackbar) },
        floatingActionButton = floatingButton,
        contentWindowInsets = WindowInsets.safeDrawing,
        content = content,
    )
}

/** 왼쪽에 뒤로 가기, 오른쪽에 글자 버튼을 둔 맨 윗줄. */
@Composable
fun DiaryTopBar(onBack: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back))
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/** 테두리 없는 글자 버튼. */
@Composable
fun DiaryTextButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface,
    fontWeight: FontWeight? = null,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = color,
            disabledContentColor = LocalDisabledTextColor.current,
        ),
    ) {
        Text(text, fontWeight = fontWeight)
    }
}

/** 일기나 쓰던 글을 없애기 전에 묻는 창. 남기는 버튼을 채우고, 없애는 버튼은 빨간 글자로 둔다(설계 1.8). */
@Composable
fun LoseTextDialog(question: String, keep: String, lose: String, onKeep: () -> Unit, onLose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        text = {
            Text(question, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyLarge)
        },
        confirmButton = { Button(onClick = onKeep, elevation = null) { Text(keep) } },
        dismissButton = { DiaryTextButton(lose, onLose, color = MaterialTheme.colorScheme.error) },
    )
}

/** 예: 2027년 1월 15일 (금) */
@Composable
fun fullDate(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern(stringResource(R.string.date_full), Locale.KOREAN))
