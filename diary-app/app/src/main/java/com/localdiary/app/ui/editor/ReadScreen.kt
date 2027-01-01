package com.localdiary.app.ui.editor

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
import com.localdiary.app.ui.fullDate

@Composable
fun ReadScreen(
    snackbar: SnackbarHostState,
    onEdit: (uid: String) -> Unit,
    onClose: () -> Unit,
    viewModel: ReadViewModel = viewModel(factory = ReadViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf(false) }

    if (state == ReadState.Gone) LaunchedEffect(Unit) { onClose() }
    val entry = (state as? ReadState.Shown)?.entry

    DiaryScreen(
        snackbar = snackbar,
        topBar = {
            DiaryTopBar(onBack = onClose) {
                if (entry != null) {
                    DiaryTextButton(stringResource(R.string.edit), { onEdit(entry.uid) })
                    DiaryTextButton(stringResource(R.string.delete), { asking = true })
                }
            }
        },
    ) { padding ->
        if (entry != null) EntryText(entry, Modifier.padding(padding))
    }

    if (asking && entry != null) {
        LoseTextDialog(
            question = stringResource(R.string.delete_question),
            keep = stringResource(R.string.delete_keep),
            lose = stringResource(R.string.delete),
            onKeep = { asking = false },
            onLose = {
                asking = false
                viewModel.delete()
            },
        )
    }
}

/** 일기 전체를 줄바꿈 그대로 보여준다. */
@Composable
private fun EntryText(entry: Entry, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Text(
            fullDate(entry.date),
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(entry.content, style = MaterialTheme.typography.bodyLarge)
    }
}
