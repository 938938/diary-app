package com.localdiary.app.ui.trash

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.data.Entry
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTopBar
import com.localdiary.app.ui.EntryRow
import com.localdiary.app.ui.PREVIEW_LINES
import com.localdiary.app.ui.QuietMessage
import com.localdiary.app.ui.SIDE
import com.localdiary.app.ui.fullDate

/** 지운 일기의 목록(설계 1.9). 한꺼번에 비우는 버튼은 일부러 두지 않는다. */
@Composable
fun TrashScreen(
    snackbar: SnackbarHostState,
    onRead: (uid: String) -> Unit,
    onClose: () -> Unit,
    viewModel: TrashViewModel = viewModel(factory = TrashViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    DiaryScreen(
        snackbar = snackbar,
        topBar = { DiaryTopBar(onBack = onClose, title = stringResource(R.string.trash)) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
            item {
                Text(
                    stringResource(R.string.trash_about),
                    modifier = Modifier.padding(start = SIDE, top = 8.dp, end = SIDE, bottom = 12.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            when (val shown = state) {
                TrashState.Loading -> Unit
                TrashState.Failed -> item {
                    Text(stringResource(R.string.load_failed), Modifier.padding(horizontal = SIDE, vertical = 16.dp))
                }
                is TrashState.Loaded -> {
                    if (shown.entries.isEmpty()) item { QuietMessage(stringResource(R.string.trash_empty)) }
                    itemsIndexed(shown.entries, key = { _, entry -> entry.uid }) { index, entry ->
                        TrashedEntry(entry, line = index > 0, onRead)
                    }
                }
            }
        }
    }
}

/** 원래 날짜, 남은 날, 글 세 줄. */
@Composable
private fun TrashedEntry(entry: Entry, line: Boolean, onRead: (uid: String) -> Unit) {
    EntryRow(line, onClick = { onRead(entry.uid) }) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        val style = MaterialTheme.typography.titleSmall
        // 글자가 커서 한 줄에 다 들어가지 않으면 날짜가 줄을 바꾸고 남은 날은 잘리지 않는다.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(fullDate(entry.date), Modifier.weight(1f), color = color, style = style)
            Text(stringResource(R.string.days_left, entry.trashDaysLeft ?: 0), color = color, style = style)
        }
        Text(
            entry.content,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = PREVIEW_LINES,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
