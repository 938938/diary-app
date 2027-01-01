package com.localdiary.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.localdiary.app.R
import com.localdiary.app.ui.DiaryScreen
import com.localdiary.app.ui.fullDate
import java.time.LocalDate

/** 목록에서 일기 하나를 보여주는 줄 수(R20). */
private const val PREVIEW_LINES = 3

@Composable
fun HomeScreen(
    snackbar: SnackbarHostState,
    onWrite: (LocalDate) -> Unit,
    onRead: (uid: String) -> Unit,
    viewModel: HomeViewModel = viewModel(factory = HomeViewModel.Factory),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.refreshToday() }

    DiaryScreen(
        snackbar = snackbar,
        floatingButton = {
            Button(onClick = { onWrite(viewModel.today()) }, elevation = null) {
                Text(stringResource(R.string.write_today))
            }
        },
    ) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = padding) {
            item {
                Text(
                    fullDate(state.date),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (state.failed) {
                item { Text(stringResource(R.string.load_failed), Modifier.padding(horizontal = 20.dp)) }
            }
            items(state.entries, key = { it.uid }) { entry ->
                Text(
                    entry.content,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onRead(entry.uid) }
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = PREVIEW_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
                HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            }
        }
    }
}
