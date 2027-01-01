package com.localdiary.app.ui.editor

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.data.Entry
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.DiaryTextButton
import com.localdiary.app.ui.DiaryTopBar
import com.localdiary.app.ui.LoseTextDialog
import com.localdiary.app.ui.format
import com.localdiary.app.ui.fullDate
import com.localdiary.app.ui.rememberOnStart
import java.time.Instant
import java.time.ZoneId

@Composable
fun ReadScreen(
    snackbar: SnackbarHostState,
    isLeaving: () -> Boolean,
    onEdit: (uid: String) -> Unit,
    onClose: () -> Unit,
    viewModel: ReadViewModel = viewModel(factory = ReadViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }

    if (state == ReadState.Gone) LaunchedEffect(Unit) { onClose() }
    val shown = state as? ReadState.Shown
    val entry = shown?.entry
    val inTrash = shown?.inTrash == true

    DiaryScreen(
        snackbar = snackbar,
        topBar = {
            DiaryTopBar(onBack = onClose) {
                if (entry != null && inTrash) {
                    DiaryTextButton(stringResource(R.string.restore), { viewModel.restore(entry) })
                    DiaryTextButton(stringResource(R.string.delete_forever), { asking = true })
                } else if (entry != null) {
                    DiaryTextButton(stringResource(R.string.edit), { onEdit(entry.uid) })
                    DiaryTextButton(stringResource(R.string.delete), { asking = true })
                }
            }
        },
    ) { padding ->
        if (entry != null) EntryText(entry, viewModel::zone, Modifier.padding(padding))
    }

    if (asking && entry != null && !isLeaving()) {
        LoseTextDialog(
            question = stringResource(if (inTrash) R.string.delete_forever_question else R.string.delete_question),
            keep = stringResource(R.string.delete_keep),
            lose = stringResource(R.string.delete),
            onKeep = { asking = false },
            onLose = {
                asking = false
                if (inTrash) viewModel.deleteForever() else viewModel.delete()
            },
        )
    }
}

/** 일기 전체를 줄바꿈 그대로 보여준다. */
@Composable
private fun EntryText(entry: Entry, zone: () -> ZoneId, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        WrittenAt(entry, zone)
        Text(entry.content, style = MaterialTheme.typography.bodyLarge)
    }
}

/** 일기의 날짜와 처음 쓴 시간(D29). 다른 날에 썼으면 그날의 시간으로 오해하지 않도록 아래 줄에 쓴 날짜까지 적는다. */
@Composable
private fun WrittenAt(entry: Entry, zone: () -> ZoneId) {
    val context = LocalContext.current
    val writtenAt = Instant.ofEpochMilli(entry.createdAt).atZone(rememberOnStart(zone))
    val uses24Hours = rememberOnStart { DateFormat.is24HourFormat(context) }
    val time = writtenAt.format(if (uses24Hours) R.string.time_24 else R.string.time_12)
    val sameDay = writtenAt.toLocalDate() == entry.date

    Column(Modifier.padding(top = 8.dp, bottom = 16.dp)) {
        val date = fullDate(entry.date)
        Text(
            if (sameDay) stringResource(R.string.date_and_time, date, time) else date,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleSmall,
        )
        if (!sameDay) {
            Text(
                stringResource(R.string.written_at, fullDate(writtenAt.toLocalDate()), time),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
